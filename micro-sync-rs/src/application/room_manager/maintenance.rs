use super::{RoomManager, STORE_RETRY_DELAY};
use crate::application::port::{CollaborationStore, CompactionTaskReader};
use std::{sync::Arc, time::Duration};
use tokio::time::{MissedTickBehavior, interval, sleep};

const HEALTH_INTERVAL: Duration = Duration::from_secs(2);
const EXPIRED_CONNECTION_BATCH_SIZE: usize = 500;

impl<S: CollaborationStore> RoomManager<S> {
    pub(super) async fn health_loop(self: Arc<Self>) {
        let mut timer = interval(HEALTH_INTERVAL);
        timer.set_missed_tick_behavior(MissedTickBehavior::Skip);
        loop {
            timer.tick().await;
            if let Err(error) = self.store.ping().await {
                tracing::warn!(%error, "collaboration store health check failed");
            }
        }
    }

    pub(super) async fn expired_connection_loop(self: Arc<Self>) {
        let mut timer = interval(self.lease_heartbeat().max(Duration::from_secs(1)));
        timer.set_missed_tick_behavior(MissedTickBehavior::Skip);
        loop {
            timer.tick().await;
            let expired = match self
                .store
                .expired_connections(EXPIRED_CONNECTION_BATCH_SIZE)
                .await
            {
                Ok(expired) => expired,
                Err(error) => {
                    tracing::warn!(%error, "failed to query expired collaboration connections");
                    continue;
                }
            };
            for (connection_id, room_id) in expired {
                if let Err(error) = self.store.disconnect(&room_id, &connection_id, true).await {
                    tracing::warn!(%error, %room_id, %connection_id, "failed to expire collaboration connection");
                }
            }
        }
    }

    pub(super) async fn worker_loop(self: Arc<Self>, consumer: String) {
        let period = self.options.worker_task_timeout.max(Duration::from_secs(2)) / 2;
        let mut claims = interval(period);
        claims.set_missed_tick_behavior(MissedTickBehavior::Skip);
        loop {
            if let Err(error) = self.process_tasks(&consumer, &mut claims).await {
                tracing::warn!(%error, %consumer, "reconnecting collaboration compaction worker");
                sleep(STORE_RETRY_DELAY).await;
            }
        }
    }

    async fn process_tasks(
        &self,
        consumer: &str,
        claims: &mut tokio::time::Interval,
    ) -> crate::application::error::StoreResult<()> {
        let mut reader = self.store.task_reader().await?;
        loop {
            let tasks = tokio::select! {
                _ = claims.tick() => self.store.claim_tasks(consumer, 1).await?,
                tasks = reader.read(consumer, 1) => tasks?,
            };
            for task in tasks {
                sleep(self.options.worker_task_debounce).await;
                // Failed or interrupted tasks must remain pending for another claim.
                if let Err(error) = self.store.compact_room(&task.room_id).await {
                    tracing::error!(%error, room_id = %task.room_id, task_id = %task.id, "room compaction failed");
                    continue;
                }
                if let Err(error) = self.store.acknowledge_task(&task.id).await {
                    tracing::warn!(%error, task_id = %task.id, "failed to acknowledge compaction task");
                }
            }
        }
    }
}
