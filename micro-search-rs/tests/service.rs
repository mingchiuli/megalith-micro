//! Exercises the shipped binary against isolated Meilisearch, Redis and RabbitMQ instances.
use anyhow::{Context, Result, ensure};
use axum::{Json, Router, extract::Query, routing::get};
use lapin::{
    BasicProperties, Connection,
    options::*,
    types::{AMQPValue, FieldTable},
};
use reqwest::Client;
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    env,
    process::{Child, Command, Stdio},
    time::Duration,
};
use tokio::{net::TcpListener, time::sleep};
use uuid::Uuid;

struct Process(Child);
impl Drop for Process {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}
#[derive(Clone, Copy, Default)]
enum SnapshotFault {
    #[default]
    None,
    RepeatedCursor,
    SourceError,
}

struct Fixture {
    http: Client,
    port: u16,
    meili: String,
    key: String,
    public: String,
    admin: String,
    versions: String,
    blog: String,
    redis: u16,
    rabbit: u16,
    snapshot_fault: tokio::sync::watch::Sender<SnapshotFault>,
    advertised: std::sync::Arc<std::sync::atomic::AtomicU64>,
}
fn env_or(key: &str, default: &str) -> String {
    env::var(key).unwrap_or_else(|_| default.into())
}
impl Fixture {
    async fn new() -> Result<Self> {
        let id = Uuid::new_v4().simple();
        let port = TcpListener::bind("127.0.0.1:0").await?.local_addr()?.port();
        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let blog = format!("http://{}", listener.local_addr()?);
        let advertised = std::sync::Arc::new(std::sync::atomic::AtomicU64::new(1));
        let revision_count = advertised.clone();
        let (snapshot_fault, fault) = tokio::sync::watch::channel(SnapshotFault::default());
        let source = Router::new()
            .route(
                "/blog/index/status",
                get(move || {
                    let count = revision_count.load(std::sync::atomic::Ordering::Relaxed);
                    async move {
                        Json(json!({"code":200, "data":{
                            "readOnly":true, "readyEvents":0, "pausedEvents":0, "total":2,
                            "publishedTotal":1, "revisionTotal":count
                        }}))
                    }
                }),
            )
            .route(
                "/blog/index/snapshots",
                get(move |Query(q): Query<HashMap<String, String>>| {
                    let fault = *fault.borrow();
                    async move {
                        let mut row = blog_row(1, 10, "rebuilt");
                        row["description"] = Value::Null;
                        row["sensitiveContent"] = json!([{"type":1,"startIndex":0,"endIndex":1}]);
                        match fault {
                            SnapshotFault::SourceError => {
                                Json(json!({"code":9000,"msg":"source unavailable"}))
                            }
                            SnapshotFault::RepeatedCursor => Json(json!({"code":200,"data":[row]})),
                            SnapshotFault::None => batch(&q, "afterId", vec![row], false),
                        }
                    }
                }),
            )
            .route(
                "/blog/index/admin-snapshots",
                get(|Query(q): Query<HashMap<String, String>>| async move {
                    batch(&q, "afterId", vec![admin_row(1), admin_row(2)], true)
                }),
            )
            .route(
                "/blog/index/revision-snapshots",
                get(|Query(q): Query<HashMap<String, String>>| async move {
                    batch(&q, "afterRevisionId", vec![revision()], false)
                }),
            );
        tokio::spawn(async move { axum::serve(listener, source).await.unwrap() });
        Ok(Self {
            http: Client::new(),
            advertised,
            snapshot_fault,
            port,
            blog,
            meili: env_or("SEARCH_TEST_MEILI_URL", "http://127.0.0.1:7700"),
            key: env_or("SEARCH_TEST_MEILI_KEY", "integration-test-key"),
            redis: env_or("SEARCH_TEST_REDIS_PORT", "6379").parse()?,
            rabbit: env_or("SEARCH_TEST_RABBIT_PORT", "5672").parse()?,
            public: format!("public-{id}"),
            admin: format!("admin-{id}"),
            versions: format!("revision-{id}"),
        })
    }
    fn url(&self, path: &str) -> String {
        format!("http://127.0.0.1:{}{path}", self.port)
    }
    async fn launch(&self, maintenance: bool) -> Result<Process> {
        self.launch_with_engine(maintenance, &self.meili).await
    }
    async fn launch_with_engine(&self, maintenance: bool, engine: &str) -> Result<Process> {
        let child = Command::new(env!("CARGO_BIN_EXE_micro-search-rs"))
            .env("SERVER_PORT", self.port.to_string())
            .env("SERVER_ADDRESS", "127.0.0.1")
            .env("SPRING_DATA_REDIS_PORT", self.redis.to_string())
            .env("SPRING_DATA_REDIS_PASSWORD", "")
            .env("SPRING_RABBITMQ_PORT", self.rabbit.to_string())
            .env("SPRING_RABBITMQ_VIRTUAL_HOST", "search-test")
            .env("SPRING_RABBITMQ_USERNAME", "integration")
            .env("SPRING_RABBITMQ_PASSWORD", "integration")
            .env("MEGALITH_SEARCH_MEILISEARCH_URL", engine)
            .env("MEGALITH_SEARCH_MEILISEARCH_KEY", &self.key)
            .env("MEGALITH_SEARCH_INDEX_ALIAS", &self.public)
            .env("MEGALITH_SEARCH_INDEX_ADMIN_ALIAS", &self.admin)
            .env("MEGALITH_SEARCH_INDEX_REVISION_ALIAS", &self.versions)
            .env("MEGALITH_BLOG_BLOG_URL", &self.blog)
            .env(
                "MEGALITH_SEARCH_MAINTENANCE_ENABLED",
                maintenance.to_string(),
            )
            .env("MEGALITH_SEARCH_INDEX_REBUILD_BATCH_SIZE", "1")
            .env("RUST_LOG", "warn")
            .stdout(Stdio::null())
            .spawn()?;
        let mut child = Process(child);
        for _ in 0..160 {
            if self
                .http
                .get(self.url("/actuator/health"))
                .send()
                .await
                .is_ok_and(|r| r.status().is_success())
            {
                return Ok(child);
            }
            ensure!(
                child.0.try_wait()?.is_none(),
                "search exited before readiness"
            );
            sleep(Duration::from_millis(100)).await;
        }
        anyhow::bail!("search readiness timeout")
    }
    async fn index_uids(&self) -> Result<std::collections::BTreeSet<String>> {
        let list: Value = self
            .http
            .get(format!("{}/indexes?limit=10000", self.meili))
            .bearer_auth(&self.key)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Ok(list["results"]
            .as_array()
            .context("missing index list")?
            .iter()
            .filter_map(|v| v["uid"].as_str())
            .map(str::to_owned)
            .collect())
    }
    async fn post(&self, path: &str, body: Value) -> Result<Value> {
        let v: Value = self
            .http
            .post(self.url(path))
            .json(&body)
            .send()
            .await?
            .json()
            .await?;
        ensure!(v["code"] == 200, "{path}: {v}");
        Ok(v["data"].clone())
    }
    async fn await_doc(&self, index: &str, id: i64, field: &str, wanted: Value) -> Result<Value> {
        for _ in 0..200 {
            let v: Value = self
                .http
                .get(format!("{}/indexes/{index}/documents/{id}", self.meili))
                .bearer_auth(&self.key)
                .send()
                .await?
                .json()
                .await?;
            if v[field] == wanted {
                return Ok(v);
            }
            sleep(Duration::from_millis(50)).await;
        }
        anyhow::bail!("{index}/{id} did not reach expected {field}")
    }
}
fn batch(q: &HashMap<String, String>, cursor: &str, rows: Vec<Value>, nested: bool) -> Json<Value> {
    let after = q[cursor].parse::<i64>().unwrap();
    let limit = q["limit"].parse().unwrap();
    let rows = rows
        .into_iter()
        .filter(|v| {
            (if nested { &v["blog"] } else { v })["id"]
                .as_i64()
                .unwrap()
                > after
        })
        .take(limit)
        .collect::<Vec<_>>();
    Json(json!({"code":200,"data":rows}))
}
fn blog_row(id: i64, rev: i64, title: &str) -> Value {
    json!({"id":id,"userId":42,"title":title,"link":"cover","readCount":id,"revision":rev,"content":"full article body","status":0,"created":"2026-01-01T08:00:00","publishedAt":"2026-01-01T08:00:00"})
}
fn revision() -> Value {
    json!({"id":11,"blogId":1,"versionNo":1,"title":"published","createdBy":90,"historyGeneration":0,"renderMode":"NORMAL"})
}
fn admin_row(id: i64) -> Value {
    let mut data = json!({"blog":{"id":id,"userId":42,"adminRevision":8,"createdAt":"2026-01-01T00:00:00"},"draft":{"title":"草稿","draftRevision":2}});
    data["draft"]["content"] = format!("{} endpointneedle", "蓝".repeat(2000)).into();
    if id == 1 {
        data["blog"]["publishedRevisionId"] = 11.into();
        data["publishedRevision"] = revision();
        data["publishedRevision"]["content"] = "a".repeat(25000).into();
        data["publishedRevision"]["firstPublishedAt"] = "2026-01-15T08:00:00".into();
    }
    data
}
async fn publish(ch: &lapin::Channel, admin: bool, body: Value) -> Result<()> {
    let exchange = if admin {
        "blog.admin.change.fanout.exchange"
    } else {
        "blog.change.fanout.exchange"
    };
    let confirm = ch
        .basic_publish(
            exchange.into(),
            "".into(),
            BasicPublishOptions {
                mandatory: true,
                ..Default::default()
            },
            &serde_json::to_vec(&body)?,
            BasicProperties::default(),
        )
        .await?
        .await?;
    ensure!(
        confirm.is_ack() && confirm.take_message().is_none(),
        "event not routed"
    );
    Ok(())
}
#[tokio::test]
#[ignore = "requires isolated RabbitMQ, Redis and Meilisearch"]
async fn contracts_events_cursors_and_rebuild() -> Result<()> {
    let f = Fixture::new().await?;
    let faults = EngineFaults::default();
    let (proxy_url, proxy) = engine_proxy(&f, faults.clone()).await?;
    let normal = f.launch_with_engine(false, &proxy_url).await?;
    let rabbit = Connection::connect(
        &format!(
            "amqp://integration:integration@127.0.0.1:{}/search-test",
            f.rabbit
        ),
        Default::default(),
    )
    .await?;
    let ch = rabbit.create_channel().await?;
    ch.confirm_select(Default::default()).await?;
    verify_public_search_and_cursor(&f, &ch, &faults).await?;
    verify_admin_and_versions(&f, &ch, &faults).await?;
    verify_retry_delivery(&ch).await?;
    assert_eq!(
        f.http
            .post(f.url("/inner/search/index/rebuild"))
            .send()
            .await?
            .status(),
        409
    );
    stop_search(normal).await?;
    proxy.abort();
    let _maintenance = f.launch(true).await?;
    let indexes_before = f.index_uids().await?;
    f.advertised.store(3, std::sync::atomic::Ordering::Relaxed);
    assert_eq!(
        f.http
            .post(f.url("/inner/search/index/rebuild"))
            .send()
            .await?
            .status(),
        409
    );
    f.await_doc(&f.public, 1, "deleted", true.into()).await?;
    assert_eq!(f.index_uids().await?, indexes_before);
    f.advertised.store(1, std::sync::atomic::Ordering::Relaxed);
    for (fault, status) in [
        (SnapshotFault::RepeatedCursor, 409),
        (SnapshotFault::SourceError, 500),
    ] {
        f.snapshot_fault.send_replace(fault);
        assert_eq!(
            f.http
                .post(f.url("/inner/search/index/rebuild"))
                .send()
                .await?
                .status(),
            status
        );
        assert_eq!(f.index_uids().await?, indexes_before);
        f.await_doc(&f.public, 1, "deleted", true.into()).await?;
    }
    f.snapshot_fault.send_replace(SnapshotFault::None);
    let rebuilt = f.post("/inner/search/index/rebuild", Value::Null).await?;
    let indexes = rebuilt["indexes"]
        .as_array()
        .context("missing index report")?;
    assert_eq!(
        indexes
            .iter()
            .map(|v| v["documents"].as_u64().unwrap())
            .collect::<Vec<_>>(),
        [1, 2, 1]
    );
    f.await_doc(&f.public, 1, "title", "rebuilt".into()).await?;
    f.await_doc(
        &f.public,
        1,
        "sensitiveContent",
        json!([{"type":1,"startIndex":0,"endIndex":1}]),
    )
    .await?;
    f.await_doc(&f.admin, 1, "historyGeneration", 0.into())
        .await?;
    f.await_doc(&f.admin, 1, "publishedTitle", "published".into())
        .await?;
    f.await_doc(&f.versions, 11, "historyKey", "g0".into())
        .await?;
    f.await_doc(&f.public, 1, "publishedAt", "2026-01-01T08:00:00".into())
        .await?;
    let old = indexes[0]["previousIndex"].as_str().unwrap();
    f.await_doc(old, 1, "deleted", true.into()).await?;
    drop(_maintenance);
    verify_lost_swap_response(&f).await?;
    Ok(())
}

