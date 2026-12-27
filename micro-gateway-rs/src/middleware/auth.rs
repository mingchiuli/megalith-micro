use axum::{
    extract::{Request, State},
    http::{StatusCode, header},
    middleware::Next,
    response::{IntoResponse, Response},
};
use tracing::Instrument;

use crate::client::GatewayState;
use crate::exception::{ClientError, HandlerError};
use crate::proxy::{extract_token, prepare_route_request, validate_cookie_origin};

pub async fn process(
    State(state): State<GatewayState>,
    mut request: Request,
    next: Next,
) -> Result<Response, HandlerError> {
    if request.uri().path() == "/actuator/health" {
        return Ok(next.run(request).await);
    }

    validate_cookie_origin(&request, &state.allowed_origins)?;

    let method = request.method();
    let path = request.uri().path();
    let span = tracing::info_span!(
        "request_handler",
        http.method = %method,
        http.uri = %path,
        otel.name = format!("Request: {method} {path}")
    );

    async move {
        let token = extract_token(&request);
        let route_request =
            prepare_route_request(request.method(), request.headers(), request.uri());
        let route = match state.auth.authorize(route_request, &token).await {
            Ok(route) => route,
            Err(error) => return Ok(authorization_failure(error)),
        };
        request.extensions_mut().insert(route);
        Ok(next.run(request).await)
    }
    .instrument(span)
    .await
}

// Only a rejection before forwarding is safe to retry. A downstream 401 may be
// a rejected one-time read code rather than an expired session.
fn authorization_failure(error: ClientError) -> Response {
    let mut response = HandlerError::from(error).into_response();
    if response.status() == StatusCode::UNAUTHORIZED {
        response.headers_mut().insert(
            header::WWW_AUTHENTICATE,
            header::HeaderValue::from_static("Bearer error=\"invalid_token\""),
        );
    }
    response
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_authentication_failures_challenge_the_session() {
        for status in [401, 403, 503] {
            let res = authorization_failure(ClientError::Status(status, "rejected".into()));
            assert_eq!(res.status(), status);
            assert_eq!(
                res.headers().contains_key(header::WWW_AUTHENTICATE),
                status == 401
            );
        }
    }
}
