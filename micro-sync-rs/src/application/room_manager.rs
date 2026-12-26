use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use bytes::Bytes;
use tokio::sync::{Mutex, Notify, RwLock, broadcast};
use tokio::task::JoinSet;

use crate::application::error::StoreResult;
use crate::application::port::{CollaborationStore, RoomEventReader, RoomEventStore};
use crate::domain::model::{EventCursor, EventKind, RoomCursor, RoomState};
use crate::domain::protocol::{AwarenessClient, encode_awareness, encode_document_update};

const STORE_RETRY_DELAY: Duration = Duration::from_secs(1);
mod maintenance;

#[derive(Clone, Debug)]
pub(crate) enum RelayMessage {
    Event(Arc<RelayEvent>),
    StoreUnavailable,
}

#[derive(Debug)]
pub(crate) struct RelayEvent {
    pub(crate) id: EventCursor,
    pub(crate) origin: String,
    pub(crate) frame: Bytes,
}

impl RelayEvent {
    pub(crate) fn should_forward_to(
        &self,
        connection_id: &str,
        initial_highwater: &EventCursor,
    ) -> bool {
        self.origin != connection_id && self.id.is_after(initial_highwater)
    }
}

struct RelayRoom {
    room_id: Arc<str>,
    sender: broadcast::Sender<RelayMessage>,
    cursor: Mutex<EventCursor>,
}

pub(crate) struct RoomSubscription {
    room: Arc<RelayRoom>,
    pub(crate) receiver: broadcast::Receiver<RelayMessage>,
}

impl RelayRoom {
    fn subscribe(self: &Arc<Self>) -> RoomSubscription {
        RoomSubscription {
            receiver: self.sender.subscribe(),
            room: Arc::clone(self),
        }
    }
}

impl RoomSubscription {
    pub(crate) fn shared_room_id(&self) -> Arc<str> {
        Arc::clone(&self.room.room_id)
    }
}

#[derive(Clone, Debug)]
pub(crate) struct RoomManagerOptions {
    pub(crate) connection_buffer: usize,
    pub(crate) initial_sync_timeout: Duration,
    pub(crate) lease_heartbeat: Duration,
    pub(crate) worker_task_debounce: Duration,
    pub(crate) worker_task_timeout: Duration,
    pub(crate) worker_concurrency: usize,
}

pub(crate) struct RoomManager<S> {
    store: Arc<S>,
    options: RoomManagerOptions,
    rooms: RwLock<HashMap<Arc<str>, Arc<RelayRoom>>>,
    wake_relay: Notify,
    node_id: String,
    next_connection_id: AtomicU64,
}

