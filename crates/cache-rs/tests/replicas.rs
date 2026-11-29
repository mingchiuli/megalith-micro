use anyhow::Result;
use cache_rs::{
    Argument, Cache, CacheConfig, Contract, EvictionConfig, RabbitConfig, TransportMode, cache,
};
use redis::{AsyncCommands, aio::ConnectionManager};
use std::{
    collections::BTreeSet,
    env,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::Duration,
};
use uuid::Uuid;

const USER_ACCESS: Contract = Contract::new("auth-user-access", 1, Duration::from_secs(10));

struct CountedSource {
    cache: Arc<Cache>,
    loads: Arc<AtomicUsize>,
}

impl CountedSource {
    #[cache(USER_ACCESS)]
    async fn count(&self, topic: &str, id: i64) -> Result<Option<i32>> {
        self.loads.fetch_add(1, Ordering::SeqCst);
        tokio::time::sleep(Duration::from_millis(30)).await;
        Ok(Some(123))
    }
}

#[tokio::test]
#[ignore = "requires a dedicated Redis 8 and RabbitMQ"]
async fn read_evict_and_reload_across_two_replicas() -> Result<()> {
    let redis =
        ConnectionManager::new(redis::Client::open(env::var("CACHE_TEST_REDIS_URL")?)?).await?;
    for mode in [TransportMode::Redis, TransportMode::Rabbit] {
        for tracked in [false, true] {
            exercise(&redis, mode, tracked).await?;
        }
    }
    Ok(())
}

