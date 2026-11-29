//! Requires a dedicated Redis database and RabbitMQ vhost.
use anyhow::{Result, ensure};
use axum::{Json, Router, routing::get};
use cache_rs::Argument;
use lapin::{
    BasicProperties, Connection,
    options::{QueueDeclareOptions, QueueDeleteOptions},
    types::FieldTable,
};
use micro_exhibit_rs::adapter::outbound::directory::CONTENT;
use redis::{AsyncCommands, aio::ConnectionManager};
use serde_json::json;
use std::{
    process::{Child, Command, Stdio},
    sync::Arc,
    time::Duration,
};
use tokio::{
    net::TcpListener,
    sync::Notify,
    time::{sleep, timeout},
};

const QUEUE: &str = "blog.change.queue.cache";
const ROOT: &str = "blog:existence:v1";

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
async fn readiness_tracks_the_subscription_and_updates_finish_while_scan_is_paused() -> Result<()> {
    let redis_url = reqwest::Url::parse(&std::env::var("CACHE_TEST_REDIS_URL")?)?;
    let amqp = reqwest::Url::parse(&std::env::var("CACHE_TEST_AMQP_URL")?)?;
    let mut redis = ConnectionManager::new(redis::Client::open(redis_url.as_str())?).await?;
    let broker = Connection::connect(amqp.as_str(), Default::default()).await?;
    let channel = broker.create_channel().await?;
    // An incompatible fixture queue keeps the business subscription down while broadcast is healthy.
    channel
        .queue_declare(
            QUEUE.into(),
            QueueDeclareOptions {
                exclusive: true,
                ..Default::default()
            },
            FieldTable::default(),
        )
        .await?;
    let ready = format!("{ROOT}:ready");
    ensure!(
        !redis.exists::<_, bool>(&ready).await?,
        "test requires an empty exhibit index"
    );

    let scanning = Arc::new(Notify::new());
    let resume = Arc::new(Notify::new());
    let source = Router::new().route(
        "/blog/ids",
        get({
            let (scanning, resume) = (scanning.clone(), resume.clone());
            move || {
                let (scanning, resume) = (scanning.clone(), resume.clone());
                async move {
                    scanning.notify_one();
                    resume.notified().await;
                    Json(json!({"code":200,"data":[20,30]}))
                }
            }
        }),
    );
    let listener = TcpListener::bind("127.0.0.1:0").await?;
    let base_url = format!("http://{}", listener.local_addr()?);
    let server = tokio::spawn(async move { axum::serve(listener, source).await });
    let port = TcpListener::bind("127.0.0.1:0").await?.local_addr()?.port();
    let process = Process(
        Command::new(env!("CARGO_BIN_EXE_micro-exhibit-rs"))
            .env("SERVER_PORT", port.to_string())
            .env("MEGALITH_BLOG_BLOG_URL", base_url)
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
            .env("MEGALITH_BLOG_EXISTENCE_INDEX_RECONCILE_DELAY", "1h")
            .stdout(Stdio::null())
            .spawn()?,
    );
    let http = reqwest::Client::new();
    timeout(Duration::from_secs(5), scanning.notified()).await?;
    probe(&http, port, "/liveness", 200).await?;
    probe(&http, port, "/readiness", 503).await?;
    probe(&http, port, "", 503).await?;
    channel
        .queue_delete(QUEUE.into(), Default::default())
        .await?;
    probe(&http, port, "/readiness", 200).await?;
    // Cancelling just the business consumers must not restart the HTTP process.
    channel
        .queue_delete(QUEUE.into(), Default::default())
        .await?;
    probe(&http, port, "/readiness", 503).await?;
    probe(&http, port, "", 200).await?;

    redis.set::<_, _, ()>("read_token:10", "old").await?;
    // Wait for the exact eviction of each event, including duplicate and late revisions.
    // More than ten deliveries must finish before resuming the scan: each worker's prefetch is one.
    let changes = [
        (10, 2, 2, 11),
        (20, 3, 5, 12),
        (30, 3, 6, 13),
        (30, 1, 7, 14),
        (30, 3, 6, 15),
        (10, 2, 2, 16),
    ];
    for (id, operation, revision, published) in changes
        .into_iter()
        .chain((17..=22).map(|published| (10, 2, 2, published)))
    {
        let key = CONTENT
            .descriptor
            .key(&[Argument::long(id), Argument::long(published)]);
        redis.set::<_, _, ()>(&key, "cached content").await?;
        let bytes = serde_json::to_vec(&json!({"operation":operation,"revision":revision,
            "blogSnapshot":{"id":id,"publishedRevisionId":published,"status":0}}))?;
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
    assert!(
        redis
            .exists::<_, bool>(format!("{ROOT}:rebuild-lock"))
            .await?
    );
    assert!(!redis.exists::<_, bool>(&ready).await?);
    resume.notify_one();
    timeout(Duration::from_secs(4), async {
        while !redis.exists::<_, bool>(&ready).await? {
            sleep(Duration::from_millis(10)).await;
        }
        anyhow::Ok(())
    })
    .await??;
    for (id, expected) in [(10, true), (20, false), (30, true)] {
        assert_eq!(
            redis
                .getbit::<_, bool>(format!("{ROOT}:bitmap"), id)
                .await?,
            expected
        );
    }
    drop(process);
    server.abort();
    timeout(Duration::from_secs(5), async {
        loop {
            let queue = channel
                .queue_declare(
                    QUEUE.into(),
                    QueueDeclareOptions {
                        passive: true,
                        ..Default::default()
                    },
                    Default::default(),
                )
                .await?;
            if queue.consumer_count() == 0 {
                assert_eq!(queue.message_count(), 0);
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
        .del::<_, ()>(&[
            ready.as_str(),
            "read_token:10",
            &format!("{ROOT}:bitmap"),
            "blog:event-revision:10",
            "blog:event-revision:20",
            "blog:event-revision:30",
        ])
        .await?;
    Ok(())
}

#[tokio::test]
#[ignore = "requires Redis 8"]
async fn only_the_current_owner_can_publish_or_discard_staging() -> Result<()> {
    let redis =
        ConnectionManager::new(redis::Client::open(std::env::var("CACHE_TEST_REDIS_URL")?)?)
            .await?;
    let prefix = uuid::Uuid::new_v4().to_string();
    let keys = ["lock", "live", "ready", "stage", "touched"].map(|name| format!("{prefix}:{name}"));
    let stage = |op: &'static str, owner: &'static str, ids: Vec<u32>| {
        let mut connection = redis.clone();
        let keys = &keys;
        async move {
            redis::cmd("EVAL")
                .arg(include_str!("../script/rebuild.lua"))
                .arg(keys.len())
                .arg(keys)
                .arg(op)
                .arg(owner)
                .arg(ids)
                .query_async::<bool>(&mut connection)
                .await
        }
    };
    let mut connection = redis.clone();
    let legacy = uuid::Uuid::new_v4().to_string();
    connection.set::<_, _, ()>(&keys[0], legacy).await?;
    let applied: bool = redis::cmd("EVAL")
        .arg(include_str!("../script/event.lua"))
        .arg(8)
        .arg(&[
            format!("{prefix}:revision"),
            keys[1].clone(),
            keys[2].clone(),
            format!("{prefix}:token"),
            format!("{prefix}:hot"),
            keys[0].clone(),
            keys[3].clone(),
            keys[4].clone(),
        ])
        .arg(&[1, 2, 42, 0])
        .query_async(&mut connection)
        .await?;
    assert!(!applied);
    connection.del::<_, ()>(&keys[0]).await?;
    assert!(stage("begin", "v2:first", vec![]).await?);
    assert!(!stage("begin", "v2:second", vec![]).await?);
    assert!(stage("batch", "v2:first", vec![42]).await?);
    connection.pexpire::<_, ()>(&keys[0], 0).await?;
    assert!(stage("begin", "v2:second", vec![]).await?);
    assert!(!stage("abort", "v2:first", vec![]).await?);
    assert!(!stage("publish", "v2:first", vec![]).await?);
    assert!(stage("publish", "v2:second", vec![]).await?);
    assert!(connection.getbit::<_, bool>(&keys[1], 0).await?);
    assert!(!connection.getbit::<_, bool>(&keys[1], 42).await?);
    assert_eq!(connection.get::<_, String>(&keys[2]).await?, "v2:second");
    assert_eq!(connection.pttl::<_, i64>(&keys[1]).await?, -1);
    connection.del::<_, ()>(&keys).await?;
    Ok(())
}
