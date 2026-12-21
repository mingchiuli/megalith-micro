use super::contract::{AdminQuery, RevisionQuery, SearchPage};
use super::{
    Search,
    ports::{SearchIndexes, SearchQueues, SearchState},
};
use crate::domain::IndexKind;
use crate::domain::{self, HIGHLIGHT};
use anyhow::{Context, Result};
use serde_json::{Value, json};
use std::collections::HashMap;

impl<I: SearchIndexes, S: SearchState, Q: SearchQueues> Search<I, S, Q> {
    async fn query(&self, kind: IndexKind, query: Value) -> Result<(Vec<Value>, u64)> {
        let result = self.engine.search(self.cfg.index_uid(kind), query).await?;
        Ok((
            domain::rows(&result["hits"])?.to_vec(),
            result["totalHits"].as_u64().context("missing totalHits")?,
        ))
    }
    pub async fn public_search(&self, page: u32, keywords: String, all: bool) -> Result<Value> {
        let size = self.cfg.page_size;
        let fields = ["title", "description", "content"];
        let q = json!({
            "q": keywords, "page": page, "hitsPerPage": size,
            "filter": "deleted = false AND status = 0",
            "attributesToRetrieve": domain::PUBLIC_HIT_FIELDS,
            "attributesToCrop": if all { &["content"][..] } else { &fields[..] },
            "cropLength": if all { 50 } else { 12 },
            "attributesToHighlight": fields, "highlightPreTag": HIGHLIGHT,
            "highlightPostTag": "</b>", "showRankingScore": true
        });
        let (hits, total) = self.query(IndexKind::Public, q).await?;
        let pages = total.div_ceil(size as u64);
        let content = hits.iter().map(domain::hit).collect::<Result<Vec<_>>>()?;
        Ok(json!({
            "content": content,
            "totalElements": total, "pageNumber": page, "pageSize": size,
            "first": page == 1, "last": page as u64 >= pages,
            "empty": total == 0, "totalPages": pages
        }))
    }
    pub async fn admin_search(&self, q: AdminQuery) -> Result<SearchPage> {
        let draft = q.draft_only == Some(true) || q.status == Some(3);
        let mut filters = vec!["deleted = false".into()];
        filters.push(
            if draft {
                "hasDraft = true"
            } else {
                "publishedRevisionId IS NOT NULL AND publishedRevisionId EXISTS"
            }
            .into(),
        );
        if !draft && let Some(status) = q.status {
            filters.push(format!("status = {status}"));
        }
        if !q.all_data {
            filters.push(format!("ownerKey = u{}", q.user_id));
        }
        if let Some(date) = q.create_start {
            filters.push(format!("createdMillis >= {}", domain::millis(&date)?));
        }
        if let Some(date) = q.create_end {
            filters.push(format!("createdMillis <= {}", domain::millis(&date)?));
        }
        let fields = if draft {
            ["draftTitle", "draftDescription", "draftContent"]
        } else {
            ["publishedTitle", "publishedDescription", "publishedContent"]
        };
        let mut params = json!({
            "q": q.keywords.unwrap_or_default(), "page": q.page, "hitsPerPage": q.page_size,
            "filter": filters, "attributesToSearchOn": fields, "sort": ["createdMillis:desc", "id:asc"]
        });
        params["attributesToRetrieve"] = if q.ids_only {
            json!(["id"])
        } else {
            let prefix = if draft { "draft" } else { "published" };
            json!([
                "id",
                "userId",
                "publishedRevisionId",
                "publicationRevision",
                "adminRevision",
                "readCount",
                "created",
                "status",
                "accessMode",
                "renderMode",
                "hasDraft",
                "draftNewer",
                "draftRevision",
                "basePublishedRevisionId",
                "draftUpdatedAt",
                "publishedAt",
                fields[0],
                fields[1],
                if q.compact {
                    format!("{prefix}Preview")
                } else {
                    fields[2].to_owned()
                },
                format!("{prefix}Link")
            ])
        };
        let (hits, total) = self.query(IndexKind::Admin, params).await?;
        if q.ids_only {
            return Ok(SearchPage {
                total,
                current_page: q.page,
                size: q.page_size,
                content: hits,
            });
        }
        let mut content = hits
            .iter()
            .map(|doc| domain::admin_read(doc, draft, q.compact))
            .collect::<Vec<_>>();
        // Visit synchronization updates the public index, not the admin content snapshot.
        let ids: Vec<_> = content
            .iter()
            .filter(|doc| !doc["publishedRevisionId"].is_null())
            .filter_map(|doc| doc["id"].as_i64())
            .collect();
        if !ids.is_empty() {
            let counts = match self.page_counts(&ids).await {
                Ok(counts) => counts,
                Err(error) => {
                    tracing::warn!(%error, "public read counts unavailable; using database fallback");
                    HashMap::new()
                }
            };
            for doc in &mut content {
                if !doc["publishedRevisionId"].is_null() {
                    doc["readCount"] = json!(doc["id"].as_i64().and_then(|id| counts.get(&id)));
                }
            }
        }
        Ok(SearchPage {
            total,
            current_page: q.page,
            size: q.page_size,
            content,
        })
    }
    async fn page_counts(&self, ids: &[i64]) -> Result<HashMap<i64, i64>> {
        let index = self.cfg.index_uid(IndexKind::Public);
        self.store
            .locked(self.public_lock(), true, async {
                let key = format!(
                    "megalith:search:{index}:counts:{}",
                    self.public_epoch(index).await?
                );
                let values = self.store.cached_counts(&key, ids).await?;
                let mut counts = HashMap::new();
                let mut missing = Vec::new();
                for (&id, value) in ids.iter().zip(values) {
                    if let Some(value) = value {
                        counts.insert(id, value);
                    } else {
                        missing.push(id);
                    }
                }
                if !missing.is_empty() {
                    let fresh: Vec<_> = self
                        .engine
                        .read_counts(index, &missing)
                        .await?
                        .iter()
                        .filter_map(|row| Some((row["id"].as_i64()?, row["readCount"].as_i64()?)))
                        .collect();
                    self.store
                        .cache_counts(&key, &fresh, self.cfg.snapshot_ttl)
                        .await?;
                    counts.extend(fresh);
                }
                Ok(counts)
            })
            .await
    }

