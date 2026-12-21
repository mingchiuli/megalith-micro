use crate::application::ports::LoginEvents;
use anyhow::Result;
use megalith_api::user::{USER_LOGGED_IN_EXCHANGE, UserLoggedInMessage};
use megalith_service_runtime::messaging::Publisher;

pub struct LoginPublisher(Publisher);

impl LoginPublisher {
    pub fn new(url: String) -> Self {
        Self(Publisher::new(url))
    }
}

#[async_trait::async_trait]
impl LoginEvents for LoginPublisher {
    async fn publish(&self, event: &UserLoggedInMessage) -> Result<()> {
        self.0
            .publish_json(
                USER_LOGGED_IN_EXCHANGE,
                &event.event_id,
                &serde_json::to_vec(event)?,
            )
            .await
    }
}
