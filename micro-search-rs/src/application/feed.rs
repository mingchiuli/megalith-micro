use super::contract::RecommendationFeed;
use super::{
    Search,
    ports::{SearchIndexes, SearchQueues, SearchState},
};
use crate::domain;
use crate::domain::IndexKind;
use anyhow::{Context, Result, bail};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use jiff::Timestamp;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::time::Duration;
use tokio::sync::{mpsc, oneshot};
use uuid::Uuid;

#[derive(Serialize, Deserialize)]
pub struct Cursor {
    version: u8,
    snapshot: Uuid,
    offset: i32,
}
pub fn decode(value: &str) -> Result<Option<Cursor>> {
    if value.len() > 4096 {
        bail!("invalid recommendation cursor");
    }
    let raw = URL_SAFE_NO_PAD.decode(value)?;
    let node: Value = serde_json::from_slice(&raw)?;
    if node["version"] == 1 && node["pitId"].as_str().is_some_and(|v| !v.trim().is_empty()) {
        return Ok(None);
    }
    let c: Cursor = serde_json::from_value(node)?;
    if c.version != 2 || !(1..i32::MAX - 1000).contains(&c.offset) {
        bail!("invalid recommendation cursor");
    }
    Ok(Some(c))
}
fn page(
    mut rows: Vec<Value>,
    size: usize,
    snapshot: Uuid,
    offset: i32,
    restart: bool,
) -> Result<RecommendationFeed> {
    let has_more = rows.len() > size;
    rows.truncate(size);
    let next_cursor = if has_more {
        let cursor = Cursor {
            version: 2,
            snapshot,
            offset: offset.checked_add(size as i32).context("cursor overflow")?,
        };
        Some(URL_SAFE_NO_PAD.encode(serde_json::to_vec(&cursor)?))
    } else {
        None
    };
    Ok(RecommendationFeed {
        content: rows,
        next_cursor,
        has_more,
        restart,
    })
}
pub(super) fn cards_key(index: &str, epoch: Uuid) -> String {
    format!("megalith:search:{index}:cards:{epoch}")
}

impl<I: SearchIndexes, S: SearchState, Q: SearchQueues> Search<I, S, Q> {
    async fn cached_first_page(
        &self,
        index: &str,
        epoch: Uuid,
        size: usize,
        restart: bool,
    ) -> Result<Option<RecommendationFeed>> {
        let Some((id, remaining)) = self.store.ranking(&cards_key(index, epoch)).await? else {
            return Ok(None);
        };
        if id.is_nil() {
            return Ok(Some(page(Vec::new(), size, id, 0, restart)?));
        }
        if remaining.is_some_and(|ttl| ttl <= self.cfg.snapshot_ttl / 8) {
            // A near-expiry hit is the only trigger. No idle polling or per-request tasks.
            let _ = self.warm_feed.try_send((epoch, id));
        }
        self.store
            .snapshot_page(index, id, 0, size, self.cfg.snapshot_ttl)
            .await?
            .map(|rows| page(rows, size, id, 0, restart))
            .transpose()
    }

    async fn ranked_cards(&self, index: &str) -> Result<Vec<Value>> {
        let rows = self.engine.recommendation_candidates(index).await?;
        tokio::task::spawn_blocking(move || {
            domain::rank_recommendations(rows, Timestamp::now().as_millisecond())
        })
        .await?
    }

    async fn warm_ranking(&self, epoch: Uuid, snapshot: Uuid) -> Result<()> {
        let index = self.cfg.index_uid(IndexKind::Public);
        let key = cards_key(index, epoch);
        // Serialize speculative builds across replicas without delaying publication or removal.
        self.store.locked(format!("{key}:warm"), false, async {
            if self.store.public_epoch(index).await? != Some(epoch)
                || !matches!(self.store.ranking(&key).await?, Some((id, Some(_))) if id == snapshot) {
                return Ok(());
            }
            let rows = tokio::time::timeout(Duration::from_secs(30), self.ranked_cards(index)).await??;
            self.store.locked(self.public_lock(), true, async {
                // Never resurrect data from an epoch retired during the remote scan.
                if self.store.public_epoch(index).await? == Some(epoch) {
                    let target = match self.store.ranking(&key).await? {
                        Some((id, Some(_))) if id == snapshot => format!("{key}:next"),
                        None => key,
                        _ => return Ok(()),
                    };
                    self.store.save_snapshot(index, &target, &rows, self.cfg.snapshot_ttl).await?;
                }
                Ok(())
            }).await
        }).await
    }

    pub async fn warm_feeds(
        &self,
        mut hints: mpsc::Receiver<(Uuid, Uuid)>,
        mut stop: oneshot::Receiver<()>,
    ) {
        if self.cfg.maintenance {
            return;
        }
        loop {
            tokio::select! {
                biased;
                _ = &mut stop => return,
                Some((epoch, snapshot)) = hints.recv() => {
                    if let Err(error) = self.warm_ranking(epoch, snapshot).await {
                        tracing::warn!(%error, "recommendation refresh failed; keeping original expiry");
                        tokio::select! {
                            _ = &mut stop => return,
                            _ = tokio::time::sleep(Duration::from_secs(2)) => {}
                        }
                    }
                }
            }
        }
    }

    pub async fn feed(
        &self,
        cursor: Option<Cursor>,
        size: usize,
        restart: bool,
    ) -> Result<RecommendationFeed> {
        let index = self.cfg.index_uid(IndexKind::Public);
        let epoch = self.store.public_epoch(index).await?;
        // A cursor is not permission to read a list retired by a visibility change.
        if let (Some(c), Some(epoch)) = (cursor, epoch)
            && self
                .store
                .ranking(&cards_key(index, epoch))
                .await?
                .is_some_and(|(id, _)| id == c.snapshot)
            && let Some(rows) = self
                .store
                .snapshot_page(index, c.snapshot, c.offset, size, self.cfg.snapshot_ttl)
                .await?
        {
            return page(rows, size, c.snapshot, c.offset, false);
        }
        if let Some(epoch) = epoch
            && let Some(reply) = self.cached_first_page(index, epoch, size, restart).await?
        {
            return Ok(reply);
        }
        self.store
            .locked(self.public_lock(), true, async {
                let epoch = self.public_epoch(index).await?;
                let key = cards_key(index, epoch);
                if let Some(reply) = self.cached_first_page(index, epoch, size, restart).await? {
                    return Ok(reply);
                }
                let rows = self.ranked_cards(index).await?;
                let id = self
                    .store
                    .save_snapshot(index, &key, &rows, self.cfg.snapshot_ttl)
                    .await?;
                page(rows, size, id, 0, restart)
            })
            .await
    }
}