    pub async fn revisions(&self, q: RevisionQuery) -> Result<SearchPage> {
        let (owner, published, generation) = match (q.owner_id, q.history_generation) {
            (Some(owner), Some(generation)) if owner > 0 && generation >= 0 => {
                (Some(owner), q.published_revision_id, generation)
            }
            (None, None) => {
                // Rolling upgrades: older Base instances do not send the live projection.
                let article = self
                    .engine
                    .doc(
                        self.cfg.index_uid(IndexKind::Admin),
                        q.blog_id,
                        &[
                            "publishedRevisionId",
                            "historyGeneration",
                            "deleted",
                            "userId",
                        ],
                    )
                    .await?;
                let owner = if article["deleted"] == true {
                    None
                } else {
                    article["userId"].as_i64()
                };
                (
                    owner,
                    article["publishedRevisionId"].as_i64(),
                    domain::history_generation(&article)?,
                )
            }
            _ => anyhow::bail!("invalid revision scope"),
        };
        if owner.is_none() || (q.all_data != Some(true) && owner != Some(q.user_id)) {
            return Ok(SearchPage {
                total: 0,
                current_page: q.page,
                size: q.page_size,
                content: Vec::new(),
            });
        }
        let filters = [
            format!("articleKey = b{}", q.blog_id),
            format!("historyKey = g{generation}"),
        ];
        let params = json!({
            "q": q.keywords.unwrap_or_default(), "page": q.page, "hitsPerPage": q.page_size,
            "filter": filters, "sort": ["versionNo:desc"],
            "attributesToRetrieve": ["id","blogId","versionNo","origin","baseRevisionId","title",
                "firstPublishedAt","createdBy","createdAt"]
        });
        let (hits, total) = self.query(IndexKind::Revision, params).await?;
        let content = hits
            .iter()
            .map(|h| domain::revision_read(h, published))
            .collect::<Result<Vec<_>>>()?;
        Ok(SearchPage {
            total,
            current_page: q.page,
            size: q.page_size,
            content,
        })
    }
}
