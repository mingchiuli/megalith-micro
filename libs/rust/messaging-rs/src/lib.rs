use anyhow::{Context, Result, ensure};
use futures_util::StreamExt;
use lapin::{
    BasicProperties, Channel, Connection, ExchangeKind,
    message::Delivery,
    options::*,
    types::{AMQPValue, FieldTable},
};
use std::{future::Future, sync::Arc, time::Duration};
use tokio::sync::{Mutex, watch};
use tokio_util::sync::CancellationToken;
use tracing::Instrument;
const RETRY: &str = "x-megalith-retry-count";
fn table(args: Vec<(&str, AMQPValue)>) -> FieldTable {
    let mut t = FieldTable::default();
    for (k, v) in args {
        t.insert(k.into(), v);
    }
    t
}
pub async fn declare_topology(ch: &Channel, q: &str, fanout: &str) -> Result<()> {
    let queue = QueueDeclareOptions {
        durable: true,
        ..Default::default()
    };
    let exchange = ExchangeDeclareOptions {
        durable: true,
        ..Default::default()
    };
    {
        ch.exchange_declare(
            fanout.into(),
            ExchangeKind::Fanout,
            exchange,
            FieldTable::default(),
        )
        .await?;
        ch.queue_declare(q.into(), queue, FieldTable::default())
            .await?;
        ch.queue_bind(
            q.into(),
            fanout.into(),
            "".into(),
            Default::default(),
            FieldTable::default(),
        )
        .await?;
        let retry = format!("{q}.retry.exchange");
        ch.exchange_declare(
            retry.clone().into(),
            ExchangeKind::Direct,
            exchange,
            FieldTable::default(),
        )
        .await?;
        for (i, ttl) in [5000, 30000, 300000].into_iter().enumerate() {
            let route = format!("retry.{}", i + 1);
            let name = format!("{q}.{route}");
            let args = table(vec![
                ("x-message-ttl", AMQPValue::LongInt(ttl)),
                ("x-dead-letter-exchange", AMQPValue::LongString("".into())),
                ("x-dead-letter-routing-key", AMQPValue::LongString(q.into())),
            ]);
            ch.queue_declare(name.clone().into(), queue, args).await?;
            ch.queue_bind(
                name.into(),
                retry.clone().into(),
                route.into(),
                Default::default(),
                FieldTable::default(),
            )
            .await?;
        }
        ch.queue_declare(
            format!("{q}.dlq").into(),
            queue,
            table(vec![(
                "x-message-ttl",
                AMQPValue::LongInt(14 * 86400 * 1000),
            )]),
        )
        .await?;
    }
    Ok(())
}
pub async fn republish(ch: &Channel, q: &str, d: &Delivery) -> Result<()> {
    let mut headers = d.properties.headers().clone().unwrap_or_default();
    let previous = match headers.inner().get(RETRY) {
        Some(AMQPValue::LongInt(n)) => *n,
        Some(AMQPValue::LongLongInt(n)) => i32::try_from(*n).unwrap_or(i32::MAX),
        Some(AMQPValue::ShortInt(n)) => i32::from(*n),
        _ => 0,
    };
    let attempt = previous.saturating_add(1);
    headers.insert(RETRY.into(), AMQPValue::LongInt(attempt));
    let (exchange, route) = if attempt <= 3 {
        (format!("{q}.retry.exchange"), format!("retry.{attempt}"))
    } else {
        (String::new(), format!("{q}.dlq"))
    };
    let mut properties = d.properties.clone().with_headers(headers);
    if properties.message_id().is_none() {
        properties = properties.with_message_id(d.delivery_tag.to_string().into());
    }
    tokio::time::timeout(
        Duration::from_secs(5),
        publish_confirmed(ch, &exchange, &route, &d.data, properties),
    )
    .await
    .context("retry confirm timed out")?
}

async fn publish_confirmed(
    ch: &Channel,
    exchange: &str,
    route: &str,
    body: &[u8],
    properties: BasicProperties,
) -> Result<()> {
    let confirm = ch
        .basic_publish(
            exchange.into(),
            route.into(),
            BasicPublishOptions {
                mandatory: true,
                ..Default::default()
            },
            body,
            properties,
        )
        .await?
        .await?;
    ensure!(
        confirm.is_ack() && confirm.take_message().is_none(),
        "publication was not routed and confirmed"
    );
    Ok(())
}

struct Session {
    connection: Connection,
    idle: Mutex<Vec<Channel>>,
}

impl Session {
    // AMQP basic.return has no delivery tag. Keep one outstanding mandatory publish per
    // channel so a return cannot be attributed to another concurrent confirmation.
    async fn checkout(&self) -> Result<Channel> {
        {
            let mut idle = self.idle.lock().await;
            while let Some(channel) = idle.pop() {
                if channel.status().connected() {
                    return Ok(channel);
                }
            }
        }
        let channel = self.connection.create_channel().await?;
        channel.confirm_select(Default::default()).await?;
        Ok(channel)
    }
}

/// A lazy, reusable publisher. Consumers own the durable bindings; a missing route is an error.
pub struct Publisher {
    url: String,
    session: Mutex<Option<Arc<Session>>>,
}

impl Publisher {
    pub fn new(url: String) -> Self {
        Self {
            url,
            session: Mutex::new(None),
        }
    }

    async fn session(&self) -> Result<Arc<Session>> {
        let mut current = self.session.lock().await;
        if let Some(session) = current.as_ref()
            && session.connection.status().connected()
        {
            return Ok(session.clone());
        }
        let connection = Connection::connect(&self.url, Default::default()).await?;
        let session = Arc::new(Session {
            connection,
            idle: Mutex::new(Vec::new()),
        });
        *current = Some(session.clone());
        Ok(session)
    }

