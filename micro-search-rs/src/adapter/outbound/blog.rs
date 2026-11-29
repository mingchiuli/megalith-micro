use crate::{
    application::rebuild::{SnapshotSource, Status},
    domain::IndexKind,
};
use anyhow::Result;
use megalith_api::client::BaseClient;
use serde_json::Value;

pub struct BlogSource(pub BaseClient);

#[async_trait::async_trait]
impl SnapshotSource for BlogSource {
    async fn page(&self, kind: IndexKind, after: i64, limit: usize) -> Result<Vec<Value>> {
        let limit = i64::try_from(limit)?;
        match kind {
            IndexKind::Public => rows(self.0.snapshots(after, limit).await?),
            IndexKind::Admin => rows(self.0.admin_snapshots(after, limit).await?),
            IndexKind::Revision => rows(self.0.revision_snapshots(after, limit).await?),
        }
    }

    async fn status(&self) -> Result<Status> {
        Ok(self.0.index_status().await?)
    }
}

fn rows<T: serde::Serialize>(snapshots: Vec<T>) -> Result<Vec<Value>> {
    snapshots
        .into_iter()
        .map(serde_json::to_value)
        .collect::<Result<_, _>>()
        .map_err(Into::into)
}
