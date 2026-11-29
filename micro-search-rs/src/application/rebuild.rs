use crate::domain::{self, IndexKind};
use anyhow::{Result, ensure};
pub(crate) use megalith_api::blog::BlogIndexSourceStatus as Status;
use serde_json::{Value, json};
use uuid::Uuid;

#[derive(Debug)]
pub struct Conflict(pub String);
impl std::fmt::Display for Conflict {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}
impl std::error::Error for Conflict {}

#[async_trait::async_trait]
pub(crate) trait SnapshotSource: Send + Sync {
    async fn status(&self) -> Result<Status>;
    async fn page(&self, kind: IndexKind, after: i64, limit: usize) -> Result<Vec<Value>>;
}

#[async_trait::async_trait]
pub(crate) trait IndexWriter: Send + Sync {
    async fn configure(&self, kind: IndexKind, name: &str, max: usize) -> Result<()>;
    async fn write(&self, index: &str, rows: Vec<Value>) -> Result<()>;
    async fn document_count(&self, index: &str) -> Result<u64>;
}

pub(crate) struct SnapshotRebuild<'a> {
    pub source: &'a dyn SnapshotSource,
    pub writer: &'a dyn IndexWriter,
    pub batch: usize,
    pub max_hits: usize,
}

impl SnapshotRebuild<'_> {
    pub async fn ready_source(&self) -> Result<Status> {
        let status = self.source.status().await?;
        ensure!(
            status.ready(),
            Conflict("blog source must be read-only with an empty BLOG outbox".into())
        );
        Ok(status)
    }

    pub async fn prepare_stages(
        &self,
        live_indexes: [&str; 3],
        before: &Status,
        stages: &mut Vec<(String, String)>,
    ) -> Result<Vec<Value>> {
        let mut result = Vec::new();
        for (kind, live) in IndexKind::ALL.into_iter().zip(live_indexes) {
            let stage = format!("{live}-{}", Uuid::new_v4());
            stages.push((live.to_owned(), stage.clone()));
            self.writer.configure(kind, &stage, self.max_hits).await?;
            let mut after = 0;
            let mut copied = 0;
            loop {
                let rows = self.source.page(kind, after, self.batch).await?;
                if rows.is_empty() {
                    break;
                }
                ensure!(
                    rows.len() <= self.batch,
                    Conflict("oversized snapshot batch".into())
                );
                let mut docs = Vec::with_capacity(rows.len());
                for row in rows {
                    let id = domain::source_id(&row, kind)?;
                    ensure!(id > after, Conflict("invalid snapshot order".into()));
                    after = id;
                    docs.push(match kind {
                        IndexKind::Public => {
                            let rev = domain::number(&row, "revision")?;
                            ensure!(rev > 0, Conflict("invalid publication revision".into()));
                            domain::public_document(&row, rev)?
                        }
                        IndexKind::Admin => {
                            domain::admin_document(&serde_json::from_value(row)?, &Value::Null)?
                        }
                        IndexKind::Revision => domain::revision_document(
                            &row,
                            domain::number(&row, "historyGeneration")?,
                            &Value::Null,
                        )?,
                    });
                }
                copied += docs.len() as u64;
                self.writer.write(&stage, docs).await?;
            }
            ensure!(
                self.writer.document_count(&stage).await? == copied
                    && match kind {
                        IndexKind::Public => copied == before.published_total,
                        IndexKind::Admin => copied == before.total,
                        IndexKind::Revision => copied == before.revision_total,
                    },
                Conflict("source and rebuilt index counts do not agree".into())
            );
            result.push(json!({"previousIndex":stage,"index":live,"documents":copied}));
        }
        ensure!(
            *before == self.ready_source().await?,
            Conflict("blog source changed during rebuild".into())
        );
        Ok(result)
    }
}

#[cfg(test)]
mod tests;
