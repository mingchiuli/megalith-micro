use super::ports::UserDirectory;
use std::{sync::Arc, time::Duration};
use tokio::sync::oneshot;

/// Read once at startup, then after each idle interval. Never overlap loads or
/// cancel a cache fill halfway through releasing its distributed lock.
pub async fn run(
    directory: Arc<dyn UserDirectory>,
    interval: Duration,
    mut stop: oneshot::Receiver<()>,
) {
    loop {
        // Use the normal read path, not the authoritative ticket lookup.
        if let Err(error) = directory.authorities(false).await {
            tracing::warn!(%error, "route cache warmup failed");
        }
        tokio::select! {
            biased;
            _ = &mut stop => return,
            _ = tokio::time::sleep(interval) => {}
        }
    }
}