async fn stop_search(mut process: Process) -> Result<()> {
    let status = Command::new("kill")
        .args(["-TERM", &process.0.id().to_string()])
        .status()?;
    ensure!(status.success(), "could not stop search");
    tokio::time::timeout(Duration::from_secs(10), async {
        loop {
            if let Some(status) = process.0.try_wait()? {
                ensure!(
                    status.success(),
                    "search failed to shut down cleanly: {status}"
                );
                return Ok(());
            }
            sleep(Duration::from_millis(20)).await;
        }
    })
    .await?
}

// Force just the pointer into its refresh window, not the backing list. No wall-clock
// wait for the production TTL, and promotion must select the exact staged snapshot.
async fn verify_warmup(f: &Fixture, cursor: &str, faults: &EngineFaults) -> Result<()> {
    use redis::AsyncCommands;
    let mut redis = redis::Client::open(format!("redis://127.0.0.1:{}/", f.redis))?
        .get_multiplexed_async_connection()
        .await?;
    let prefix = format!("megalith:search:{}", f.public);
    let epoch: String = redis.get(format!("{prefix}:public-epoch")).await?;
    let active = format!("{prefix}:cards:{epoch}");
    let next = format!("{active}:next");
    let first = || async {
        f.http
            .get(f.url("/inner/blog/public/recommendations/feed?size=2"))
            .send()
            .await?
            .error_for_status()?
            .json::<Value>()
            .await
    };
    assert!(!redis.exists::<_, bool>(&next).await?);
    faults
        .fail_fetch
        .store(true, std::sync::atomic::Ordering::SeqCst);
    assert!(redis.pexpire::<_, bool>(&active, 14000).await?);
    assert_eq!(first().await?["data"]["nextCursor"], cursor);
    tokio::time::timeout(Duration::from_secs(3), faults.failed.notified()).await?;
    assert!(!redis.exists::<_, bool>(&next).await?);
    // An untouched current pointer still serves requests after a failed speculative scan.
    assert!(redis.pttl::<_, i64>(&active).await? <= 14000);
    assert_eq!(first().await?["data"]["nextCursor"], cursor);
    let staged = tokio::time::timeout(Duration::from_secs(8), async {
        loop {
            if let Some(id) = redis.get::<_, Option<String>>(&next).await? {
                return Ok::<_, redis::RedisError>(id);
            }
            sleep(Duration::from_millis(25)).await;
        }
    })
    .await??;
    assert_eq!(first().await?["data"]["nextCursor"], cursor);
    redis.del::<_, ()>(&active).await?;
    let promoted = first().await?;
    assert_eq!(promoted["data"]["content"][0]["id"], 1);
    assert_eq!(redis.get::<_, String>(&active).await?, staged);
    assert!(!redis.exists::<_, bool>(&next).await?);
    Ok(())
}

