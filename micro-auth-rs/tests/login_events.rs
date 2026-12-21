use anyhow::{Result, ensure};
use axum::{Json, Router, routing::get};
use cache_rs::{Cache, CacheConfig, EvictionConfig};
use megalith_api::{client::BaseClient, user::USER_LOGGED_IN_EXCHANGE};
use megalith_service_runtime::{messaging, tasks::BackgroundTasks};
use micro_auth_rs::{
    adapter::{
        inbound::http,
        outbound::{
            codes::CodeStore,
            directory::{AUTHORITIES, Directory},
            login_events::LoginPublisher,
        },
    },
    application::{
        Auth, CookiePolicy,
        ports::{Delivery, LoginStore},
    },
    domain::{
        Channel,
        token::{Tokens, now_ms},
    },
};
use redis::AsyncCommands;
use serde_json::json;
use std::{sync::Arc, time::Duration};
use tokio::{
    sync::mpsc,
    time::{sleep, timeout},
};
use uuid::Uuid;

struct NoDelivery;
#[async_trait::async_trait]
impl Delivery for NoDelivery {
    async fn email(&self, _: &str, _: &str) -> Result<()> {
        unreachable!()
    }
    async fn sms(&self, _: &str, _: &str) -> Result<()> {
        unreachable!()
    }
}

#[tokio::test]
#[ignore = "requires isolated Redis and RabbitMQ"]
async fn login_publishes_only_successful_authentication_and_waits_for_routing() -> Result<()> {
    let mut redis = redis::Client::open(std::env::var("CACHE_TEST_REDIS_URL")?)?
        .get_connection_manager()
        .await?;
    let route_key = AUTHORITIES.descriptor.key(&[]);
    ensure!(
        !redis.exists::<_, bool>(&route_key).await?,
        "expected isolated route cache"
    );
    let amqp = std::env::var("CACHE_TEST_AMQP_URL")?;
    let (tx, mut events) = mpsc::unbounded_channel();
    let consumer = messaging::consume(
        amqp.clone(),
        "user.logged.in.queue.base",
        USER_LOGGED_IN_EXCHANGE,
        move |data| {
            let tx = tx.clone();
            async move {
                tx.send(serde_json::from_slice::<serde_json::Value>(&data)?)?;
                Ok(())
            }
        },
    );
    timeout(Duration::from_secs(5), async {
        while !consumer.readiness().ready() {
            sleep(Duration::from_millis(20)).await;
        }
    })
    .await?;
    let app = Router::new()
        .route(
            "/user/login/snapshot",
            get(|| async {
                Json(json!({"code":200,"data":{
                    "userId":101,"enabledRole":true,"status":0,"nickname":"Reader",
                    "menus":[{"id":1,"parentId":0,"status":0}]
                }}))
            }),
        )
        .route(
            "/authority/list",
            get(|| async {
                Json(json!({"code":200,"data":[
                    {"methodType":"GET","routePattern":"/token/userinfo","type":0},
                    {"methodType":"GET","routePattern":"/auth/menu/nav","type":0}
                ]}))
            }),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
    let base = BaseClient::new(
        reqwest::Client::new(),
        &format!("http://{}", listener.local_addr()?),
    );
    let server = tokio::spawn(async move { axum::serve(listener, app).await });
    let cache = Cache::start(
        CacheConfig::default(),
        redis.clone(),
        EvictionConfig {
            redis_topic: Uuid::new_v4().to_string(),
            ..Default::default()
        },
        &[AUTHORITIES],
    )
    .await?;
    let directory = Arc::new(Directory {
        base,
        cache: Arc::new(cache),
    });
    let codes = Arc::new(CodeStore {
        redis: redis.clone(),
        attempts: 3,
        password_window_ms: 900000,
        password_attempts: 3,
    });
    let auth = Auth {
        tasks: BackgroundTasks::default(),
        directory: directory.clone(),
        tokens: Tokens::new(
            &"x".repeat(64),
            "auth".into(),
            "api".into(),
            900,
            604800,
            60,
        )?,
        codes: codes.clone(),
        login_events: Arc::new(LoginPublisher::new(amqp)),
        delivery: Arc::new(NoDelivery),
        cookies: CookiePolicy {
            path: "/".into(),
            secure: true,
            same_site: "Lax".into(),
        },
    };
    let name = Uuid::new_v4().to_string();
    let client = reqwest::Client::builder()
        .pool_max_idle_per_host(0)
        .timeout(Duration::from_secs(6))
        .build()?;
    let login = |url: String, code: &str| {
        client
            .post(url)
            .json(&json!({"loginType":"EMAIL","principal":name,"credential":code}))
            .send()
    };
    let bind = |auth: Auth| async move {
        let socket = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/login", socket.local_addr().unwrap());
        let task = tokio::spawn(async move { axum::serve(socket, http::router(auth)).await });
        (url, task)
    };
    let (url, serving) = bind(auth.clone()).await;
    assert!(
        codes
            .reserve(Channel::Email, &name, "aB09x", "fixture")
            .await?
    );
    codes.password_failure(101).await?;
    let denied = login(url.clone(), "wrong").await?;
    assert_eq!(denied.status(), 401);
    assert!(!denied.headers().contains_key("set-cookie"));
    assert!(redis.exists::<_, bool>("password_failures:101").await?);
    let before = now_ms();
    let response = login(url, "aB09x").await?;
    let after = now_ms();
    assert_eq!(response.status(), 200);
    assert_eq!(response.headers().get_all("set-cookie").iter().count(), 2);
    assert_eq!(
        response.json::<serde_json::Value>().await?["data"]["user"]["nickname"],
        "Reader"
    );
    assert!(!redis.exists::<_, bool>("password_failures:101").await?);
    let event = timeout(Duration::from_secs(3), events.recv())
        .await?
        .unwrap();
    let id = Uuid::parse_str(event["eventId"].as_str().unwrap())?;
    let time = event["occurredAt"].as_u64().unwrap();
    assert!((before..=after).contains(&time));
    assert_eq!(
        event,
        json!({"eventId":id.to_string(),"userId":101,"loginType":"EMAIL","occurredAt":time})
    );
    serving.abort();
    let _ = serving.await;

    let (url, serving) = bind(Auth {
        login_events: Arc::new(LoginPublisher::new("amqp://127.0.0.1:0".into())),
        ..auth
    })
    .await;
    assert!(
        codes
            .reserve(Channel::Email, &name, "aB09x", "fixture")
            .await?
    );
    let failed = login(url, "aB09x").await?;
    assert_eq!(failed.status(), 503);
    assert!(!failed.headers().contains_key("set-cookie"));
    serving.abort();
    let _ = serving.await;
    consumer.shutdown().await;
    assert!(events.try_recv().is_err());
    directory.cache.evict([route_key].into()).await?;
    server.abort();
    let directory = Arc::into_inner(directory).unwrap();
    Arc::into_inner(directory.cache).unwrap().shutdown().await
}
