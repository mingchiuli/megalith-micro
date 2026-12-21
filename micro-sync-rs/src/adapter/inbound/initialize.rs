use crate::application::port::CollaborationStore;
use crate::application::room_manager::RoomManager;
use axum::{
    Json,
    extract::{Path, Request, State},
    http::{HeaderMap, StatusCode},
    middleware::Next,
    response::Response,
};
use opentelemetry::{KeyValue, global, metrics::Histogram};
use serde::Deserialize;
use std::{
    sync::{Arc, LazyLock},
    time::Instant,
};
use tracing::Instrument;

pub(crate) const INITIALIZE_ROUTE: &str = "/inner/rooms/{room_id}/initialize";

static REQUEST_DURATION: LazyLock<Histogram<f64>> = LazyLock::new(|| {
    global::meter("micro-sync")
        .f64_histogram("http.server.request.duration")
        .with_unit("s")
        .build()
});

pub(crate) async fn observe_initialize(request: Request, next: Next) -> Response {
    let method = request.method().clone();
    let started = Instant::now();
    let response = next.run(request).await;
    REQUEST_DURATION.record(
        started.elapsed().as_secs_f64(),
        &[
            KeyValue::new("http.route", INITIALIZE_ROUTE),
            KeyValue::new("http.request.method", method.to_string()),
            KeyValue::new(
                "http.response.status_code",
                i64::from(response.status().as_u16()),
            ),
        ],
    );
    response
}

#[derive(Deserialize)]
pub(crate) struct InitializeRoom {
    content: String,
}

fn validate(room_id: &str) -> Result<(), StatusCode> {
    if room_id.len() > 128
        || !room_id
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b':' | b'-'))
    {
        return Err(StatusCode::BAD_REQUEST);
    }
    Ok(())
}

pub(crate) async fn initialized<S: CollaborationStore>(
    Path(room_id): Path<String>,
    State(manager): State<Arc<RoomManager<S>>>,
    headers: HeaderMap,
) -> Result<StatusCode, StatusCode> {
    validate(&room_id)?;
    let span = tracing::info_span!("check_collaboration_room");
    megalith_otel::set_parent_from_headers(&span, &headers);
    match manager.room_initialized(&room_id).instrument(span).await {
        Ok(true) => Ok(StatusCode::NO_CONTENT),
        Ok(false) => Ok(StatusCode::NOT_FOUND),
        Err(error) => {
            tracing::warn!(%error, "failed to check collaboration room");
            Err(StatusCode::SERVICE_UNAVAILABLE)
        }
    }
}

pub(crate) async fn initialize<S: CollaborationStore>(
    Path(room_id): Path<String>,
    State(manager): State<Arc<RoomManager<S>>>,
    headers: HeaderMap,
    Json(body): Json<InitializeRoom>,
) -> Result<StatusCode, StatusCode> {
    validate(&room_id)?;
    let span = tracing::info_span!("initialize_collaboration_room");
    megalith_otel::set_parent_from_headers(&span, &headers);
    manager
        .initialize_room(&room_id, &body.content)
        .instrument(span)
        .await
        .map_err(|error| {
            tracing::warn!(%error, "failed to initialize collaboration room");
            StatusCode::SERVICE_UNAVAILABLE
        })?;
    Ok(StatusCode::NO_CONTENT)
}
