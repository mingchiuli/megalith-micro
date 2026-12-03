use anyhow::{Context, Result, ensure};
use megalith_api::blog::BlogSnapshot;
use redis::aio::ConnectionManager;
use serde::Deserialize;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Change {
    pub blog_snapshot: BlogSnapshot,
    pub operation: i32,
    pub revision: i64,
    pub previous_published_revision_id: Option<i64>,
}

#[derive(Clone)]
pub struct StateStore {
    pub redis: ConnectionManager,
}

impl StateStore {
    pub async fn apply(&self, change: &Change) -> Result<()> {
        let id = change.blog_snapshot.id.context("missing blog id")?;
        ensure!(
            id > 0 && change.revision >= 0 && (1..=3).contains(&change.operation),
            "invalid blog change"
        );
        redis::cmd("EVAL")
            .arg(include_str!("../../../script/event.lua"))
            .arg(2)
            .arg(format!("blog:event-revision:{id}"))
            .arg(format!("read_token:{id}"))
            .arg(change.revision)
            .arg(change.operation)
            .arg(change.blog_snapshot.status.unwrap_or(-1))
            .query_async::<()>(&mut self.redis.clone())
            .await?;
        Ok(())
    }
}

#[async_trait::async_trait]
impl crate::application::ports::ExhibitMetrics for StateStore {
    async fn consume_read_token(&self, id: i64, token: &str) -> Result<bool> {
        Ok(redis::cmd("EVAL")
            .arg(include_str!("../../../script/compare-delete.lua"))
            .arg(1)
            .arg(format!("read_token:{id}"))
            .arg(token)
            .query_async(&mut self.redis.clone())
            .await?)
    }

    async fn visits(&self) -> Result<[i64; 4]> {
        Ok(megalith_service_runtime::visits::counts(&mut self.redis.clone()).await?)
    }
}
