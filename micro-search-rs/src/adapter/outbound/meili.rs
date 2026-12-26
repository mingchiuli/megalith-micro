use crate::application::{ports::SearchIndexes, rebuild::IndexWriter};
use crate::config::Settings;
use crate::domain::IndexKind;
use anyhow::{Context, Result, bail};
use reqwest::{Client, Method, StatusCode};
use serde_json::{Value, json};
use std::time::Duration;

#[derive(Clone)]
pub struct Meili {
    http: Client,
    base: String,
    key: String,
    timeout: Duration,
}
impl Meili {
    pub fn new(http: Client, c: &Settings) -> Self {
        Self {
            http,
            base: c.engine.clone(),
            key: c.key.clone(),
            timeout: c.task_timeout,
        }
    }
    async fn send(
        &self,
        method: Method,
        path: &str,
        body: Option<&Value>,
        missing: Option<&str>,
    ) -> Result<Option<Value>> {
        static DURATION: std::sync::LazyLock<opentelemetry::metrics::Histogram<f64>> =
            std::sync::LazyLock::new(|| {
                opentelemetry::global::meter("micro-search")
                    .f64_histogram("megalith.meili.request.duration")
                    .with_unit("s")
                    .build()
            });
        // No URLs, IDs, query text or document data in metric dimensions.
        let operation = match path {
            "/health" => "health",
            p if p.starts_with("/tasks") => "task",
            p if p.ends_with("/search") => "search",
            p if p.ends_with("/documents/fetch") => "fetch",
            _ if method == Method::GET => "read",
            _ => "write",
        };
        let mut req = self
            .http
            .request(method, format!("{}{path}", self.base))
            .headers(megalith_otel::trace_headers());
        if !self.key.is_empty() {
            req = req.bearer_auth(&self.key);
        }
        if let Some(b) = body {
            req = req.json(b);
        }
        let started = std::time::Instant::now();
        let response = async {
            let res = req.send().await?;
            Ok::<_, reqwest::Error>((res.status(), res.json::<Value>().await?))
        }
        .await;
        DURATION.record(
            started.elapsed().as_secs_f64(),
            &[
                opentelemetry::KeyValue::new("operation", operation),
                opentelemetry::KeyValue::new(
                    "http.response.status_code",
                    response.as_ref().map_or(0, |(s, _)| i64::from(s.as_u16())),
                ),
            ],
        );
        let (status, value) = response?;
        if !status.is_success() {
            if status == StatusCode::NOT_FOUND
                && missing.is_some()
                && missing == value["code"].as_str()
            {
                return Ok(None);
            }
            bail!("Meilisearch {path}: {status} ({})", value["code"]);
        }
        Ok(Some(value))
    }
    async fn get(&self, path: &str) -> Result<Value> {
        self.send(Method::GET, path, None, None)
            .await?
            .context("missing response")
    }
    async fn post(&self, path: &str, body: Value) -> Result<Value> {
        self.send(Method::POST, path, Some(&body), None)
            .await?
            .context("missing response")
    }
    async fn wait(&self, id: u64) -> Result<()> {
        tokio::time::timeout(self.timeout, async {
            loop {
                let task = self.get(&format!("/tasks/{id}")).await?;
                match task["status"].as_str() {
                    Some("succeeded") => return Ok(()),
                    Some("enqueued" | "processing") => {
                        tokio::time::sleep(Duration::from_millis(25)).await
                    }
                    _ => bail!(
                        "Meilisearch task {id} did not succeed: {}",
                        task["error"]["code"]
                    ),
                }
            }
        })
        .await
        .with_context(|| format!("Meilisearch task {id} pending"))?
    }
    async fn task(&self, method: Method, path: &str, body: Value) -> Result<()> {
        let r = self
            .send(method, path, Some(&body), None)
            .await?
            .context("missing task")?;
        let uid = r["taskUid"].as_u64().context("missing task UID")?;
        if path == "/swap-indexes" {
            tracing::info!(uid, "index swap task accepted");
        }
        self.wait(uid).await
    }
}
impl SearchIndexes for Meili {
    async fn ready(&self) -> bool {
        self.get("/health").await.is_ok()
    }
    async fn search(&self, index: &str, query: Value) -> Result<Value> {
        self.post(&format!("/indexes/{index}/search"), query).await
    }
    async fn read_counts(&self, index: &str, ids: &[i64]) -> Result<Vec<Value>> {
        let body = json!({"ids":ids, "filter":"deleted = false", "limit":ids.len(), "fields":["id","readCount"]});
        let mut docs = self
            .post(&format!("/indexes/{index}/documents/fetch"), body)
            .await?;
        crate::domain::take_rows(&mut docs, "results")
    }
    async fn update_read_counts(&self, index: &str, updates: Vec<Value>) -> Result<()> {
        self.task(
            Method::PUT,
            &format!("/indexes/{index}/documents"),
            updates.into(),
        )
        .await
    }
    async fn doc(&self, index: &str, id: i64, fields: &[&str]) -> Result<Value> {
        let mut path = format!("/indexes/{index}/documents/{id}");
        if !fields.is_empty() {
            path.push_str("?fields=");
            path.push_str(&fields.join(","));
        }
        Ok(self
            .send(Method::GET, &path, None, Some("document_not_found"))
            .await?
            .unwrap_or(Value::Null))
    }
    async fn swap(&self, stages: &[(String, String)]) -> Result<()> {
        let swaps: Vec<_> = stages
            .iter()
            .map(|(live, stage)| json!({"indexes":[live,stage]}))
            .collect();
        tracing::info!(?stages, "submitting index swap");
        self.task(Method::POST, "/swap-indexes", swaps.into()).await
    }

