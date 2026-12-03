//! Requires a dedicated Redis database and RabbitMQ vhost.
use anyhow::Result;
use cache_rs::Argument;
use lapin::{
    BasicProperties, Connection,
    options::{QueueDeclareOptions, QueueDeleteOptions},
};
use micro_exhibit_rs::adapter::outbound::directory::CONTENT;
use redis::{AsyncCommands, aio::ConnectionManager};
use serde_json::json;
use std::{
    process::{Child, Command, Stdio},
    time::Duration,
};
use tokio::{
    net::TcpListener,
    time::{sleep, timeout},
};

const QUEUE: &str = "blog.change.queue.cache";

struct Process(Child);
impl Drop for Process {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

async fn probe(client: &reqwest::Client, port: u16, path: &str, expected: u16) -> Result<()> {
    let url = format!("http://127.0.0.1:{port}/actuator/health{path}");
    timeout(Duration::from_secs(15), async {
        while !client
            .get(&url)
            .send()
            .await
            .is_ok_and(|r| r.status().as_u16() == expected)
        {
            sleep(Duration::from_millis(25)).await;
        }
    })
    .await?;
    Ok(())
}

#[tokio::test]
#[ignore = "requires dedicated Redis 8 and RabbitMQ"]
async fn readiness_tracks_the_subscription_and_events_invalidate_tokens_and_content() -> Result<()>
{
    let redis_url = reqwest::Url::parse(&std::env::var("CACHE_TEST_REDIS_URL")?)?;
    let amqp = reqwest::Url::parse(&std::env::var("CACHE_TEST_AMQP_URL")?)?;
    let mut redis = ConnectionManager::new(redis::Client::open(redis_url.as_str())?).await?;
    let broker = Connection::connect(amqp.as_str(), Default::default()).await?;
    let channel = broker.create_channel().await?;
    channel
        .queue_declare(
            QUEUE.into(),
            QueueDeclareOptions {
                exclusive: true,
                ..Default::default()
            },
            Default::default(),
        )
        .await?;
    let port = TcpListener::bind("127.0.0.1:0").await?.local_addr()?.port();
    let process = Process(
        Command::new(env!("CARGO_BIN_EXE_micro-exhibit-rs"))
            .env("SERVER_PORT", port.to_string())
            .env("SPRING_DATA_REDIS_HOST", redis_url.host_str().unwrap())
            .env(
                "SPRING_DATA_REDIS_PORT",
                redis_url.port().unwrap_or(6379).to_string(),
            )
            .env("SPRING_RABBITMQ_HOST", amqp.host_str().unwrap())
            .env(
                "SPRING_RABBITMQ_PORT",
                amqp.port().unwrap_or(5672).to_string(),
            )
            .env("SPRING_RABBITMQ_USERNAME", amqp.username())
            .env("SPRING_RABBITMQ_PASSWORD", amqp.password().unwrap_or(""))
            .env(
                "SPRING_RABBITMQ_VIRTUAL_HOST",
                amqp.path().trim_start_matches('/'),
            )
            .stdout(Stdio::null())
            .spawn()?,
    );
    let http = reqwest::Client::new();
    probe(&http, port, "/liveness", 200).await?;
    probe(&http, port, "/readiness", 503).await?;
    probe(&http, port, "", 503).await?;
    channel
        .queue_delete(QUEUE.into(), Default::default())
        .await?;
    probe(&http, port, "/readiness", 200).await?;
    channel
        .queue_delete(QUEUE.into(), Default::default())
        .await?;
    probe(&http, port, "/readiness", 503).await?;
    probe(&http, port, "", 200).await?;
    probe(&http, port, "/readiness", 200).await?;

    redis.set::<_, _, ()>("read_token:10", "old").await?;
    for (revision, published) in [(2, 11), (2, 12), (1, 13)] {
        let key = CONTENT
            .descriptor
            .key(&[Argument::long(10), Argument::long(published)]);
        redis.set::<_, _, ()>(&key, "cached content").await?;
        let bytes = serde_json::to_vec(&json!({"operation":2,"revision":revision,
            "blogSnapshot":{"id":10,"publishedRevisionId":published,"status":0}}))?;
        channel
            .basic_publish(
                "".into(),
                QUEUE.into(),
                Default::default(),
                &bytes,
                BasicProperties::default(),
            )
            .await?
            .await?;
        timeout(Duration::from_secs(4), async {
            while redis.exists::<_, bool>(&key).await? {
                sleep(Duration::from_millis(10)).await;
            }
            anyhow::Ok(())
        })
        .await??;
        if published == 11 {
            assert!(!redis.exists::<_, bool>("read_token:10").await?);
            redis.set::<_, _, ()>("read_token:10", "new").await?;
        }
    }
    assert_eq!(redis.get::<_, String>("read_token:10").await?, "new");
    drop(process);
    timeout(Duration::from_secs(5), async {
        loop {
            let q = channel
                .queue_declare(
                    QUEUE.into(),
                    QueueDeclareOptions {
                        passive: true,
                        ..Default::default()
                    },
                    Default::default(),
                )
                .await?;
            if q.consumer_count() == 0 {
                assert_eq!(q.message_count(), 0);
                break;
            }
            sleep(Duration::from_millis(10)).await;
        }
        anyhow::Ok(())
    })
    .await??;
    channel
        .queue_delete(
            QUEUE.into(),
            QueueDeleteOptions {
                if_unused: true,
                if_empty: true,
                ..Default::default()
            },
        )
        .await?;
    redis
        .del::<_, ()>(&["read_token:10", "blog:event-revision:10"])
        .await?;
    Ok(())
}
