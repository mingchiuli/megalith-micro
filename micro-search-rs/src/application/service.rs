use super::{
    contract::ReadCount,
    ports::{SearchIndexes, SearchQueues, SearchState},
    rebuild::{Conflict, SnapshotRebuild, SnapshotSource},
};
use crate::{
    config::Settings,
    domain::{self, AdminChange, AdminUpdate, BlogOperation, IndexKind, PublicChange, number},
};
use anyhow::{Context, Result, ensure};
use serde_json::{Value, json};
use std::{collections::BTreeMap, sync::Arc};

#[derive(Clone)]
pub(crate) struct Search<I, S, Q> {
    pub cfg: Arc<Settings>,
    pub engine: I,
    pub store: S,
    pub source: Arc<dyn SnapshotSource>,
    pub broker: Q,
    pub warm_feed: tokio::sync::mpsc::Sender<(uuid::Uuid, uuid::Uuid)>,
}
impl<I: SearchIndexes, S: SearchState, Q: SearchQueues> Search<I, S, Q> {
    pub async fn ready(&self) -> bool {
        self.store.ready().await && self.broker.ready().await && self.engine.ready().await
    }

    pub fn task_lock(&self, task: &str) -> String {
        format!("megalith:{}:task:{task}", self.cfg.environment)
    }
    pub fn public_lock(&self) -> String {
        format!(
            "megalith:search:{}:snapshot",
            self.cfg.index_uid(IndexKind::Public)
        )
    }
    // Called under public_lock. Failed mutations leave no epoch. Drain pending tasks
    // before exposing a new generation to readers on any replica.
    pub(super) async fn public_epoch(&self, index: &str) -> Result<uuid::Uuid> {
        if let Some(epoch) = self.store.public_epoch(index).await? {
            return Ok(epoch);
        }
        self.engine.drain(index).await?;
        self.store.start_public_epoch(index).await
    }