async fn exercise(redis: &ConnectionManager, mode: TransportMode, tracked: bool) -> Result<()> {
    let topic = format!("test-{}", Uuid::new_v4());
    let transport = EvictionConfig {
        mode,
        redis_topic: topic.clone(),
        rabbit: Some(RabbitConfig {
            url: env::var("CACHE_TEST_AMQP_URL")?,
            exchange: topic.clone(),
            queue_prefix: format!("{topic}."),
            confirm_timeout: Duration::from_secs(3),
        }),
    };
    let contract = Contract {
        track_keys: tracked,
        ..USER_ACCESS
    };
    let mut replicas = Vec::new();
    for _ in 0..2 {
        replicas.push(Arc::new(
            Cache::start(
                CacheConfig::default(),
                redis.clone(),
                transport.clone(),
                &[contract],
            )
            .await?,
        ));
    }
    let args = [Argument::string(&topic)];
    let desc = contract.descriptor;
    let key = desc.key(&args);
    // StringCodec stores Jackson JSON directly in Redis.
    redis
        .clone()
        .set_ex::<_, _, ()>(&key, br#"{"count":42}"#.as_slice(), 10)
        .await?;
    for replica in &replicas {
        let entry: Option<serde_json::Value> = replica
            .read(desc, &args, || async {
                anyhow::bail!("source called on L2 hit")
            })
            .await?;
        assert_eq!(entry, Some(serde_json::json!({"count":42})));
    }
    if tracked {
        assert!(
            replicas[0]
                .registry()
                .registered_keys(desc)
                .await?
                .contains(&key)
        );
    }
    replicas[0].evict(BTreeSet::from([key.clone()])).await?;
    assert!(!redis.clone().exists::<_, bool>(&key).await?);
    tokio::time::timeout(Duration::from_secs(4), async {
        loop {
            let entry = replicas[1]
                .read(desc, &args, || async {
                    Ok(Some(serde_json::json!({"count":43})))
                })
                .await?;
            if entry == Some(serde_json::json!({"count":43})) {
                break;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        Ok::<_, anyhow::Error>(())
    })
    .await??;
    assert_eq!(
        redis.clone().get::<_, String>(&key).await?,
        r#"{"count":43}"#
    );
    let loads = Arc::new(AtomicUsize::new(0));
    let mut tasks = tokio::task::JoinSet::new();
    for i in 0..12 {
        let source = CountedSource {
            cache: replicas[i % 2].clone(),
            loads: loads.clone(),
        };
        let topic = topic.clone();
        tasks.spawn(async move { source.count(&topic, 1).await });
    }
    while let Some(task) = tasks.join_next().await {
        assert_eq!(task??, Some(123));
    }
    assert_eq!(loads.load(Ordering::SeqCst), 1);
    let key = desc.key(&[Argument::string(&topic), Argument::long(1)]);
    assert_eq!(redis.clone().get::<_, String>(key).await?, "123");
    Ok(())
}

#[tokio::test]
#[ignore = "requires a dedicated Redis 8"]
async fn corrupt_null_failed_and_expired_loads_preserve_tracking_and_ttl() -> Result<()> {
    let redis =
        ConnectionManager::new(redis::Client::open(env::var("CACHE_TEST_REDIS_URL")?)?).await?;
    let mut contract = Contract::new("fixture-tracked", 1, Duration::from_millis(180));
    contract.track_keys = true;
    let name = Uuid::new_v4().to_string();
    let cache = Cache::start(
        CacheConfig::default(),
        redis.clone(),
        EvictionConfig {
            redis_topic: format!("cache-{name}"),
            ..Default::default()
        },
        &[contract],
    )
    .await?;
    let desc = contract.descriptor;
    let args = [Argument::string(&name)];
    let key = desc.key(&args);
    assert!(
        cache
            .read::<i32, _>(desc, &args, || async { anyhow::bail!("load failure") })
            .await
            .is_err()
    );
    assert!(!cache.registry().registered_keys(desc).await?.contains(&key));
    assert!(
        cache
            .read::<i32, _>(desc, &args, || async { Ok(None) })
            .await?
            .is_none()
    );
    assert!(!cache.registry().registered_keys(desc).await?.contains(&key));
    redis
        .clone()
        .set_ex::<_, _, ()>(&key, "broken JSON", 10)
        .await?;
    assert_eq!(
        cache.read(desc, &args, || async { Ok(Some(19)) }).await?,
        Some(19)
    );
    assert_eq!(redis.clone().get::<_, String>(&key).await?, "19");
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert!(!cache.registry().registered_keys(desc).await?.contains(&key));
    assert_eq!(
        cache.read(desc, &args, || async { Ok(Some(20)) }).await?,
        Some(20)
    );
    cache.shutdown().await?;
    Ok(())
}

#[tokio::test]
#[ignore = "requires a dedicated Redis 8"]
async fn invalid_stream_entries_clear_l1_and_do_not_block_later_evictions() -> Result<()> {
    let client = redis::Client::open(env::var("CACHE_TEST_REDIS_URL")?)?;
    let mut redis = ConnectionManager::new(client.clone()).await?;
    let topic = format!("bad-entry-{}", Uuid::new_v4());
    let args = [Argument::string(&topic)];
    let descriptor = USER_ACCESS.descriptor;
    let key = descriptor.key(&args);
    redis.set::<_, _, ()>(&key, "0").await?;
    let password = Uuid::new_v4().to_string();
    // Only this subscriber loses XACK; the fixture retains its administrative connection.
    redis::cmd("ACL")
        .arg("SETUSER")
        .arg(&topic)
        .arg("on")
        .arg(format!(">{password}"))
        .arg(format!("~{key}"))
        .arg(format!("~{topic}"))
        .arg(format!("~{{{topic}}}:timeout"))
        .arg(&[
            "+@read",
            "+@write",
            "+@connection",
            "+eval",
            "+time",
            "-xack",
        ])
        .query_async::<()>(&mut redis)
        .await?;
    let connection = client.get_connection_info().clone();
    let settings = connection
        .redis_settings()
        .clone()
        .set_username(&topic)
        .set_password(&password);
    let subscriber = redis::Client::open(connection.set_redis_settings(settings))?;
    let cache = Cache::start(
        CacheConfig::default(),
        ConnectionManager::new(subscriber).await?,
        EvictionConfig {
            mode: TransportMode::Redis,
            redis_topic: topic.clone(),
            rabbit: None,
        },
        &[USER_ACCESS],
    )
    .await?;
    let groups: redis::streams::StreamInfoGroupsReply = redis.xinfo_groups(&topic).await?;
    let group = &groups.groups[0].name;
    let valid = serde_json::json!({"protocolVersion":1,"keys":[key]}).to_string();
    for (n, (field, payload)) in [
        ("unknown", "absent"),
        ("m", "{"),
        ("m", r#"{"protocolVersion":2,"keys":[]}"#),
        ("m", valid.as_str()),
    ]
    .into_iter()
    .enumerate()
    {
        let old = n as i32;
        assert_eq!(
            cache
                .read(descriptor, &args, || async { Ok(Some(old)) })
                .await?,
            Some(old)
        );
        redis.set::<_, _, ()>(&key, (old + 1).to_string()).await?;
        let id: String = redis.xadd(&topic, "*", &[(field, payload)]).await?;
        if n == 0 {
            // Observe the conservative clear before allowing the pending delivery to be replayed.
            tokio::time::timeout(Duration::from_secs(5), async {
                while cache
                    .read(descriptor, &args, || async {
                        anyhow::bail!("unexpected miss")
                    })
                    .await?
                    != Some(1)
                {
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
                anyhow::Ok(())
            })
            .await??;
            let groups: redis::streams::StreamInfoGroupsReply = redis.xinfo_groups(&topic).await?;
            assert_eq!(groups.groups[0].pending, 1);
            redis::cmd("ACL")
                .arg("SETUSER")
                .arg(&topic)
                .arg("+xack")
                .query_async::<()>(&mut redis)
                .await?;
        }
        tokio::time::timeout(Duration::from_secs(5), async {
            loop {
                let groups: redis::streams::StreamInfoGroupsReply =
                    redis.xinfo_groups(&topic).await?;
                if groups
                    .groups
                    .iter()
                    .any(|g| &g.name == group && g.pending == 0 && g.last_delivered_id == id)
                {
                    break;
                }
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
            anyhow::Ok(())
        })
        .await??;
        assert_eq!(
            cache
                .read(descriptor, &args, || async {
                    anyhow::bail!("unexpected miss")
                })
                .await?,
            Some(old + 1)
        );
    }
    cache.shutdown().await?;
    redis::cmd("ACL")
        .arg("DELUSER")
        .arg(&topic)
        .query_async::<usize>(&mut redis)
        .await?;
    Ok(())
}

#[tokio::test]
#[ignore = "requires a dedicated Redis 8"]
async fn invalidation_during_degraded_source_read_prevents_l1_refill() -> Result<()> {
    let mut redis =
        ConnectionManager::new(redis::Client::open(env::var("CACHE_TEST_REDIS_URL")?)?).await?;
    let topic = format!("fallback-{}", Uuid::new_v4());
    let cache = Cache::start(
        CacheConfig::default(),
        redis.clone(),
        EvictionConfig {
            redis_topic: topic.clone(),
            ..Default::default()
        },
        &[USER_ACCESS],
    )
    .await?;
    let args = [Argument::string(&topic)];
    let descriptor = USER_ACCESS.descriptor;
    let key = descriptor.key(&args);
    // GET returns WRONGTYPE and exercises the same uncached source path as a Redis outage.
    redis.lpush::<_, _, ()>(&key, "incompatible").await?;
    let read = cache
        .read(descriptor, &args, || async {
            cache.evict(BTreeSet::from([key.clone()])).await?;
            Ok(Some(1))
        })
        .await?;
    assert_eq!(read, Some(1));
    assert_eq!(
        cache
            .read(descriptor, &args, || async { Ok(Some(2)) })
            .await?,
        Some(2)
    );
    cache.shutdown().await?;
    Ok(())
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
#[ignore = "requires a dedicated Redis 8"]
async fn broadcast_before_l2_promotion_cannot_reinstall_the_evicted_value() -> Result<()> {
    use serde::{Deserialize, Deserializer, Serialize};
    use std::sync::{Condvar, Mutex};
    use tokio::sync::Notify;

    // Suspend this value's deserializer after GET has returned, before the cache can promote it.
    static READ: Notify = Notify::const_new();
    static RESUME: (Mutex<bool>, Condvar) = (Mutex::new(false), Condvar::new());
    #[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
    struct Version(#[serde(deserialize_with = "decode")] i32);
    fn decode<'de, D: Deserializer<'de>>(input: D) -> Result<i32, D::Error> {
        let version = i32::deserialize(input)?;
        if version == 1 {
            READ.notify_one();
            let (released, _) = RESUME
                .1
                .wait_timeout_while(RESUME.0.lock().unwrap(), Duration::from_secs(10), |done| {
                    !*done
                })
                .unwrap();
            assert!(*released, "eviction did not finish");
        }
        Ok(version)
    }

    let mut redis =
        ConnectionManager::new(redis::Client::open(env::var("CACHE_TEST_REDIS_URL")?)?).await?;
    let topic = format!("l2-race-{}", Uuid::new_v4());
    let cache = Arc::new(
        Cache::start(
            CacheConfig::default(),
            redis.clone(),
            EvictionConfig {
                redis_topic: topic.clone(),
                ..Default::default()
            },
            &[USER_ACCESS],
        )
        .await?,
    );
    let args = [Argument::string(&topic)];
    let descriptor = USER_ACCESS.descriptor;
    let key = descriptor.key(&args);
    redis.set::<_, _, ()>(&key, "1").await?;
    let reader = cache.clone();
    let read = tokio::spawn(async move {
        reader
            .read::<Version, _>(descriptor, &args, || async {
                anyhow::bail!("expected L2 hit")
            })
            .await
    });
    tokio::time::timeout(Duration::from_secs(5), READ.notified()).await?;
    redis.del::<_, ()>(&key).await?;
    let msg = serde_json::json!({"protocolVersion":1,"keys":[key]}).to_string();
    let id: String = redis.xadd(&topic, "*", &[("m", msg)]).await?;
    tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            let groups: redis::streams::StreamInfoGroupsReply = redis.xinfo_groups(&topic).await?;
            if groups
                .groups
                .iter()
                .any(|g| g.last_delivered_id == id && g.pending == 0)
            {
                break;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        anyhow::Ok(())
    })
    .await??;
    *RESUME.0.lock().unwrap() = true;
    RESUME.1.notify_one();
    assert_eq!(read.await??, Some(Version(1)));
    assert_eq!(
        cache
            .read(descriptor, &[Argument::string(&topic)], || async {
                Ok(Some(Version(2)))
            })
            .await?,
        Some(Version(2))
    );
    Arc::into_inner(cache).unwrap().shutdown().await?;
    Ok(())
}
