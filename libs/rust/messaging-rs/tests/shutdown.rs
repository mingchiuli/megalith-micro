use anyhow::Result;
use lapin::{
    Connection,
    options::{BasicPublishOptions, QueueDeclareOptions},
    types::FieldTable,
};
use megalith_messaging_rs::{consume, declare_topology};
use std::{sync::Arc, time::Duration};
use tokio::sync::Notify;

#[tokio::test]
#[ignore = "requires a dedicated RabbitMQ vhost"]
async fn finishes_and_acknowledges_an_inflight_delivery_during_shutdown() -> Result<()> {
    const QUEUE: &str = "megalith.interop.shutdown.queue";
    const EXCHANGE: &str = "megalith.interop.shutdown.exchange";
    let url = std::env::var("CACHE_TEST_AMQP_URL")?;
    let connection = Connection::connect(&url, Default::default()).await?;
    let channel = connection.create_channel().await?;
    declare_topology(&channel, QUEUE, EXCHANGE).await?;
    let started = Arc::new(Notify::new());
    let release = Arc::new(Notify::new());
    let worker = consume(url, QUEUE, EXCHANGE, {
        let started = started.clone();
        let release = release.clone();
        move |_| {
            let started = started.clone();
            let release = release.clone();
            async move {
                started.notify_one();
                release.notified().await;
                Ok(())
            }
        }
    });
    channel.confirm_select(Default::default()).await?;
    let confirm = channel
        .basic_publish(
            EXCHANGE.into(),
            "".into(),
            BasicPublishOptions {
                mandatory: true,
                ..Default::default()
            },
            b"fixture",
            Default::default(),
        )
        .await?
        .await?;
    assert!(confirm.is_ack() && confirm.take_message().is_none());
    tokio::time::timeout(Duration::from_secs(5), started.notified()).await?;
    let readiness = worker.readiness();
    let shutdown = worker.shutdown();
    tokio::pin!(shutdown);
    assert!(
        tokio::time::timeout(Duration::from_millis(50), &mut shutdown)
            .await
            .is_err()
    );
    assert!(!readiness.ready());
    release.notify_one();
    tokio::time::timeout(Duration::from_secs(5), shutdown).await?;
    // Wait for Rabbit to observe the consumer connection closing before inspecting ready messages.
    tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            let queue = channel
                .queue_declare(
                    QUEUE.into(),
                    QueueDeclareOptions {
                        passive: true,
                        ..Default::default()
                    },
                    FieldTable::default(),
                )
                .await?;
            if queue.consumer_count() == 0 {
                assert_eq!(queue.message_count(), 0);
                return Ok::<_, lapin::Error>(());
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    })
    .await??;
    Ok(())
}

#[tokio::test]
#[ignore = "requires a dedicated RabbitMQ vhost"]
async fn publisher_rejects_returns_and_reconnects_after_channel_failure() -> Result<()> {
    use lapin::{ExchangeKind, options::ExchangeDeclareOptions};
    use megalith_messaging_rs::Publisher;

    let url = std::env::var("CACHE_TEST_AMQP_URL")?;
    let connection = Connection::connect(&url, Default::default()).await?;
    let channel = connection.create_channel().await?;
    let queue = channel
        .queue_declare(
            "".into(),
            QueueDeclareOptions {
                exclusive: true,
                ..Default::default()
            },
            FieldTable::default(),
        )
        .await?;
    let exchange = format!("test.publish.{}", queue.name());
    let publisher = Publisher::new(url);
    // A missing exchange closes the channel. A declared one without bindings returns the message.
    assert!(
        publisher
            .publish_json(&exchange, "missing", b"{}")
            .await
            .is_err()
    );
    channel
        .exchange_declare(
            exchange.as_str().into(),
            ExchangeKind::Fanout,
            ExchangeDeclareOptions {
                auto_delete: true,
                ..Default::default()
            },
            FieldTable::default(),
        )
        .await?;
    let error = publisher
        .publish_json(&exchange, "unbound", b"{}")
        .await
        .unwrap_err();
    assert!(error.to_string().contains("not routed"));
    channel
        .queue_bind(
            queue.name().clone(),
            exchange.as_str().into(),
            "".into(),
            Default::default(),
            FieldTable::default(),
        )
        .await?;
    for id in ["first", "second"] {
        // Default exchange with an empty routing key has no matching queue.
        let (routed, returned) = tokio::join!(
            publisher.publish_json(&exchange, id, b"{}"),
            publisher.publish_json("", "unroutable", b"{}"),
        );
        routed?;
        assert!(returned.unwrap_err().to_string().contains("not routed"));
        let message = channel
            .basic_get(queue.name().clone(), Default::default())
            .await?
            .unwrap();
        assert_eq!(
            message.properties.message_id().as_ref().unwrap().as_str(),
            id
        );
        assert_eq!(message.properties.delivery_mode(), &Some(2));
        assert_eq!(
            message.properties.content_type().as_ref().unwrap().as_str(),
            "application/json"
        );
        message.ack(Default::default()).await?;
    }
    Ok(())
}