impl<S> RoomManager<S>
where
    S: CollaborationStore,
{
    pub(crate) fn new(store: S, options: RoomManagerOptions) -> Arc<Self> {
        Arc::new(Self {
            store: Arc::new(store),
            options,
            rooms: RwLock::new(HashMap::new()),
            wake_relay: Notify::new(),
            node_id: format!("{}-{}", std::process::id(), now_nanos()),
            next_connection_id: AtomicU64::new(1),
        })
    }

    pub(crate) fn start(self: &Arc<Self>) -> JoinSet<()> {
        let mut tasks = JoinSet::new();
        tasks.spawn(self.clone().relay_loop());
        tasks.spawn(self.clone().health_loop());
        tasks.spawn(self.clone().expired_connection_loop());
        for index in 0..self.options.worker_concurrency.max(1) {
            tasks.spawn(
                self.clone()
                    .worker_loop(format!("{}-{index}", self.node_id)),
            );
        }
        tasks
    }

    pub(crate) fn next_connection_id(&self) -> String {
        format!(
            "{}-{}",
            self.node_id,
            self.next_connection_id.fetch_add(1, Ordering::Relaxed)
        )
    }

    pub(crate) fn initial_sync_timeout(&self) -> Duration {
        self.options.initial_sync_timeout
    }

    pub(crate) fn lease_heartbeat(&self) -> Duration {
        self.options.lease_heartbeat
    }

    pub(crate) async fn join(&self, room_id: Arc<str>) -> StoreResult<RoomSubscription> {
        if let Some(room) = self.rooms.read().await.get(&room_id) {
            return Ok(room.subscribe());
        }

        // No store I/O under the room lock. Another join may win while we load the cursor.
        let cursor = self.store.latest_event_id(&room_id).await?;
        let mut rooms = self.rooms.write().await;
        let room = rooms.entry(room_id).or_insert_with_key(|id| {
            self.wake_relay.notify_one();
            Arc::new(RelayRoom {
                room_id: Arc::clone(id),
                sender: broadcast::Sender::new(self.options.connection_buffer.max(1)),
                cursor: Mutex::new(cursor),
            })
        });
        Ok(room.subscribe())
    }

    pub(crate) async fn leave(&self, subscription: RoomSubscription) {
        let RoomSubscription { room, receiver } = subscription;
        drop(receiver);
        let mut rooms = self.rooms.write().await;
        if room.sender.receiver_count() == 0
            && rooms
                .get(&room.room_id)
                .is_some_and(|current| Arc::ptr_eq(current, &room))
        {
            rooms.remove(&room.room_id);
        }
    }

    pub(crate) fn is_ready(&self) -> bool {
        self.store.is_ready()
    }

    pub(crate) async fn register_connection(
        &self,
        room_id: &str,
        connection_id: &str,
    ) -> StoreResult<()> {
        self.store.register_connection(room_id, connection_id).await
    }

    pub(crate) async fn room_initialized(&self, room_id: &str) -> StoreResult<bool> {
        self.store.room_initialized(room_id).await
    }

    pub(crate) async fn initialize_room(&self, room_id: &str, content: &str) -> StoreResult<()> {
        let update = crate::domain::protocol::initial_document(content);
        self.store.initialize_room(room_id, &update).await
    }

    pub(crate) async fn load_room(&self, room_id: &str) -> StoreResult<RoomState> {
        self.store.load_room(room_id).await
    }

    pub(crate) async fn append_document_update(
        &self,
        room_id: &str,
        connection_id: &str,
        update: &[u8],
    ) -> StoreResult<()> {
        self.store
            .append_event(room_id, EventKind::Document, connection_id, update)
            .await
    }

    pub(crate) async fn update_awareness(
        &self,
        room_id: &str,
        connection_id: &str,
        client: &AwarenessClient,
    ) -> StoreResult<bool> {
        self.store
            .update_awareness(room_id, connection_id, client)
            .await
    }

    pub(crate) async fn read_awareness(&self, room_id: &str) -> StoreResult<Vec<Bytes>> {
        self.store.read_awareness(room_id).await
    }

    pub(crate) async fn refresh_connection(
        &self,
        room_id: &str,
        connection_id: &str,
    ) -> StoreResult<()> {
        self.store.refresh_connection(room_id, connection_id).await
    }

    pub(crate) async fn disconnect(&self, room_id: &str, connection_id: &str) -> StoreResult<()> {
        self.store.disconnect(room_id, connection_id, false).await
    }

    async fn relay_loop(self: Arc<Self>) {
        let mut reader = self.connect_event_reader().await;
        loop {
            let rooms: Vec<_> = self.rooms.read().await.values().cloned().collect();
            if rooms.is_empty() {
                self.wake_relay.notified().await;
                continue;
            }
            let mut query = Vec::with_capacity(rooms.len());
            for room in &rooms {
                query.push(RoomCursor {
                    room_id: Arc::clone(&room.room_id),
                    cursor: room.cursor.lock().await.clone(),
                });
            }

            match reader.read(&query).await {
                Ok(events_by_room) => {
                    for (room_index, events) in events_by_room {
                        let Some(room) = rooms.get(room_index) else {
                            continue;
                        };
                        for event in events {
                            let frame = match event.kind {
                                EventKind::Document => encode_document_update(&event.payload),
                                EventKind::Awareness => encode_awareness(&event.payload),
                            };
                            let relay_event = Arc::new(RelayEvent {
                                id: event.id,
                                origin: event.origin,
                                frame,
                            });
                            *room.cursor.lock().await = relay_event.id.clone();
                            let _ = room.sender.send(RelayMessage::Event(relay_event));
                        }
                    }
                }
                Err(error) => {
                    tracing::error!(%error, "collaboration room relay failed");
                    for room in &rooms {
                        let _ = room.sender.send(RelayMessage::StoreUnavailable);
                    }
                    tokio::time::sleep(STORE_RETRY_DELAY).await;
                    reader = self.connect_event_reader().await;
                }
            }
        }
    }

    async fn connect_event_reader(&self) -> <S as RoomEventStore>::Reader {
        loop {
            match self.store.event_reader().await {
                Ok(reader) => return reader,
                Err(error) => {
                    tracing::error!(%error, "failed to connect collaboration room relay");
                    tokio::time::sleep(STORE_RETRY_DELAY).await;
                }
            }
        }
    }
}