#[derive(Clone, Default)]
struct EngineFaults {
    history_calls: std::sync::Arc<std::sync::atomic::AtomicUsize>,
    fail_fetch: std::sync::Arc<std::sync::atomic::AtomicBool>,
    count_fetches: std::sync::Arc<std::sync::atomic::AtomicUsize>,
    failed: std::sync::Arc<tokio::sync::Notify>,
    swaps: std::sync::Arc<std::sync::Mutex<Vec<Value>>>,
}

async fn engine_proxy(
    f: &Fixture,
    faults: EngineFaults,
) -> Result<(String, tokio::task::JoinHandle<()>)> {
    use axum::{
        body::Bytes,
        http::{Method, StatusCode, Uri},
        response::IntoResponse,
    };
    let engine = f.meili.clone();
    let history = f.versions.clone();
    let key = f.key.clone();
    let client = f.http.clone();
    let proxy = Router::new().fallback(move |method: Method, uri: Uri, body: Bytes| {
        if uri.to_string().contains(&history) {
            faults
                .history_calls
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        }
        let (client, engine, key, faults) =
            (client.clone(), engine.clone(), key.clone(), faults.clone());
        async move {
            if uri.path().ends_with("/documents/fetch")
                && serde_json::from_slice::<Value>(&body).unwrap()["ids"].is_array()
            {
                faults
                    .count_fetches
                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            }
            if uri.path().ends_with("/documents/fetch")
                && faults
                    .fail_fetch
                    .swap(false, std::sync::atomic::Ordering::SeqCst)
            {
                faults.failed.notify_one();
                return (
                    StatusCode::SERVICE_UNAVAILABLE,
                    Json(json!({"code":"fetch_failed"})),
                )
                    .into_response();
            }
            let response = client
                .request(method, format!("{engine}{uri}"))
                .bearer_auth(key)
                .header("content-type", "application/json")
                .body(body.clone())
                .send()
                .await
                .unwrap();
            if uri.path() == "/swap-indexes" {
                assert!(response.status().is_success());
                faults
                    .swaps
                    .lock()
                    .unwrap()
                    .push(serde_json::from_slice(&body).unwrap());
                return (
                    StatusCode::BAD_GATEWAY,
                    Json(json!({"code":"lost_response"})),
                )
                    .into_response();
            }
            (response.status(), response.bytes().await.unwrap()).into_response()
        }
    });
    let socket = TcpListener::bind("127.0.0.1:0").await?;
    let url = format!("http://{}", socket.local_addr()?);
    let listener = tokio::spawn(async move { axum::serve(socket, proxy).await.unwrap() });
    Ok((url, listener))
}

