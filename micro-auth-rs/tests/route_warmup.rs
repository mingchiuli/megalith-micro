use anyhow::{Result, ensure};
use axum::{Json, Router, routing::get};
use cache_rs::{Cache, CacheConfig, Contract, EvictionConfig};
use megalith_api::client::BaseClient;
use micro_auth_rs::{
    adapter::outbound::directory::{
        AUTHORITIES, AuthCacheEvictMessage, Directory, ROLE_NAVIGATION,
    },
    application::{ports::UserDirectory, route_warmup},
    domain::authorization::Authority,
};
use redis::{AsyncCommands, aio::ConnectionManager};
use serde_json::json;
use std::{
    sync::{
        Arc,
        atomic::{AtomicI64, Ordering},
    },
    time::Duration,
};
use tokio::{
    sync::oneshot,
    time::{sleep, timeout},
};

// Observe L2 directly: reading through Directory would warm the cache under test.
async fn wait_for_version(redis: &mut ConnectionManager, key: &str, version: i64) -> Result<()> {
    timeout(Duration::from_secs(5), async {
        loop {
            if let Some(bytes) = redis.get::<_, Option<Vec<u8>>>(key).await? {
                let routes: Vec<Authority> = serde_json::from_slice(&bytes)?;
                if routes.first().and_then(|route| route.id) == Some(version) {
                    return Ok::<_, anyhow::Error>(());
                }
            }
            sleep(Duration::from_millis(10)).await;
        }
    })
    .await?
}

#[tokio::test]
#[ignore = "requires an isolated Redis 8"]
async fn retries_then_warms_idle_routes_after_expiry_and_eviction() -> Result<()> {
    let mut redis = redis::Client::open(std::env::var("CACHE_TEST_REDIS_URL")?)?
        .get_connection_manager()
        .await?;
    let key = AUTHORITIES.descriptor.key(&[]);
    ensure!(
        !redis.exists::<_, bool>(&key).await?,
        "expected empty route cache"
    );

    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
    let base = BaseClient::new(
        reqwest::Client::new(),
        &format!("http://{}", listener.local_addr()?),
    );
    let loads = Arc::new(AtomicI64::new(0));
    let counter = loads.clone();
    let app = Router::new().route(
        "/authority/list",
        get(move || async move {
            let id = counter.fetch_add(1, Ordering::SeqCst);
            if id == 0 {
                return Json(json!({"code": 500, "msg": "temporary failure"}));
            }
            Json(json!({"code": 200, "data": [{"id": id}]}))
        }),
    );
    let server = tokio::spawn(async move { axum::serve(listener, app).await });
    let cache = Cache::start(
        CacheConfig {
            local_ttl_jitter: 0.0,
            ..Default::default()
        },
        redis.clone(),
        EvictionConfig {
            redis_topic: uuid::Uuid::new_v4().to_string(),
            ..Default::default()
        },
        &[Contract {
            ttl: Duration::from_secs(1),
            ..AUTHORITIES
        }],
    )
    .await?;
    let directory = Arc::new(Directory {
        base,
        cache: Arc::new(cache),
    });
    let (stop, stopped) = oneshot::channel();
    let worker = tokio::spawn(route_warmup::run(
        directory.clone(),
        Duration::from_millis(40),
        stopped,
    ));

    wait_for_version(&mut redis, &key, 1).await?;
    assert_eq!(directory.authorities().await?[0].id, Some(1));
    assert_eq!(loads.load(Ordering::SeqCst), 2, "a hit must not call Base");
    wait_for_version(&mut redis, &key, 2).await?;
    directory.cache.evict([key.clone()].into()).await?;
    wait_for_version(&mut redis, &key, 3).await?;

    stop.send(()).expect("warmup exited before shutdown");
    timeout(Duration::from_secs(1), worker).await??;
    server.abort();
    redis.del::<_, ()>(&key).await?;
    Ok(())
}

#[tokio::test]
#[ignore = "requires an isolated Redis 8"]
async fn ticket_grants_are_live_and_navigation_is_shared_but_filtered() -> Result<()> {
    let redis = redis::Client::open(std::env::var("CACHE_TEST_REDIS_URL")?)?
        .get_connection_manager()
        .await?;
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
    let http = reqwest::Client::builder()
        .timeout(Duration::from_secs(3))
        .build()?;
    let base = BaseClient::new(http, &format!("http://{}", listener.local_addr()?));
    let tickets = Arc::new(AtomicI64::new(0));
    let navs = Arc::new(AtomicI64::new(0));
    let live = tickets.clone();
    let menus = navs.clone();
    let app = Router::new()
        .route(
            "/user/authorization/7",
            get(move || async move {
                let status = live.fetch_add(1, Ordering::SeqCst);
                Json(json!({"code":200,"data":{
                    "access":{"userId":7,"exists":true,"status":status},"routes":[],"roles":[]
                }}))
            }),
        )
        .route(
            "/menu/navigation",
            get(move || async move {
                menus.fetch_add(1, Ordering::SeqCst);
                Json(json!({"code":200,"data":{"a":[{"id":1}],"b":[{"id":2}],"other":[{"id":3}]}}))
            }),
        );
    let server = tokio::spawn(async move { axum::serve(listener, app).await });
    let cache = Cache::start(
        CacheConfig::default(),
        redis,
        EvictionConfig {
            redis_topic: uuid::Uuid::new_v4().to_string(),
            ..Default::default()
        },
        &[ROLE_NAVIGATION],
    )
    .await?;
    let directory = Directory {
        base,
        cache: Arc::new(cache),
    };
    let change: AuthCacheEvictMessage = serde_json::from_value(json!({
        "roleCodes":["a"],"evictMenus":true,"evictRoutes":false
    }))?;
    directory.evict(&change).await?;
    for status in [0, 1] {
        let snapshot = directory.authorization(Some(7), true).await?;
        assert_eq!(snapshot.access.unwrap().status, Some(status));
    }
    assert_eq!(tickets.load(Ordering::SeqCst), 2);
    let pair = directory.navigation(&["a".into(), "b".into()]).await?;
    assert_eq!(
        pair.iter().map(|m| m.id).collect::<Vec<_>>(),
        [Some(1), Some(2)]
    );
    assert_eq!(directory.navigation(&["b".into()]).await?[0].id, Some(2));
    assert_eq!(navs.load(Ordering::SeqCst), 1);
    directory.evict(&change).await?;
    assert_eq!(directory.navigation(&["a".into()]).await?[0].id, Some(1));
    assert_eq!(navs.load(Ordering::SeqCst), 2);
    directory.evict(&change).await?;
    server.abort();
    Arc::into_inner(directory.cache).unwrap().shutdown().await
}
