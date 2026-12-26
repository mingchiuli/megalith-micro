use axum::Router;
use axum::extract::DefaultBodyLimit;
use axum::middleware;
use axum::routing::{get, post};
use std::time::Duration;
use tokio::task::JoinSet;

use crate::adapter::inbound::health::health;
use crate::adapter::inbound::initialize::{
    INITIALIZE_ROUTE, initialize, initialized, observe_initialize,
};
use crate::adapter::inbound::websocket::ws_handler;
use crate::adapter::outbound::redis::RedisSessionStore;
use crate::application::{RoomManager, RoomManagerOptions};
use crate::config::AppConfig;

pub async fn set_route(config: AppConfig) -> redis::RedisResult<(Router, JoinSet<()>)> {
    let AppConfig {
        redis,
        sync,
        worker,
        ..
    } = config;
    let options = RoomManagerOptions {
        connection_buffer: sync.connection_buffer,
        initial_sync_timeout: Duration::from_secs(sync.initial_sync_timeout_seconds.max(1)),
        lease_heartbeat: Duration::from_secs(sync.lease_heartbeat_seconds.max(1)),
        worker_task_debounce: Duration::from_secs(worker.task_debounce_seconds),
        worker_task_timeout: Duration::from_secs(worker.task_timeout_seconds),
        worker_concurrency: worker.concurrency,
    };
    let store = RedisSessionStore::connect(redis, sync, worker).await?;
    store.ensure_worker_group().await?;
    let room_manager = RoomManager::new(store, options);
    let tasks = room_manager.start();

    let router = Router::new()
        .route("/rooms/{room_id}", get(ws_handler::<RedisSessionStore>))
        .route(
            INITIALIZE_ROUTE,
            post(initialize::<RedisSessionStore>)
                .head(initialized::<RedisSessionStore>)
                .layer(DefaultBodyLimit::disable())
                .route_layer(middleware::from_fn(observe_initialize)),
        )
        .route("/actuator/health", get(health::<RedisSessionStore>))
        .with_state(room_manager);
    Ok((router, tasks))
}