// Forward the swap to the engine, then lose its response at the HTTP boundary.
async fn verify_lost_swap_response(f: &Fixture) -> Result<()> {
    let faults = EngineFaults::default();
    let (url, listener) = engine_proxy(f, faults.clone()).await?;
    let _process = f.launch_with_engine(true, &url).await?;
    assert_eq!(
        f.http
            .post(f.url("/inner/search/index/rebuild"))
            .send()
            .await?
            .status(),
        500
    );
    let swaps = faults.swaps.lock().unwrap().clone();
    assert_eq!(swaps.len(), 1);
    let existing = f.index_uids().await?;
    for pair in swaps[0].as_array().unwrap() {
        assert!(existing.contains(pair["indexes"][1].as_str().unwrap()));
    }
    listener.abort();
    Ok(())
}

async fn verify_public_search_and_cursor(
    f: &Fixture,
    ch: &lapin::Channel,
    faults: &EngineFaults,
) -> Result<()> {
    for id in 1..=5 {
        let mut blog = blog_row(id, 1, "缓存失效");
        blog["content"] =
            format!("{}article {}", "before ".repeat(100), "after ".repeat(100)).into();
        publish(
            ch,
            false,
            json!({"operation":1,"revision":1,"blogSnapshot":blog}),
        )
        .await?;
        f.await_doc(&f.public, id, "revision", 1.into()).await?;
    }
    let page: Value = f
        .http
        .get(f.url("/search/public/blog"))
        .query(&[
            ("currentPage", "1"),
            ("keywords", "缓存"),
            ("allInfo", "false"),
        ])
        .send()
        .await?
        .json()
        .await?;
    assert_eq!(page["data"]["totalElements"], 5);
    assert_eq!(page["data"]["last"], true);
    assert_eq!(page["data"]["content"][0]["created"], "2026-01-01 08:00:00");
    for all in [false, true] {
        let matches: Value = f
            .http
            .get(f.url(&format!(
                "/search/public/blog?currentPage=1&keywords=article&allInfo={all}"
            )))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        let hit = &matches["data"]["content"][0];
        assert!(hit.get("content").is_none());
        let snippet = hit["highlight"]["content"][0].as_str().unwrap();
        assert!(snippet.contains("article</b>"));
        assert!(snippet.split_whitespace().count() < 60);
    }
    let missing: Value = f
        .http
        .get(f.url("/search/public/blog?currentPage=1&keywords=zzzz&allInfo=true"))
        .send()
        .await?
        .json()
        .await?;
    assert_eq!(missing["data"]["totalElements"], 0);
    assert_eq!(missing["data"]["empty"], true);
    assert_eq!(missing["data"]["last"], true);
    assert_eq!(page["data"]["content"][0]["link"], "cover");
    assert!(page["data"]["content"][0]["highlight"]["title"].is_array());
    assert!(
        f.http
            .get(f.url("/search/public/blog?currentPage=1"))
            .send()
            .await?
            .status()
            .is_client_error()
    );
    let feed = "/inner/blog/public/recommendations/feed";
    let first: Value = f
        .http
        .get(f.url(feed))
        .query(&[("size", "2")])
        .send()
        .await?
        .json()
        .await?;
    assert_eq!(first["data"]["content"][0]["id"], 5);
    assert!(first["data"]["content"][0].get("content").is_none());
    let cursor = first["data"]["nextCursor"]
        .as_str()
        .context("missing cursor")?;
    let warm: Value = f
        .http
        .get(f.url(feed))
        .query(&[("size", "2")])
        .send()
        .await?
        .json()
        .await?;
    assert_eq!(warm["data"]["nextCursor"], cursor);
    f.post(
        "/inner/blog/views/batch",
        json!([{"blogId":1,"readCount":150},{"blogId":1,"readCount":12}]),
    )
    .await?;
    let second: Value = f
        .http
        .get(f.url(feed))
        .query(&[("size", "2"), ("cursor", cursor)])
        .send()
        .await?
        .json()
        .await?;
    assert_eq!(second["data"]["content"][0]["id"], 3);
    assert_eq!(second["data"]["restart"], false);
    let invalid = f
        .http
        .get(f.url(feed))
        .query(&[("size", "2"), ("cursor", "bad")])
        .send()
        .await?;
    assert_eq!(invalid.status(), 400);
    let expired = base64::Engine::encode(
        &base64::engine::general_purpose::URL_SAFE_NO_PAD,
        serde_json::to_vec(&json!({"version":2,"snapshot":Uuid::new_v4(),"offset":2}))?,
    );
    let restarted: Value = f
        .http
        .get(f.url(feed))
        .query(&[("size", "2"), ("cursor", &expired)])
        .send()
        .await?
        .json()
        .await?;
    assert_eq!(restarted["data"]["restart"], true);
    assert_eq!(restarted["data"]["nextCursor"], cursor);
    verify_warmup(f, cursor, faults).await?;
    let mut row = blog_row(1, 2, "new");
    publish(
        ch,
        false,
        json!({"operation":2,"revision":2,"blogSnapshot":row}),
    )
    .await?;
    let projected = f.await_doc(&f.public, 1, "revision", 2.into()).await?;
    assert_eq!(projected["readCount"], 150);
    let refreshed: Value = f
        .http
        .get(f.url(feed))
        .query(&[("size", "2"), ("cursor", cursor)])
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    assert_eq!(refreshed["data"]["restart"], true);
    assert_eq!(refreshed["data"]["content"][0]["id"], 1);
    publish(ch, true, admin_row(1)).await?;
    f.await_doc(&f.admin, 1, "adminRevision", 8.into()).await?;
    let query = json!({"userId":42,"allData":false,"page":1,"pageSize":5,"draftOnly":true,"keywords":"草稿"});
    let fetches = || {
        faults
            .count_fetches
            .load(std::sync::atomic::Ordering::Relaxed)
    };
    let before = fetches();
    let page = f.post("/inner/blog/admin/search", query.clone()).await?;
    assert_eq!(page["content"][0]["readCount"], 150);
    assert_eq!(fetches(), before + 1);
    let mut export = query.clone();
    export["idsOnly"] = true.into();
    assert_eq!(
        f.post("/inner/blog/admin/search", export).await?["content"],
        json!([{"id":1}])
    );
    // Model a concurrent writer holding the lock but not yet retiring this epoch.
    use redis::AsyncCommands;
    let mut redis = redis::Client::open(format!("redis://127.0.0.1:{}/", f.redis))?
        .get_multiplexed_async_connection()
        .await?;
    let lock = format!("megalith:search:{}:snapshot", f.public);
    let acquired: Option<String> = redis::cmd("SET")
        .arg(&lock)
        .arg("busy")
        .arg("NX")
        .arg("EX")
        .arg(15)
        .query_async(&mut redis)
        .await?;
    ensure!(acquired.is_some(), "unexpected public writer");
    let warm = tokio::time::timeout(
        Duration::from_secs(5),
        f.post("/inner/blog/admin/search", query.clone()),
    )
    .await??;
    redis.del::<_, ()>(&lock).await?;
    assert_eq!(warm["content"][0]["readCount"], 150);
    assert_eq!(
        fetches(),
        before + 1,
        "neither export nor a hit should fetch counts"
    );
    let prefix = format!("megalith:search:{}", f.public);
    let epoch_key = format!("{prefix}:public-epoch");
    let epoch: String = redis.get(&epoch_key).await?;
    let original = format!("{prefix}:counts:{epoch}");
    assert!(redis.pexpire::<_, bool>(&original, 60_000).await?);
    for (id, count, expected) in [(2, 8, 150), (1, 160, 160)] {
        f.post(
            "/inner/blog/views/batch",
            json!([{"blogId":id,"readCount":count}]),
        )
        .await?;
        let after_sync = fetches();
        let refreshed = f.post("/inner/blog/admin/search", query.clone()).await?;
        assert_eq!(refreshed["content"][0]["readCount"], expected);
        assert_eq!(
            fetches(),
            after_sync,
            "count sync should not cool the admin page"
        );
    }
    let current: String = redis.get(&epoch_key).await?;
    assert_ne!(current, epoch);
    assert!(!redis.exists::<_, bool>(&original).await?);
    let ttl: i64 = redis.pttl(format!("{prefix}:counts:{current}")).await?;
    assert!(
        (1..=60_000).contains(&ttl),
        "count updates must not extend expiry"
    );
    publish(
        ch,
        false,
        json!({"operation":3,"revision":3,"blogSnapshot":row}),
    )
    .await?;
    f.await_doc(&f.public, 1, "deleted", true.into()).await?;
    let after_remove: Value = f
        .http
        .get(f.url(feed))
        .query(&[
            ("size", "2"),
            ("cursor", refreshed["data"]["nextCursor"].as_str().unwrap()),
        ])
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    assert_eq!(after_remove["data"]["restart"], true);
    assert!(
        after_remove["data"]["content"]
            .as_array()
            .unwrap()
            .iter()
            .all(|row| row["id"] != 1)
    );
    row["title"] = "stale".into();
    publish(
        ch,
        false,
        json!({"operation":2,"revision":2,"blogSnapshot":row}),
    )
    .await?;
    f.post(
        "/inner/blog/views/batch",
        json!([{"blogId":1,"readCount":300}]),
    )
    .await?;
    let removed = f.await_doc(&f.public, 1, "revision", 3.into()).await?;
    assert!(removed.get("title").is_none());
    let page = f.post("/inner/blog/admin/search", query).await?;
    assert_eq!(page["content"][0]["id"], 1);
    assert!(page["content"][0]["readCount"].is_null());
    Ok(())
}