fn now_nanos() -> u128 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_nanos()
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::AtomicUsize;

    use super::*;
    use crate::application::error::{StoreError, StoreResult};
    use crate::application::port::{
        CompactionStore, CompactionTaskReader, PresenceStore, RoomEventReader, RoomEventStore,
        StoreHealth,
    };
    use crate::domain::model::{CompactionTask, RoomEvent};

    struct EmptyEventReader;

    impl RoomEventReader for EmptyEventReader {
        async fn read(
            &mut self,
            _rooms: &[RoomCursor],
        ) -> StoreResult<Vec<(usize, Vec<RoomEvent>)>> {
            std::future::pending().await
        }
    }

    struct EmptyTaskReader;

    impl CompactionTaskReader for EmptyTaskReader {
        async fn read(
            &mut self,
            _consumer: &str,
            _count: usize,
        ) -> StoreResult<Vec<CompactionTask>> {
            std::future::pending().await
        }
    }

    #[derive(Default)]
    struct FakeStore {
        latest_calls: AtomicUsize,
        refresh_calls: AtomicUsize,
        claims: AtomicUsize,
        acknowledged: Notify,
    }

    impl RoomEventStore for FakeStore {
        async fn room_initialized(&self, _room_id: &str) -> StoreResult<bool> {
            Ok(false)
        }
        async fn initialize_room(&self, _room_id: &str, _update: &[u8]) -> StoreResult<()> {
            Ok(())
        }
        type Reader = EmptyEventReader;

        async fn event_reader(&self) -> StoreResult<Self::Reader> {
            Ok(EmptyEventReader)
        }

        async fn latest_event_id(&self, _room_id: &str) -> StoreResult<EventCursor> {
            self.latest_calls.fetch_add(1, Ordering::Relaxed);
            Ok(EventCursor::default())
        }

        async fn load_room(&self, _room_id: &str) -> StoreResult<RoomState> {
            Err(StoreError::new("not used"))
        }

        async fn append_event(
            &self,
            _room_id: &str,
            _kind: EventKind,
            _origin: &str,
            _payload: &[u8],
        ) -> StoreResult<()> {
            Ok(())
        }
    }

    impl PresenceStore for FakeStore {
        async fn register_connection(
            &self,
            _room_id: &str,
            _connection_id: &str,
        ) -> StoreResult<()> {
            Ok(())
        }

        async fn refresh_connection(
            &self,
            _room_id: &str,
            _connection_id: &str,
        ) -> StoreResult<()> {
            self.refresh_calls.fetch_add(1, Ordering::Relaxed);
            Ok(())
        }

        async fn update_awareness(
            &self,
            _room_id: &str,
            _connection_id: &str,
            _client: &AwarenessClient,
        ) -> StoreResult<bool> {
            Ok(false)
        }

        async fn read_awareness(&self, _room_id: &str) -> StoreResult<Vec<Bytes>> {
            Ok(Vec::new())
        }

        async fn disconnect(
            &self,
            _room_id: &str,
            _connection_id: &str,
            _require_expired: bool,
        ) -> StoreResult<()> {
            Ok(())
        }

        async fn expired_connections(&self, _limit: usize) -> StoreResult<Vec<(String, String)>> {
            Ok(Vec::new())
        }
    }

    impl CompactionStore for FakeStore {
        type Reader = EmptyTaskReader;

        async fn task_reader(&self) -> StoreResult<Self::Reader> {
            Ok(EmptyTaskReader)
        }

        async fn claim_tasks(
            &self,
            _consumer: &str,
            _count: usize,
        ) -> StoreResult<Vec<CompactionTask>> {
            let attempt = self.claims.fetch_add(1, Ordering::Relaxed);
            if attempt == 0 {
                return Err(StoreError::new("disconnected"));
            }
            Ok(vec![CompactionTask {
                id: "pending".into(),
                room_id: "room".into(),
            }])
        }

        async fn compact_room(&self, _room_id: &str) -> StoreResult<()> {
            if self.claims.load(Ordering::Relaxed) == 2 {
                return Err(StoreError::new("temporary failure"));
            }
            Ok(())
        }

        async fn acknowledge_task(&self, _task_id: &str) -> StoreResult<()> {
            self.acknowledged.notify_one();
            Ok(())
        }
    }

    impl StoreHealth for FakeStore {
        fn is_ready(&self) -> bool {
            true
        }

        async fn ping(&self) -> StoreResult<()> {
            Ok(())
        }
    }

    fn options() -> RoomManagerOptions {
        RoomManagerOptions {
            connection_buffer: 8,
            initial_sync_timeout: Duration::from_secs(1),
            lease_heartbeat: Duration::from_secs(1),
            worker_task_debounce: Duration::ZERO,
            worker_task_timeout: Duration::from_secs(2),
            worker_concurrency: 1,
        }
    }

    #[tokio::test]
    async fn workers_retry_failed_claims_and_compactions_and_stop_together() {
        let manager = RoomManager::new(FakeStore::default(), options());
        let mut tasks = manager.start();
        let weak = Arc::downgrade(&manager);
        tokio::time::timeout(
            Duration::from_secs(6),
            manager.store.acknowledged.notified(),
        )
        .await
        .unwrap();
        assert_eq!(manager.store.claims.load(Ordering::Relaxed), 3);
        drop(manager);
        tokio::time::timeout(Duration::from_secs(1), tasks.shutdown())
            .await
            .unwrap();
        assert!(weak.upgrade().is_none());
    }

    #[tokio::test]
    async fn repeated_room_joins_load_the_store_cursor_once() {
        let manager = RoomManager::new(FakeStore::default(), options());

        let first = manager.join(Arc::from("room")).await.unwrap();
        let second = manager.join(Arc::from("room")).await.unwrap();

        assert_eq!(manager.store.latest_calls.load(Ordering::Relaxed), 1);
        manager.leave(first).await;
        let still_active = manager.join(Arc::from("room")).await.unwrap();
        assert_eq!(manager.store.latest_calls.load(Ordering::Relaxed), 1);
        manager.leave(second).await;
        manager.leave(still_active).await;

        let third = manager.join(Arc::from("room")).await.unwrap();
        assert_eq!(manager.store.latest_calls.load(Ordering::Relaxed), 2);
        manager.leave(third).await;
    }

    #[tokio::test]
    async fn session_operations_use_the_store_port_and_propagate_errors() {
        let manager = RoomManager::new(FakeStore::default(), options());

        manager
            .refresh_connection("room", "connection")
            .await
            .unwrap();
        assert_eq!(manager.store.refresh_calls.load(Ordering::Relaxed), 1);
        assert_eq!(
            manager.load_room("room").await.unwrap_err().to_string(),
            "not used"
        );
    }

    #[test]
    fn relay_filters_the_origin_and_initial_cursor() {
        let initial = EventCursor::new(10, 1);
        let own_event = RelayEvent {
            id: EventCursor::new(10, 2),
            origin: "connection".to_string(),
            frame: Bytes::new(),
        };
        let old_event = RelayEvent {
            id: initial.clone(),
            origin: "other".to_string(),
            frame: Bytes::new(),
        };
        let new_event = RelayEvent {
            id: EventCursor::new(10, 2),
            origin: "other".to_string(),
            frame: Bytes::new(),
        };

        assert!(!own_event.should_forward_to("connection", &initial));
        assert!(!old_event.should_forward_to("connection", &initial));
        assert!(new_event.should_forward_to("connection", &initial));
    }

    #[test]
    fn relay_clones_share_the_encoded_frame() {
        let event = Arc::new(RelayEvent {
            id: EventCursor::default(),
            origin: "origin".to_string(),
            frame: Bytes::from(vec![1, 2, 3]),
        });
        let first = RelayMessage::Event(Arc::clone(&event));
        let second = first.clone();
        let (RelayMessage::Event(first), RelayMessage::Event(second)) = (first, second) else {
            panic!("expected relay events");
        };

        assert!(Arc::ptr_eq(&first, &second));
        assert_eq!(first.frame.as_ptr(), second.frame.as_ptr());
    }
}
