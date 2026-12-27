use super::rebuild::IndexWriter;
use anyhow::Result;
use serde_json::Value;
use std::{future::Future, time::Duration};
use uuid::Uuid;

pub(crate) trait SearchIndexes: IndexWriter {
    async fn ready(&self) -> bool;
    async fn search(&self, index: &str, query: Value) -> Result<Value>;
    async fn doc(&self, index: &str, id: i64, fields: &[&str]) -> Result<Value>;
    async fn read_counts(&self, index: &str, ids: &[i64]) -> Result<Vec<Value>>;
    async fn update_read_counts(&self, index: &str, updates: Vec<Value>) -> Result<()>;
    async fn recommendation_candidates(&self, index: &str) -> Result<Vec<Value>>;
    async fn drain(&self, index: &str) -> Result<()>;
    async fn delete_history(&self, index: &str, id: i64, generation: i64) -> Result<()>;
    async fn swap(&self, stages: &[(String, String)]) -> Result<()>;
    async fn delete_stage(&self, index: &str) -> Result<()>;
}

pub(crate) trait SearchState: Send + Sync {
    async fn ready(&self) -> bool;
    async fn locked<T>(
        &self,
        key: String,
        write_lock: bool,
        work: impl Future<Output = Result<T>>,
    ) -> Result<T>;
    async fn snapshot_page(
        &self,
        index: &str,
        id: Uuid,
        offset: i32,
        size: usize,
        ttl: Duration,
    ) -> Result<Option<Vec<Value>>>;
    // Current ranking and remaining lifetime, or no lifetime if the next list is staged.
    async fn ranking(&self, key: &str) -> Result<Option<(Uuid, Option<Duration>)>>;
    async fn publish_counts(
        &self,
        index: &str,
        previous: Option<Uuid>,
        changes: &[(i64, i64)],
        ttl: Duration,
    ) -> Result<()>;
    async fn invalidate_public(&self, index: &str) -> Result<()>;
    async fn public_epoch(&self, index: &str) -> Result<Option<Uuid>>;
    async fn start_public_epoch(&self, index: &str) -> Result<Uuid>;
    async fn cached_counts(&self, key: &str, ids: &[i64]) -> Result<Vec<Option<i64>>>;
    async fn cache_counts(&self, key: &str, counts: &[(i64, i64)], ttl: Duration) -> Result<()>;
    async fn save_snapshot(
        &self,
        index: &str,
        generation_key: &str,
        rows: &[Value],
        ttl: Duration,
    ) -> Result<Uuid>;
}

pub(crate) trait SearchQueues: Send + Sync {
    async fn ready(&self) -> bool;
    async fn quiescent(&self) -> Result<()>;
}
