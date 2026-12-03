use anyhow::{Context, Result};
use megalith_api::client::BaseClient;
use megalith_service_runtime::tasks::BackgroundTasks;
use megalith_service_runtime::{messaging, settings::Settings, web};
use micro_exhibit_rs::{
    adapter::{
        inbound::http,
        outbound::{
            directory::{BlogDirectory, CONTENT},
            state::{Change, StateStore},
        },
    },
    application::Exhibit,
};
use std::time::Duration;

fn main() -> Result<()> {
    let settings = Settings::load(include_str!("../application.yml"))?;
    let port = settings.parse("server.port")?;
    web::run("micro-exhibit", port, async move {
        let s = settings;
        let tasks = BackgroundTasks::default();
        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(10))
            .build()?;
        let redis = s.redis().await?;
        let cache = s.cache(redis.clone(), &[CONTENT]).await?;
        let blogs = BlogDirectory {
            base: BaseClient::new(http.clone(), &s.get("megalith.blog.blog-url")?),
            cache,
        };
        let store = StateStore { redis };
        let app = Exhibit {
            tasks: tasks.clone(),
            blogs: std::sync::Arc::new(blogs.clone()),
            store: std::sync::Arc::new(store.clone()),
            recommendations: std::sync::Arc::new(
                micro_exhibit_rs::adapter::outbound::search::SearchReader {
                    http,
                    search: s.get("megalith.blog.search-url")?,
                    page_size: s.parse("megalith.blog.blog-page-size")?,
                },
            ),
        };
        let event_store = store;
        let event_blogs = blogs.clone();
        let consumer = messaging::consume(
            s.amqp()?,
            "blog.change.queue.cache",
            "blog.change.fanout.exchange",
            move |bytes| {
                let store = event_store.clone();
                let blogs = event_blogs.clone();
                async move {
                    let event: Change = serde_json::from_slice(&bytes)?;
                    store.apply(&event).await?;
                    blogs
                        .evict_content(
                            event.blog_snapshot.id.context("missing blog id")?,
                            event.blog_snapshot.published_revision_id,
                            event.previous_published_revision_id,
                        )
                        .await
                }
            },
        );
        let health = blogs.cache;
        let result = web::serve(
            port,
            http::router(app),
            health.clone(),
            consumer.readiness(),
        )
        .await;
        tokio::join!(consumer.shutdown(), tasks.shutdown());
        if let Some(cache) = std::sync::Arc::into_inner(health) {
            cache.shutdown().await?;
        }
        result
    })
}
