use std::{
    error::Error,
    fmt::{Display, Formatter, Result},
};

use axum::{
    http::header,
    response::{IntoResponse, Response},
};
use hyper::StatusCode;

#[derive(Debug)]
pub struct HandlerError {
    status: StatusCode,
    message: String,
}

impl HandlerError {
    pub fn new(status: StatusCode, message: impl Into<String>) -> Self {
        Self {
            status,
            message: message.into(),
        }
    }

    pub fn forbidden(message: &str) -> Self {
        Self::new(StatusCode::FORBIDDEN, message)
    }
}

impl IntoResponse for HandlerError {
    fn into_response(self) -> Response {
        let retryable = self.status == StatusCode::SERVICE_UNAVAILABLE;
        let mut response = (self.status, self.message).into_response();
        if retryable {
            response
                .headers_mut()
                .insert(header::RETRY_AFTER, "1".parse().expect("valid retry-after"));
        }
        response
    }
}

impl From<ClientError> for HandlerError {
    fn from(error: ClientError) -> Self {
        tracing::error!(%error, "gateway client error");
        match error {
            ClientError::Network(msg) => Self::new(StatusCode::SERVICE_UNAVAILABLE, msg),
            ClientError::Request(msg) => Self::new(StatusCode::BAD_GATEWAY, msg),
            ClientError::Status(code, msg) => Self::new(
                StatusCode::from_u16(code).unwrap_or(StatusCode::INTERNAL_SERVER_ERROR),
                msg,
            ),
            ClientError::Serialization(msg)
            | ClientError::Response(msg)
            | ClientError::Deserialize(msg) => Self::new(StatusCode::INTERNAL_SERVER_ERROR, msg),
        }
    }
}

/// Client error types
#[derive(Debug)]
pub enum ClientError {
    Network(String),
    Serialization(String),
    Request(String),
    Response(String),
    /// Add status code for HTTP errors
    Status(u16, String),
    Deserialize(String),
}

impl Error for ClientError {}

impl Display for ClientError {
    fn fmt(&self, f: &mut Formatter) -> Result {
        match self {
            ClientError::Network(msg) => write!(f, "Network error: {}", msg),
            ClientError::Serialization(msg) => write!(f, "Serialization error: {}", msg),
            ClientError::Request(msg) => write!(f, "Request error: {}", msg),
            ClientError::Status(_, msg) => write!(f, "{}", msg),
            ClientError::Deserialize(msg) => write!(f, "Deserialize error: {}", msg),
            ClientError::Response(msg) => write!(f, "Response error: {}", msg),
        }
    }
}

impl ClientError {
    pub fn upstream(self) -> Self {
        match self {
            Self::Status(..) => self,
            error => Self::Status(StatusCode::BAD_GATEWAY.as_u16(), error.to_string()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn client_error_display_messages() {
        assert!(
            ClientError::Network("net".into())
                .to_string()
                .contains("Network")
        );
        assert!(
            ClientError::Serialization("s".into())
                .to_string()
                .contains("Serialization")
        );
        assert!(
            ClientError::Request("r".into())
                .to_string()
                .contains("Request")
        );
        assert!(
            ClientError::Response("r".into())
                .to_string()
                .contains("Response")
        );
        assert!(
            ClientError::Deserialize("d".into())
                .to_string()
                .contains("Deserialize")
        );
        assert_eq!(
            ClientError::Status(404, "not found".into()).to_string(),
            "not found"
        );
    }

    #[test]
    fn client_error_to_handler_error_status_codes() {
        for (error, status) in [
            (ClientError::Network("e".into()), 503),
            (ClientError::Serialization("e".into()), 500),
            (ClientError::Request("e".into()), 502),
            (ClientError::Response("e".into()), 500),
            (ClientError::Status(404, "e".into()), 404),
            (ClientError::Status(9999, "e".into()), 500),
            (ClientError::Deserialize("e".into()), 500),
        ] {
            let handler = HandlerError::from(error);
            assert_eq!(handler.message, "e");
            let response = handler.into_response();
            assert_eq!(response.status(), status);
            assert_eq!(
                response.headers().contains_key(header::RETRY_AFTER),
                status == 503
            );
        }
    }

    #[test]
    fn upstream_preserves_http_status() {
        match ClientError::Status(403, "no".into()).upstream() {
            ClientError::Status(c, m) => {
                assert_eq!(c, 403);
                assert_eq!(m, "no");
            }
            _ => panic!("wrong variant"),
        }
    }

    #[test]
    fn upstream_transport_failure_is_bad_gateway() {
        match ClientError::Network("connection closed".into()).upstream() {
            ClientError::Status(c, _) => assert_eq!(c, StatusCode::BAD_GATEWAY.as_u16()),
            _ => panic!("wrong variant"),
        }
    }

    #[test]
    fn forbidden_helper_builds_403_error() {
        let e = HandlerError::forbidden("nope");
        assert_eq!(e.status, StatusCode::FORBIDDEN);
        assert_eq!(e.message, "nope");
    }
}