    async fn recommendation_candidates(&self, index: &str) -> Result<Vec<Value>> {
        let mut rows = Vec::new();
        loop {
            let mut batch = self
                .post(
                    &format!("/indexes/{index}/documents/fetch"),
                    json!({
                        "filter":"deleted = false AND status = 0", "offset":rows.len(), "limit":256,
                        "fields": crate::domain::RECOMMENDATION_FIELDS
                    }),
                )
                .await?;
            let docs = crate::domain::take_rows(&mut batch, "results")?;
            let short_page = docs.len() < 256;
            rows.extend(docs);
            if short_page || batch["total"].as_u64() == Some(rows.len() as u64) {
                return Ok(rows);
            }
        }
    }

    async fn drain(&self, index: &str) -> Result<()> {
        let tasks = self
            .get(&format!(
                "/tasks?indexUids={index}&statuses=enqueued,processing&limit=1"
            ))
            .await?;
        if let Some(t) = tasks["results"]
            .as_array()
            .context("missing tasks")?
            .first()
        {
            self.wait(t["uid"].as_u64().context("invalid task")?)
                .await?;
        }
        Ok(())
    }
    async fn delete_stage(&self, index: &str) -> Result<()> {
        if let Some(task) = self
            .send(
                Method::DELETE,
                &format!("/indexes/{index}"),
                None,
                Some("index_not_found"),
            )
            .await?
        {
            self.wait(
                task["taskUid"]
                    .as_u64()
                    .context("missing deletion task UID")?,
            )
            .await?;
        }
        Ok(())
    }

    async fn delete_history(&self, index: &str, article: i64, generation: i64) -> Result<()> {
        self.task(
            Method::POST,
            &format!("/indexes/{index}/documents/delete"),
            json!({"filter": format!("articleKey = b{article} AND historyKey = g{generation}")}),
        )
        .await
    }
}

#[async_trait::async_trait]
impl IndexWriter for Meili {
    async fn document_count(&self, index: &str) -> Result<u64> {
        self.get(&format!("/indexes/{index}/stats")).await?["numberOfDocuments"]
            .as_u64()
            .context("missing index count")
    }

    async fn write(&self, index: &str, rows: Vec<Value>) -> Result<()> {
        if !rows.is_empty() {
            self.task(
                Method::POST,
                &format!("/indexes/{index}/documents"),
                Value::Array(rows),
            )
            .await?;
        }
        Ok(())
    }
    async fn configure(&self, kind: IndexKind, name: &str, max: usize) -> Result<()> {
        let path = format!("/indexes/{name}");
        if self
            .send(Method::GET, &path, None, Some("index_not_found"))
            .await?
            .is_none()
        {
            self.task(
                Method::POST,
                "/indexes",
                json!({"uid":name,"primaryKey":"id"}),
            )
            .await?;
        }
        let fields = if matches!(kind, IndexKind::Admin) {
            json!([
                "publishedTitle",
                "publishedDescription",
                "publishedContent",
                "draftTitle",
                "draftDescription",
                "draftContent"
            ])
        } else {
            json!(["title", "description", "content"])
        };
        let mut s = json!({
            "searchableAttributes": fields,
            "localizedAttributes": [{"attributePatterns": fields, "locales": ["cmn"]}],
            "pagination": {"maxTotalHits": max}
        });
        let (filters, sort, rank) = match kind {
            IndexKind::Public => (
                json!(["deleted", "status"]),
                json!([]),
                json!([
                    "words",
                    "typo",
                    "proximity",
                    "attribute",
                    "exactness",
                    "readCount:desc",
                    "updated:desc"
                ]),
            ),
            IndexKind::Admin => (
                json!([
                    "deleted",
                    "status",
                    "ownerKey",
                    "createdMillis",
                    "hasDraft",
                    "publishedRevisionId"
                ]),
                json!(["createdMillis", "id"]),
                json!([
                    "sort",
                    "words",
                    "typo",
                    "proximity",
                    "attribute",
                    "exactness"
                ]),
            ),
            IndexKind::Revision => (
                json!(["articleKey", "historyKey"]),
                json!(["versionNo"]),
                json!([
                    "sort",
                    "words",
                    "typo",
                    "proximity",
                    "attribute",
                    "exactness"
                ]),
            ),
        };
        s["filterableAttributes"] = filters;
        s["sortableAttributes"] = sort;
        s["rankingRules"] = rank;
        self.task(Method::PATCH, &format!("{path}/settings"), s)
            .await
    }
}
