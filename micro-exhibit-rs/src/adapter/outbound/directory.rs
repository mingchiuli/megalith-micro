use crate::application::ports::{BlogReader, PublishedArticle};
use anyhow::{Context, Result};
use cache_rs::{Argument, Cache, Contract};
use megalith_api::{blog::BlogPublicationContentRpcVo, client::BaseClient};
use std::{collections::BTreeSet, sync::Arc, time::Duration};

pub const CONTENT: Contract = Contract::new("blog-published-content", 1, Duration::from_secs(300));

#[derive(Clone)]
pub struct BlogDirectory {
    base: BaseClient,
    cache: Arc<Cache>,
    // A hint locates immutable content; only Base can confirm the current publication.
    revisions: moka::sync::Cache<i64, i64>,
}
impl BlogDirectory {
    pub fn new(base: BaseClient, cache: Arc<Cache>) -> Self {
        Self {
            base,
            cache,
            revisions: moka::sync::Cache::builder()
                .max_capacity(4096)
                .time_to_live(CONTENT.ttl)
                .build(),
        }
    }

    fn args(id: i64, revision: i64) -> [Argument; 2] {
        [Argument::long(id), Argument::long(revision)]
    }

    async fn cached_body(&self, id: i64) -> Result<Option<(i64, BlogPublicationContentRpcVo)>> {
        let Some(revision) = self.revisions.get(&id) else {
            return Ok(None);
        };
        let body = self
            .cache
            .read(CONTENT.descriptor, &Self::args(id, revision), || async {
                Ok(None)
            })
            .await?;
        Ok(body.map(|body| (revision, body)))
    }

    pub async fn evict_content(
        &self,
        id: i64,
        current: Option<i64>,
        previous: Option<i64>,
    ) -> Result<()> {
        self.revisions.invalidate(&id);
        let keys: BTreeSet<_> = [current, previous]
            .into_iter()
            .flatten()
            .map(|r| CONTENT.descriptor.key(&Self::args(id, r)))
            .collect();
        self.cache.evict(keys).await
    }
}

#[async_trait::async_trait]
impl BlogReader for BlogDirectory {
    async fn increment_views(&self, id: i64) -> Result<()> {
        Ok(self.base.increment_views(id).await?)
    }
    async fn find_by_id(&self, id: i64) -> Result<PublishedArticle> {
        let cached = self.cached_body(id).await?;
        let detail = self
            .base
            .detail(id, cached.as_ref().map(|(revision, _)| *revision))
            .await?;
        detail.publication.user_id.context("missing author")?;
        detail
            .publication
            .access_mode
            .context("missing access mode")?;
        let revision = detail.publication.revision_id.context("missing revision")?;
        let content = match detail.body {
            Some(body) => {
                let content = self
                    .cache
                    .read(
                        CONTENT.descriptor,
                        &Self::args(id, revision),
                        || async move { Ok(Some(body)) },
                    )
                    .await?
                    .context("missing publication content")?;
                self.revisions.insert(id, revision);
                content
            }
            None => {
                cached
                    .filter(|(id, _)| *id == revision)
                    .context("unconfirmed publication content")?
                    .1
            }
        };
        Ok(PublishedArticle {
            publication: detail.publication,
            content,
            nickname: detail.nickname,
            avatar: detail.avatar,
        })
    }
}
