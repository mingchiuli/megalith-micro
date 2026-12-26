use super::{http_handler, ws_handler};
use axum::extract::{FromRequestParts, State};
use axum::http::header;
use axum::{
    body::Body,
    extract::WebSocketUpgrade,
    http::{Request, Uri},
    response::IntoResponse,
};
use opentelemetry::KeyValue;

use crate::client::GatewayState;
use crate::exception::HandlerError;
use crate::proxy::AuthorizedRoute;

pub async fn handle(
    State(state): State<GatewayState>,
    uri: Uri,
    mut req: Request<Body>,
) -> impl IntoResponse {
    let Some(route) = req.extensions().get::<AuthorizedRoute>().cloned() else {
        return HandlerError::new(
            hyper::StatusCode::INTERNAL_SERVER_ERROR,
            "authorized route is missing",
        )
        .into_response();
    };

    state.requests.add(
        1,
        &[KeyValue::new("path", route.route_pattern().to_owned())],
    );

    if is_websocket_request(&req) {
        let (mut parts, body) = req.into_parts();
        if let Ok(upgrade) = WebSocketUpgrade::from_request_parts(&mut parts, &()).await {
            return ws_handler::ws_route_handler(upgrade, uri, route)
                .await
                .into_response();
        }
        req = Request::from_parts(parts, body);
    }

    http_handler::handle_request(&state.client, req, route)
        .await
        .into_response()
}

fn is_websocket_request(req: &Request<Body>) -> bool {
    // Dispatch requires a complete handshake; origin checks also cover partial upgrades.
    let connection_upgrade = req
        .headers()
        .get(header::CONNECTION)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|s| {
            s.split(',')
                .any(|p| p.trim().eq_ignore_ascii_case("upgrade"))
        });

    let upgrade_websocket = req
        .headers()
        .get(header::UPGRADE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|s| s.eq_ignore_ascii_case("websocket"));

    connection_upgrade
        && upgrade_websocket
        && req.headers().contains_key("sec-websocket-key")
        && req.headers().contains_key("sec-websocket-version")
}