    pub async fn initialize(&self) -> Result<()> {
        self.store
            .locked(self.task_lock("search:index-rebuild"), false, async {
                self.store
                    .locked(
                        self.public_lock(),
                        true,
                        self.store
                            .invalidate_public(self.cfg.index_uid(IndexKind::Public)),
                    )
                    .await?;
                for kind in IndexKind::ALL {
                    self.engine
                        .configure(kind, self.cfg.index_uid(kind), self.cfg.max_hits)
                        .await?;
                }
                Ok(())
            })
            .await
    }
    pub async fn public_event(&self, event: PublicChange) -> Result<()> {
        let blog = &event.blog_snapshot;
        let id = number(blog, "id")?;
        let revision = event.revision;
        let index = self.cfg.index_uid(IndexKind::Public);
        self.store
            .locked(self.public_lock(), true, async {
                self.engine.drain(index).await?;
                let old = self
                    .engine
                    .doc(index, id, &["revision", "readCount"])
                    .await?;
                if old["revision"].as_i64().is_some_and(|v| v >= revision) {
                    return Ok(());
                }
                let doc = match event.operation {
                    BlogOperation::Create | BlogOperation::Update => {
                        let mut doc = domain::public_document(blog, revision)?;
                        if !old.is_null() {
                            doc["readCount"] = old["readCount"]
                                .as_i64()
                                .unwrap_or(0)
                                .max(doc["readCount"].as_i64().unwrap_or(0))
                                .into();
                        }
                        doc
                    }
                    BlogOperation::Remove => domain::public_tombstone(id, revision),
                };
                self.store.invalidate_public(index).await?;
                self.engine.write(index, vec![doc]).await?;
                self.store.start_public_epoch(index).await?;
                Ok(())
            })
            .await
    }
    pub async fn admin_event(&self, event: AdminChange) -> Result<()> {
        let admin = self.cfg.index_uid(IndexKind::Admin);
        let rev = self.cfg.index_uid(IndexKind::Revision);
        let id = number(&event.blog, "id")?;
        self.store
            .locked(format!("megalith:search:{admin}:{id}:lock"), false, async {
                self.engine.drain(admin).await?;
                if event.operation == "DELETE"
                    || event.revision.is_some()
                    || event.published_revision.is_some()
                {
                    self.engine.drain(rev).await?;
                }
                // Draft fields are replaced from the event, not merged from the old document.
                let old = self
                    .engine
                    .doc(
                        admin,
                        id,
                        &[
                            "historyGeneration",
                            "adminRevision",
                            "deleted",
                            "publishedRevisionId",
                            "renderMode",
                            "publishedTitle",
                            "publishedDescription",
                            "publishedContent",
                            "publishedLink",
                        ],
                    )
                    .await?;
                let generation = domain::history_generation(&event.blog)?;
                let update =
                    domain::admin_update(&old, generation, number(&event.blog, "adminRevision")?)?;
                if event.operation == "DELETE" && update != AdminUpdate::MergeVersions {
                    // Even a delayed delete must clean up its own history after recovery.
                    self.engine.delete_history(rev, id, generation).await?;
                }
                if update == AdminUpdate::Ignore {
                    return Ok(());
                }
                if event.operation != "DELETE" {
                    let mut versions = BTreeMap::new();
                    for row in [event.revision.as_ref(), event.published_revision.as_ref()]
                        .into_iter()
                        .flatten()
                    {
                        anyhow::ensure!(
                            number(row, "blogId")? == id,
                            "revision belongs to another article"
                        );
                        let revision_id = number(row, "id")?;
                        let previous = match versions.remove(&revision_id) {
                            Some(doc) => doc,
                            None => {
                                self.engine
                                    .doc(rev, revision_id, &["firstPublishedAt"])
                                    .await?
                            }
                        };
                        versions.insert(
                            revision_id,
                            domain::revision_document(row, generation, &previous)?,
                        );
                    }
                    self.engine
                        .write(rev, versions.into_values().collect())
                        .await?;
                }
                if update == AdminUpdate::MergeVersions {
                    return Ok(());
                }
                let previous = if generation == domain::history_generation(&old)? {
                    &old
                } else {
                    &Value::Null
                };
                self.engine
                    .write(admin, vec![domain::admin_document(&event, previous)?])
                    .await
            })
            .await
    }
    pub async fn update_counts(&self, counts: Vec<ReadCount>) -> Result<()> {
        let mut requested = BTreeMap::<i64, i64>::new();
        for c in counts {
            requested
                .entry(c.blog_id)
                .and_modify(|n| *n = (*n).max(c.read_count))
                .or_insert(c.read_count);
        }
        let index = self.cfg.index_uid(IndexKind::Public);
        self.store
            .locked(self.public_lock(), true, async {
                self.engine.drain(index).await?;
                let ids = requested.keys().copied().collect::<Vec<_>>();
                let docs = self.engine.read_counts(index, &ids).await?;
                let mut updates = Vec::new();
                for row in &docs {
                    let id = number(row, "id")?;
                    let count = *requested.get(&id).context("unexpected document id")?;
                    if count > row["readCount"].as_i64().unwrap_or(0) {
                        updates.push(json!({"id": id, "readCount": count}));
                    }
                }
                if !updates.is_empty() {
                    let previous = self.store.public_epoch(index).await?;
                    self.store.invalidate_public(index).await?;
                    self.engine.update_read_counts(index, updates).await?;
                    let current = self.store.start_public_epoch(index).await?;
                    // Counts never change visibility. Keep the current ranking until its original
                    // expiry, but let admin count lookups use the new epoch immediately.
                    if let Some(previous) = previous {
                        self.store
                            .retain_ranking(
                                &super::feed::cards_key(index, previous),
                                &super::feed::cards_key(index, current),
                            )
                            .await?;
                    }
                }
                Ok(())
            })
            .await
    }
    pub async fn rebuild(&self) -> Result<Value> {
        ensure!(
            self.cfg.maintenance,
            Conflict("search index rebuild requires maintenance mode".into())
        );
        self.store
            .locked(
                self.task_lock("search:index-rebuild"),
                false,
                self.store.locked(
                    self.task_lock("blog:search-read-count-sync"),
                    false,
                    self.rebuild_locked(),
                ),
            )
            .await
    }
    async fn rebuild_locked(&self) -> Result<Value> {
        self.broker.quiescent().await?;
        let rebuild = SnapshotRebuild {
            source: self.source.as_ref(),
            writer: &self.engine,
            batch: self.cfg.batch,
            max_hits: self.cfg.max_hits,
        };
        let before = rebuild.ready_source().await?;
        let mut stages = Vec::new();
        let mut swap_started = false;
        let result = async {
            let live = IndexKind::ALL.map(|kind| self.cfg.index_uid(kind));
            let report = rebuild.prepare_stages(live, &before, &mut stages).await?;
            self.broker.quiescent().await?;
            self.store
                .locked(self.public_lock(), true, async {
                    self.store
                        .invalidate_public(self.cfg.index_uid(IndexKind::Public))
                        .await?;
                    swap_started = true;
                    self.engine.swap(&stages).await
                })
                .await?;
            Ok(json!({"indexes":report}))
        }
        .await;
        if result.is_err() && !swap_started {
            for (_, stage) in &stages {
                if let Err(cleanup) = self.engine.delete_stage(stage).await {
                    tracing::error!(stage, %cleanup, "could not remove staging index");
                }
            }
        }
        result
    }
}
