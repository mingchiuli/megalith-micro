use crate::{application::rebuild::Status, domain::IndexKind};
use anyhow::Result;
use megalith_api::client::BaseClient;
use serde_json::Value;

#[derive(Clone)]
pub struct BlogSource(pub BaseClient);

impl BlogSource {
    pub async fn page(&self, kind: IndexKind, after: i64, limit: usize) -> Result<Value> {
        let limit = i64::try_from(limit)?;
        Ok(match kind {
            IndexKind::Public => serde_json::to_value(self.0.snapshots(after, limit).await?)?,
            IndexKind::Admin => serde_json::to_value(self.0.admin_snapshots(after, limit).await?)?,
            IndexKind::Revision => {
                serde_json::to_value(self.0.revision_snapshots(after, limit).await?)?
            }
        })
    }

    pub async fn status(&self) -> Result<Status> {
        Ok(self.0.index_status().await?)
    }
}
