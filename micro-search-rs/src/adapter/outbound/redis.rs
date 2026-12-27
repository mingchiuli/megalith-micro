use crate::application::{feed::cards_key, ports::SearchState, search::counts_key};
use anyhow::{Context, Result, ensure};
use redis::{
    AsyncCommands, Script,
    aio::{ConnectionManager, ConnectionManagerConfig},
};
use serde_json::Value;
use std::{future::Future, time::Duration};
use uuid::Uuid;

#[derive(Clone)]
pub struct Store(ConnectionManager);
impl Store {
    fn epoch_key(index: &str) -> String {
        format!("megalith:search:{index}:public-epoch")
    }

    pub async fn connect(url: &str, timeout: Duration) -> Result<Self> {
        let config = ConnectionManagerConfig::new().set_response_timeout(Some(timeout));
        Ok(Self(
            redis::Client::open(url)?
                .get_connection_manager_with_config(config)
                .await?,
        ))
    }
}

impl SearchState for Store {
    async fn ready(&self) -> bool {
        redis::cmd("PING")
            .query_async::<String>(&mut self.0.clone())
            .await
            .is_ok()
    }

    async fn locked<T>(
        &self,
        key: String,
        write_lock: bool,
        work: impl Future<Output = Result<T>>,
    ) -> Result<T> {
        let mut conn = self.0.clone();
        let owner = Uuid::new_v4().to_string();
        let ttl = 30_000;
        let acquire = Script::new(include_str!("redis/scripts/acquire.lua"));
        loop {
            let ok: i32 = acquire
                .key(&key)
                .arg(&owner)
                .arg(ttl)
                .arg(if write_lock { "write" } else { "exclusive" })
                .invoke_async(&mut conn)
                .await?;
            if ok == 1 {
                break;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        tokio::pin!(work);
        let renew = Script::new(include_str!("redis/scripts/renew.lua"));
        let result = loop {
            tokio::select! {
                output = &mut work => break output,
                () = tokio::time::sleep(Duration::from_secs(5)) => {
                    let mut heartbeat = renew.key(&key);
                    heartbeat.arg(&owner).arg(ttl);
                    let renewed = tokio::time::timeout(
                        Duration::from_secs(5), heartbeat.invoke_async::<i32>(&mut conn),
                    ).await??;
                    ensure!(renewed == 1, "Redis lock ownership lost");
                }
            }
        };
        let prefix = if write_lock {
            "redisson_rwlock"
        } else {
            "redisson_lock__channel"
        };
        let channel = format!("{prefix}:{{{key}}}");
        let released: i32 = Script::new(include_str!("redis/scripts/release.lua"))
            .key(key)
            .arg(owner)
            .arg(channel)
            .arg(i32::from(write_lock))
            .invoke_async(&mut conn)
            .await?;
        ensure!(released == 1, "Redis lock expired");
        result
    }

    async fn snapshot_page(
        &self,
        index: &str,
        id: Uuid,
        offset: i32,
        size: usize,
        ttl: Duration,
    ) -> Result<Option<Vec<Value>>> {
        let key = format!("megalith:search:{index}:feed:{id}");
        let (raw,): (Vec<String>,) = redis::pipe()
            .atomic()
            .cmd("LRANGE")
            .arg(&key)
            .arg(offset)
            .arg(offset + size as i32)
            .cmd("PEXPIRE")
            .arg(&key)
            .arg(ttl.as_millis() as u64)
            .ignore()
            .query_async(&mut self.0.clone())
            .await
            .with_context(|| format!("read recommendation page at offset {offset}"))?;
        if raw.is_empty() {
            return Ok(None);
        }
        let rows = raw
            .iter()
            .map(|raw| {
                let mut card: Value = serde_json::from_str(raw)?;
                // Existing v2 cursors may point to lists containing the former full article payload.
                if let Some(fields) = card.as_object_mut() {
                    fields.retain(|key, _| {
                        crate::domain::RECOMMENDATION_FIELDS.contains(&key.as_str())
                    });
                }
                Ok::<_, serde_json::Error>(card)
            })
            .collect::<Result<_, _>>()?;
        Ok(Some(rows))
    }

    async fn ranking(&self, key: &str) -> Result<Option<(Uuid, Option<Duration>)>> {
        let pointer: Option<(String, i64)> = Script::new(include_str!("redis/scripts/ranking.lua"))
            .key(key)
            .key(format!("{key}:next"))
            .invoke_async(&mut self.0.clone())
            .await?;
        let Some((id, millis)) = pointer else {
            return Ok(None);
        };
        Ok(Some((
            id.parse()?,
            u64::try_from(millis).ok().map(Duration::from_millis),
        )))
    }

    async fn publish_counts(
        &self,
        index: &str,
        previous: Option<Uuid>,
        changes: &[(i64, i64)],
        ttl: Duration,
    ) -> Result<()> {
        let current = Uuid::new_v4();
        let script = Script::new(include_str!("redis/scripts/publish_counts.lua"));
        let mut command = script.key(Self::epoch_key(index));
        command.key(counts_key(index, current));
        if let Some(previous) = previous {
            let old = cards_key(index, previous);
            let new = cards_key(index, current);
            command
                .key(counts_key(index, previous))
                .key(&old)
                .key(&new)
                .key(format!("{old}:next"))
                .key(format!("{new}:next"));
        }
        let published: i32 = command
            .arg(current.to_string())
            .arg(ttl.as_millis() as u64)
            .arg(changes)
            .invoke_async(&mut self.0.clone())
            .await?;
        ensure!(published == 1, "public epoch changed during count update");
        Ok(())
    }

    async fn invalidate_public(&self, index: &str) -> Result<()> {
        self.0.clone().del::<_, ()>(Self::epoch_key(index)).await?;
        Ok(())
    }

    async fn public_epoch(&self, index: &str) -> Result<Option<Uuid>> {
        let raw: Option<String> = self.0.clone().get(Self::epoch_key(index)).await?;
        Ok(raw.map(|id| id.parse()).transpose()?)
    }

    async fn start_public_epoch(&self, index: &str) -> Result<Uuid> {
        let id = Uuid::new_v4();
        self.0
            .clone()
            .set::<_, _, ()>(Self::epoch_key(index), id.to_string())
            .await?;
        Ok(id)
    }

    async fn cached_counts(&self, key: &str, ids: &[i64]) -> Result<Vec<Option<i64>>> {
        Ok(redis::cmd("HMGET")
            .arg(key)
            .arg(ids)
            .query_async(&mut self.0.clone())
            .await?)
    }

    async fn cache_counts(&self, key: &str, counts: &[(i64, i64)], ttl: Duration) -> Result<()> {
        if !counts.is_empty() {
            redis::pipe()
                .atomic()
                .cmd("HSET")
                .arg(key)
                .arg(counts)
                .ignore()
                .cmd("PEXPIRE")
                .arg(key)
                .arg(ttl.as_millis() as u64)
                .arg("NX")
                .ignore()
                .query_async::<()>(&mut self.0.clone())
                .await?;
        }
        Ok(())
    }

    async fn save_snapshot(
        &self,
        index: &str,
        generation_key: &str,
        rows: &[Value],
        ttl: Duration,
    ) -> Result<Uuid> {
        let mut conn = self.0.clone();
        let ttl = ttl.as_millis() as u64;
        // The nil UUID caches an empty generation. It never appears in a cursor.
        let id = if rows.is_empty() {
            Uuid::nil()
        } else {
            Uuid::new_v4()
        };
        let list = format!("megalith:search:{index}:feed:{id}");
        if rows.is_empty() {
            conn.pset_ex::<_, _, ()>(generation_key, id.to_string(), ttl)
                .await
                .context("cache empty recommendation generation")?;
            return Ok(id);
        }
        let mut staged = 0;
        for chunk in rows.chunks(128) {
            let values = chunk
                .iter()
                .map(serde_json::to_string)
                .collect::<Result<Vec<_>, _>>()?;
            // EVAL avoids resending an entire chunk after a cold EVALSHA miss.
            let length: usize = redis::cmd("EVAL")
                .arg(include_str!("redis/scripts/append_snapshot.lua"))
                .arg(2)
                .arg(&list)
                .arg(generation_key)
                .arg(staged)
                .arg(rows.len())
                .arg(ttl)
                .arg(id.to_string())
                .arg(values)
                .query_async(&mut conn)
                .await
                .with_context(|| format!("stage recommendation snapshot at offset {staged}"))?;
            staged += chunk.len();
            ensure!(
                length == staged,
                "recommendation list expired during staging"
            );
        }
        Ok(id)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[tokio::test]
    #[ignore = "requires an isolated Redis"]
    async fn recommendation_snapshot_spans_multiple_batches() -> Result<()> {
        let port = std::env::var("SEARCH_TEST_REDIS_PORT").unwrap_or_else(|_| "6379".into());
        let store = Store::connect(
            &format!("redis://127.0.0.1:{port}/"),
            crate::config::Settings::load()?.redis_timeout,
        )
        .await?;
        let index = Uuid::new_v4().to_string();
        let key = format!("megalith:search:{index}:cards:test");
        let ttl = Duration::from_secs(60);
        let rows: Vec<_> = (0..202)
            .map(|id| json!({"id":id,"title":"x".repeat(256)}))
            .collect();
        let id = store.save_snapshot(&index, &key, &rows, ttl).await?;
        assert_eq!(store.ranking(&key).await?.map(|(id, _)| id), Some(id));
        let page = store.snapshot_page(&index, id, 125, 5, ttl).await?.unwrap();
        assert_eq!(page, rows[125..131]);
        let last = store.snapshot_page(&index, id, 200, 5, ttl).await?.unwrap();
        assert_eq!(last, rows[200..]);
        assert!(store.save_snapshot(&index, &key, &[], ttl).await?.is_nil());
        assert_eq!(
            store.ranking(&key).await?.map(|(id, _)| id),
            Some(Uuid::nil())
        );
        Ok(())
    }
}