async fn verify_admin_and_versions(
    f: &Fixture,
    ch: &lapin::Channel,
    faults: &EngineFaults,
) -> Result<()> {
    publish(ch, true, admin_row(1)).await?;
    f.await_doc(&f.admin, 1, "adminRevision", 8.into()).await?;
    let query = json!({"userId":42,"allData":false,"page":1,"pageSize":5,"draftOnly":true,"keywords":"草稿"});
    assert_eq!(
        f.post("/inner/blog/admin/search", query.clone()).await?["content"][0]["title"],
        "草稿"
    );
    let mut compact = query.clone();
    compact["compact"] = true.into();
    compact["keywords"] = "endpointneedle".into();
    let draft = f.post("/inner/blog/admin/search", compact.clone()).await?;
    assert_eq!(draft["content"][0]["content"], "蓝".repeat(121));
    assert_eq!(draft["content"][0]["adminRevision"], 8);
    compact["draftOnly"] = false.into();
    compact["keywords"] = "".into();
    let published = f.post("/inner/blog/admin/search", compact.clone()).await?;
    assert_eq!(published["content"][0]["content"], "a".repeat(121));
    compact["compact"] = false.into();
    let legacy = f.post("/inner/blog/admin/search", compact).await?;
    assert_eq!(legacy["content"][0]["content"], "a".repeat(25000));
    let mut denied = query;
    denied["userId"] = 9.into();
    assert_eq!(
        f.post("/inner/blog/admin/search", denied).await?["total"],
        0
    );
    let versions = f
        .post(
            "/inner/blog/revisions/search",
            json!({"blogId":1,"userId":42,"page":1,"pageSize":10}),
        )
        .await?;
    assert_eq!(versions["content"][0]["currentPublished"], true);
    let restricted = f
        .post(
            "/inner/blog/revisions/search",
            json!({"blogId":1,"userId":41,"page":1,"pageSize":1}),
        )
        .await?;
    assert_eq!(restricted["total"], 0);
    // Live scope wins over a lagging admin document, without losing owner or generation filters.
    let mut scope = json!({"blogId":1,"ownerId":42,"userId":42,"page":1,"pageSize":10,
        "historyGeneration":0,"publishedRevisionId":999});
    let live = f
        .post("/inner/blog/revisions/search", scope.clone())
        .await?;
    assert_eq!(live["content"][0]["currentPublished"], false);
    scope["userId"] = 41.into();
    assert_eq!(
        f.post("/inner/blog/revisions/search", scope.clone())
            .await?["total"],
        0
    );
    scope["allData"] = true.into();
    scope["historyGeneration"] = 999.into();
    assert_eq!(
        f.post("/inner/blog/revisions/search", scope).await?["total"],
        0
    );
    // The admin contract exposes exact page totals above Meilisearch's default cap.
    let documents = (1001..=2005)
        .map(|id| {
            json!({
                "id":id, "publishedRevisionId":id, "ownerKey":"u77", "deleted":false,
                "publishedTitle":"archived", "status":0, "createdMillis":0
            })
        })
        .collect::<Vec<_>>();
    let task: Value = f
        .http
        .post(format!("{}/indexes/{}/documents", f.meili, f.admin))
        .bearer_auth(&f.key)
        .json(&documents)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    let uid = task["taskUid"]
        .as_u64()
        .context("missing Meilisearch task")?;
    for _ in 0..200 {
        let task: Value = f
            .http
            .get(format!("{}/tasks/{uid}", f.meili))
            .bearer_auth(&f.key)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        if task["status"] == "succeeded" {
            break;
        }
        ensure!(task["status"] != "failed", "bulk indexing failed");
        sleep(Duration::from_millis(50)).await;
    }
    let last = f
        .post(
            "/inner/blog/admin/search",
            json!({"userId":77,"allData":false,"page":101,"pageSize":10}),
        )
        .await?;
    assert_eq!(last["total"], 1005);
    assert_eq!(last["content"].as_array().unwrap().len(), 5);
    let mut stale = admin_row(1);
    stale["blog"]["adminRevision"] = 7.into();
    stale["draft"]["title"] = "old".into();
    stale["revision"] = revision();
    stale["revision"]["id"] = 12.into();
    stale["publishedRevision"]
        .as_object_mut()
        .unwrap()
        .remove("firstPublishedAt");
    publish(ch, true, stale).await?;
    // This version is only delivered by the late event. Wait for its writer to release the article.
    f.await_doc(&f.versions, 12, "articleKey", "b1".into())
        .await?;
    wait_article_unlock(f, 1).await?;
    f.await_doc(
        &f.versions,
        11,
        "firstPublishedAt",
        "2026-01-15T08:00:00".into(),
    )
    .await?;
    let doc = f.await_doc(&f.admin, 1, "adminRevision", 8.into()).await?;
    assert_eq!(doc["draftTitle"], "草稿");

    let mut recovered = admin_row(1);
    recovered["operation"] = "RECOVER".into();
    recovered["blog"]["historyGeneration"] = 50.into();
    recovered["blog"]["publishedRevisionId"] = 50.into();
    recovered["publishedRevision"]["id"] = 50.into();
    publish(ch, true, recovered.clone()).await?;
    f.await_doc(&f.admin, 1, "historyGeneration", 50.into())
        .await?;
    wait_article_unlock(f, 1).await?;
    let history_calls = || {
        faults
            .history_calls
            .load(std::sync::atomic::Ordering::Relaxed)
    };
    let before = history_calls();
    recovered["operation"] = "DRAFT_UPSERT".into();
    recovered["blog"]["adminRevision"] = 9.into();
    recovered["draft"]["title"] = "changed draft".into();
    publish(ch, true, recovered).await?;
    let updated = f.await_doc(&f.admin, 1, "adminRevision", 9.into()).await?;
    assert_eq!(updated["draftTitle"], "changed draft");
    assert_eq!(updated["publishedContent"], "a".repeat(25000));
    assert_eq!(history_calls(), before);

    let mut delete = admin_row(1);
    delete["operation"] = "DELETE".into();
    publish(ch, true, delete).await?;
    f.await_doc(&f.versions, 12, "code", "document_not_found".into())
        .await?;
    wait_article_unlock(f, 1).await?;
    let after = f
        .post(
            "/inner/blog/revisions/search",
            json!({"blogId":1,"userId":42,"page":1,"pageSize":10}),
        )
        .await?;
    assert_eq!(after["total"], 1);
    assert_eq!(after["content"][0]["id"], 50);
    Ok(())
}

