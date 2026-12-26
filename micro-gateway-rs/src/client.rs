mod auth_client;
mod http_client;

use crate::config::AppConfig;
use auth_client::AuthClient;
#[cfg(test)]
pub(crate) use http_client::create_http_client;
pub(crate) use http_client::{HttpClient, request_raw};
use opentelemetry::{InstrumentationScope, global, metrics::Counter};
use std::sync::Arc;

#[derive(Clone)]
pub struct GatewayState {
    pub(crate) client: HttpClient,
    pub(crate) auth: AuthClient,
    pub(crate) allowed_origins: Arc<str>,
    pub(crate) requests: Counter<u64>,
}

impl GatewayState {
    pub fn from_config(config: AppConfig) -> Self {
        let client = http_client::create_http_client();
        let blog = config.megalith.blog;
        let scope = InstrumentationScope::builder(config.server.name).build();
        Self {
            auth: AuthClient::from_config(client.clone(), blog.auth),
            client,
            allowed_origins: blog.frontend.allowed_origins.into(),
            requests: global::meter_with_scope(scope)
                .u64_counter("http_requests_total")
                .with_description("Total number of HTTP requests")
                .build(),
        }
    }
}
