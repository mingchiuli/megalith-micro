//! The Gradle fixture owns the base process and its isolated database.
#![cfg(feature = "client")]

use megalith_api_rs::{
    client::BaseClient,
    user::{LoginType, USER_LOGGED_IN_EXCHANGE, UserLoggedInMessage},
};
use megalith_messaging::Publisher;
use std::{error::Error, time::Duration};

#[tokio::test]
#[ignore = "run python3 -m scripts.checks base-contract"]
async fn reads_auth_and_rebuild_snapshots() -> Result<(), Box<dyn Error>> {
    let http = reqwest::Client::builder()
        .timeout(Duration::from_secs(5))
        .build()?;
    let base = BaseClient::new(http, &std::env::var("MICRO_BASE_TEST_URL")?);

    let login = base.login_snapshot("contract-reader").await?;
    assert_eq!(login.user_id, 101);
    assert!(login.enabled_role);
    assert!(login.menus.is_empty());
    assert!(login.authority_codes.is_empty());
    assert!(base.navigation().await?.is_empty());
    let fresh = base.authorization(101).await?;
    assert_eq!(fresh.access.role_ids, [201]);
    assert_eq!(fresh.roles.len(), 1);
    assert_eq!(fresh.roles[0].data_permissions, ["BLOG_VIEW_ALL"]);
    assert!(!base.authorization(999999).await?.access.exists);

    let access = base.user_access(101).await?;
    assert!(access.exists);
    assert_eq!(access.user_id, Some(101));
    assert_eq!(access.role_ids, [201]);
    assert_eq!(access.status, Some(0));
    let roles = base.all_roles().await?;
    assert_eq!(roles.len(), 1);
    assert!(roles[0].exists);
    assert_eq!(roles[0].role_id, Some(201));
    assert_eq!(roles[0].code.as_deref(), Some("reader"));
    assert_eq!(roles[0].data_permissions, ["BLOG_VIEW_ALL"]);
    assert!(!base.user_access(999999).await?.exists);
    assert!(base.all_authorities().await?.is_empty());

    let detail = base.detail(301, None).await?;
    assert_eq!(detail.publication.revision_id, Some(401));
    assert_eq!(detail.publication.user_id, Some(101));
    let body = detail.body.unwrap();
    assert_eq!(body.content.as_deref(), Some("Content"));
    assert_eq!(body.sensitive_content.len(), 2);
    assert_eq!(body.sensitive_content[0].start_index, Some(0));
    assert_eq!(body.sensitive_content[1].end_index, Some(6));
    let current = base.detail(301, Some(401)).await?;
    assert!(current.body.is_none());
    assert_eq!(current.publication.read_count, Some(12));
    assert!(base.detail(301, Some(400)).await?.body.is_some());
    assert!(base.detail(999999, None).await.is_err());

    assert!(base.index_status().await?.ready());
    let public = base.snapshots(300, 1).await?;
    assert_eq!(public.len(), 1);
    assert_eq!(public[0].id, Some(301));
    assert_eq!(public[0].published_revision_id, Some(401));
    assert_eq!(public[0].read_count, Some(12));
    assert_eq!(public[0].title.as_deref(), Some("Contract article"));

    let admin = base.admin_snapshots(300, 1).await?;
    assert_eq!(admin.len(), 1);
    assert_eq!(admin[0].blog.as_ref().unwrap().admin_revision, Some(3));
    assert_eq!(admin[0].published_revision.as_ref().unwrap().id, Some(401));
    let history = base.revision_snapshots(400, 1).await?;
    assert_eq!(history.len(), 1);
    assert_eq!(history[0].blog_id, Some(301));
    assert_eq!(history[0].id, Some(401));
    assert_eq!(history[0].history_generation, Some(0));
    assert!(base.revision_snapshots(401, 1).await?.is_empty());

    base.increment_views(301).await?;
    assert_eq!(
        base.detail(301, Some(401)).await?.publication.read_count,
        Some(13)
    );
    let publisher = Publisher::new(std::env::var("MICRO_BASE_TEST_AMQP_URL")?);
    let event = UserLoggedInMessage {
        event_id: "contract-login".into(),
        user_id: login.user_id,
        login_type: LoginType::Password,
        occurred_at: 1_800_000_000_000,
    };
    publisher
        .publish_json(
            USER_LOGGED_IN_EXCHANGE,
            &event.event_id,
            &serde_json::to_vec(&event)?,
        )
        .await?;
    base.lock(101).await?;
    assert_eq!(base.user_access(101).await?.status, Some(1));
    Ok(())
}