async fn wait_article_unlock(f: &Fixture, article: i64) -> Result<()> {
    let mut conn = redis::Client::open(format!("redis://127.0.0.1:{}/", f.redis))?
        .get_multiplexed_async_connection()
        .await?;
    let key = format!("megalith:search:{}:{article}:lock", f.admin);
    tokio::time::timeout(Duration::from_secs(10), async {
        while redis::cmd("EXISTS")
            .arg(&key)
            .query_async::<bool>(&mut conn)
            .await?
        {
            sleep(Duration::from_millis(10)).await;
        }
        Ok::<_, redis::RedisError>(())
    })
    .await??;
    Ok(())
}

async fn verify_retry_delivery(ch: &lapin::Channel) -> Result<()> {
    ch.basic_publish(
        "".into(),
        "blog.change.queue.es".into(),
        Default::default(),
        b"retry-me",
        BasicProperties::default(),
    )
    .await?
    .await?;
    let mut delayed = false;
    for _ in 0..80 {
        if let Some(msg) = ch
            .basic_get("blog.change.queue.es.retry.1".into(), Default::default())
            .await?
        {
            assert_eq!(msg.data, b"retry-me");
            assert_eq!(
                msg.properties
                    .headers()
                    .as_ref()
                    .and_then(|t| t.inner().get("x-megalith-retry-count")),
                Some(&AMQPValue::LongInt(1))
            );
            msg.ack(Default::default()).await?;
            delayed = true;
            break;
        }
        sleep(Duration::from_millis(25)).await;
    }
    assert!(delayed);
    let mut h = FieldTable::default();
    h.insert("x-megalith-retry-count".into(), AMQPValue::LongInt(3));
    ch.basic_publish(
        "".into(),
        "blog.change.queue.es".into(),
        Default::default(),
        b"invalid",
        BasicProperties::default().with_headers(h),
    )
    .await?
    .await?;
    let mut dead = false;
    for _ in 0..100 {
        if let Some(d) = ch
            .basic_get("blog.change.queue.es.dlq".into(), Default::default())
            .await?
        {
            assert_eq!(d.data, b"invalid");
            d.ack(Default::default()).await?;
            dead = true;
            break;
        }
        sleep(Duration::from_millis(50)).await;
    }
    assert!(dead);
    Ok(())
}