    pub async fn publish_json(&self, exchange: &str, message_id: &str, body: &[u8]) -> Result<()> {
        let mut headers = FieldTable::default();
        for (name, value) in &megalith_otel::trace_headers() {
            headers.insert(
                name.as_str().into(),
                AMQPValue::LongString(value.as_bytes().to_vec().into()),
            );
        }
        let properties = BasicProperties::default()
            .with_content_type("application/json".into())
            .with_delivery_mode(2)
            .with_message_id(message_id.into())
            .with_headers(headers);
        tokio::time::timeout(Duration::from_secs(5), async {
            let session = self.session().await?;
            let channel = session.checkout().await?;
            // On error or cancellation discard the channel. Never replay an ambiguous write.
            publish_confirmed(&channel, exchange, "", body, properties).await?;
            session.idle.lock().await.push(channel);
            Ok(())
        })
        .await
        .context("publication confirm timed out")?
    }
}

#[derive(Clone)]
pub struct ConsumerReadiness {
    session: watch::Receiver<Option<lapin::ConnectionStatus>>,
    stop: CancellationToken,
}

impl ConsumerReadiness {
    pub fn ready(&self) -> bool {
        !self.stop.is_cancelled()
            && self.session.has_changed().is_ok()
            && self
                .session
                .borrow()
                .as_ref()
                .is_some_and(|connection| connection.connected())
    }
}

pub struct EventConsumer {
    readiness: ConsumerReadiness,
    worker: tokio::task::JoinHandle<()>,
}

impl EventConsumer {
    pub fn readiness(&self) -> ConsumerReadiness {
        self.readiness.clone()
    }

    pub async fn shutdown(mut self) {
        self.readiness.stop.cancel();
        if tokio::time::timeout(std::time::Duration::from_secs(60), &mut self.worker)
            .await
            .is_err()
        {
            tracing::warn!("event consumer did not finish in 60 seconds");
            self.worker.abort();
            let _ = self.worker.await;
        }
    }
}

pub fn consume<F, Fut>(
    url: String,
    queue: &'static str,
    exchange: &'static str,
    handler: F,
) -> EventConsumer
where
    F: Fn(Vec<u8>) -> Fut + Clone + Send + Sync + 'static,
    Fut: Future<Output = Result<()>> + Send + 'static,
{
    let stop = CancellationToken::new();
    let (state, session_state) = watch::channel(None);
    let shutdown = stop.clone();
    let worker = tokio::spawn(async move {
        while !shutdown.is_cancelled() {
            let result = session(&url, queue, exchange, handler.clone(), &shutdown, &state).await;
            state.send_replace(None);
            if let Err(error) = result {
                tracing::error!(%error,queue,"business consumer disconnected");
            }
            tokio::select! {
                _ = shutdown.cancelled() => break,
                _ = tokio::time::sleep(std::time::Duration::from_secs(1)) => {}
            }
        }
    });
    EventConsumer {
        readiness: ConsumerReadiness {
            session: session_state,
            stop,
        },
        worker,
    }
}

async fn session<F, Fut>(
    url: &str,
    queue: &'static str,
    exchange: &str,
    handler: F,
    shutdown: &CancellationToken,
    state: &watch::Sender<Option<lapin::ConnectionStatus>>,
) -> Result<()>
where
    F: Fn(Vec<u8>) -> Fut + Clone + Send + Sync + 'static,
    Fut: Future<Output = Result<()>> + Send + 'static,
{
    let conn = lapin::Connection::connect(url, Default::default()).await?;
    declare_topology(&conn.create_channel().await?, queue, exchange).await?;
    let mut subscriptions = Vec::with_capacity(10);
    for _ in 0..10 {
        if shutdown.is_cancelled() {
            return Ok(());
        }
        let channel = conn.create_channel().await?;
        channel.confirm_select(Default::default()).await?;
        channel.basic_qos(1, Default::default()).await?;
        let consumer = channel
            .basic_consume(
                queue.into(),
                "".into(),
                Default::default(),
                FieldTable::default(),
            )
            .await?;
        subscriptions.push((channel, consumer));
    }
    let mut workers = tokio::task::JoinSet::new();
    for (channel, mut consumer) in subscriptions {
        let handler = handler.clone();
        let shutdown = shutdown.clone();
        workers.spawn(async move {
            loop {
                let d = tokio::select! {
                    biased;
                    _ = shutdown.cancelled() => return Ok::<(),anyhow::Error>(()),
                    delivery = consumer.next() => delivery.context("consumer cancelled")??,
                };
                let span = tracing::info_span!("consume event", messaging.destination.name = queue);
                let mut headers = reqwest::header::HeaderMap::new();
                if let Some(table) = d.properties.headers() {
                    for name in ["traceparent", "tracestate", "baggage"] {
                        if let Some(AMQPValue::LongString(value)) = table.inner().get(name)
                            && let Ok(header) =
                                reqwest::header::HeaderValue::from_bytes(value.as_bytes())
                        {
                            headers.insert(name, header);
                        }
                    }
                }
                megalith_otel::set_parent_from_headers(&span, &headers);
                async {
                    if let Err(error) = handler(d.data.clone()).await {
                        tracing::warn!(%error,queue,"event processing failed");
                        if let Err(error) = republish(&channel, queue, &d).await {
                            d.nack(BasicNackOptions {
                                requeue: true,
                                ..Default::default()
                            })
                            .await?;
                            return Err(error);
                        }
                    }
                    d.ack(Default::default()).await?;
                    Ok::<(), anyhow::Error>(())
                }
                .instrument(span)
                .await?;
            }
        });
    }
    state.send_replace(Some(conn.status().clone()));
    while let Some(worker) = workers.join_next().await {
        worker??;
    }
    Ok(())
}
