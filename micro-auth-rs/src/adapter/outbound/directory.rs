use crate::{application::ports::Authorization, domain::authorization::Authority};
use anyhow::{Context, Result, ensure};
use cache_rs::{Argument, Cache, Contract, cache};
use megalith_api::{client::BaseClient, user::*};
use serde::Deserialize;
use std::{
    collections::{BTreeSet, HashMap},
    sync::Arc,
    time::Duration,
};

pub const USER_ACCESS: Contract = Contract::new("auth-user-access", 1, Duration::from_secs(1800));
pub const ROLE_AUTHORIZATION: Contract =
    Contract::new("auth-role-authorization", 1, Duration::from_secs(1800));
const LEGACY_NAVIGATION: Contract =
    Contract::new("auth-role-navigation", 1, Duration::from_secs(1800));
pub const ROLE_NAVIGATION: Contract =
    Contract::new("auth-role-navigation", 2, Duration::from_secs(1800));
pub const AUTHORITIES: Contract =
    Contract::new("auth-system-authorities", 1, Duration::from_secs(1800));
pub const CONTRACTS: [Contract; 4] = [
    USER_ACCESS,
    ROLE_AUTHORIZATION,
    ROLE_NAVIGATION,
    AUTHORITIES,
];

#[derive(Clone)]
pub struct Directory {
    pub base: BaseClient,
    pub cache: Arc<Cache>,
}

#[async_trait::async_trait]
impl crate::application::ports::UserDirectory for Directory {
    async fn find_by_id(&self, id: i64) -> Result<UserEntityRpcVo> {
        Ok(self.base.user(id).await?)
    }
    async fn login_snapshot(&self, name: &str) -> Result<LoginSnapshot> {
        Ok(self.base.login_snapshot(name).await?)
    }
    async fn require_recipient(&self, channel: crate::domain::Channel, name: &str) -> Result<()> {
        match channel {
            crate::domain::Channel::Email => self.base.user_by_email(name).await?,
            crate::domain::Channel::Sms => self.base.user_by_phone(name).await?,
        };
        Ok(())
    }
    async fn lock_account(&self, id: i64) -> Result<()> {
        Ok(self.base.lock(id).await?)
    }
    async fn update_login(&self, name: &str) -> Result<()> {
        Ok(self.base.update_login(name).await?)
    }

    async fn authorization(&self, id: Option<i64>, fresh: bool) -> Result<Authorization> {
        if fresh && let Some(id) = id {
            let snapshot = self.base.authorization(id).await?;
            ensure!(
                snapshot.access.user_id == Some(id),
                "unexpected authorization subject"
            );
            return Ok(Authorization {
                routes: snapshot.routes.into_iter().map(Authority::from).collect(),
                access: Some(snapshot.access),
                roles: snapshot.roles,
            });
        }
        let routes = if fresh {
            self.load_authorities().await?
        } else {
            self.authorities().await?
        };
        let Some(id) = id else {
            return Ok(Authorization {
                routes,
                access: None,
                roles: vec![],
            });
        };
        let access = self
            .cached_user_access(id)
            .await?
            .context("missing user access")?;
        ensure!(
            access.user_id == Some(id),
            "unexpected authorization subject"
        );
        let roles = if access.exists && access.status == Some(0) && !access.role_ids.is_empty() {
            self.cached_role_authorizations()
                .await?
                .context("missing role authorizations")?
        } else {
            vec![]
        };
        Ok(Authorization {
            routes,
            access: Some(access),
            roles,
        })
    }
    async fn authorities(&self) -> Result<Vec<Authority>> {
        let started = std::time::Instant::now();
        let result = self
            .cached_authorities()
            .await
            .and_then(|routes| routes.context("missing authorities"));
        let elapsed = started.elapsed();
        if elapsed >= Duration::from_secs(1) {
            tracing::warn!(elapsed_ms = elapsed.as_millis(), "slow route lookup");
        }
        result
    }
    async fn navigation(&self, roles: &[String]) -> Result<Vec<MenuRpcVo>> {
        if roles.is_empty() {
            return Ok(Vec::new());
        }
        let mut menus = self
            .cached_navigation()
            .await?
            .context("missing navigation")?;
        Ok(roles
            .iter()
            .filter_map(|role| menus.remove(role))
            .flatten()
            .collect())
    }
}

impl Directory {
    #[cache(USER_ACCESS)]
    async fn cached_user_access(&self, id: i64) -> Result<Option<UserAccessRpcVo>> {
        Ok(Some(self.base.user_access(id).await?))
    }

    #[cache(ROLE_AUTHORIZATION)]
    async fn cached_role_authorizations(&self) -> Result<Option<Vec<RoleAuthorizationRpcVo>>> {
        Ok(Some(self.base.all_roles().await?))
    }

    #[cache(ROLE_NAVIGATION)]
    async fn cached_navigation(&self) -> Result<Option<HashMap<String, Vec<MenuRpcVo>>>> {
        Ok(Some(self.base.navigation().await?))
    }

    #[cache(AUTHORITIES)]
    async fn cached_authorities(&self) -> Result<Option<Vec<Authority>>> {
        Ok(Some(self.load_authorities().await?))
    }

    async fn load_authorities(&self) -> Result<Vec<Authority>> {
        Ok(self
            .base
            .all_authorities()
            .await?
            .into_iter()
            .map(Authority::from)
            .collect())
    }
    pub async fn evict(&self, event: &AuthCacheEvictMessage) -> Result<()> {
        self.cache.evict(event.keys()).await
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuthCacheEvictMessage {
    #[serde(default, deserialize_with = "megalith_api::null_default")]
    pub user_ids: Vec<i64>,
    #[serde(default, deserialize_with = "megalith_api::null_default")]
    pub role_ids: Vec<i64>,
    #[serde(default, deserialize_with = "megalith_api::null_default")]
    pub role_codes: Vec<String>,
    pub evict_menus: bool,
    pub evict_routes: bool,
}
impl AuthCacheEvictMessage {
    pub fn keys(&self) -> BTreeSet<String> {
        let mut keys: BTreeSet<_> = self
            .user_ids
            .iter()
            .map(|id| USER_ACCESS.descriptor.key(&[Argument::long(*id)]))
            .collect();
        if !self.role_ids.is_empty() {
            keys.insert(ROLE_AUTHORIZATION.descriptor.key(&[]));
        }
        if self.evict_menus {
            keys.insert(ROLE_NAVIGATION.descriptor.key(&[]));
            keys.extend(
                self.role_codes
                    .iter()
                    .map(|code| LEGACY_NAVIGATION.descriptor.key(&[Argument::string(code)])),
            );
        }
        if self.evict_routes {
            keys.insert(AUTHORITIES.descriptor.key(&[]));
        }
        keys
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_menu_change_evicts_the_shared_snapshot_and_previous_role_keys() {
        let event: AuthCacheEvictMessage = serde_json::from_str(
            r#"{"roleCodes":["editor"],"evictMenus":true,"evictRoutes":false}"#,
        )
        .unwrap();
        assert_eq!(
            event.keys(),
            BTreeSet::from([
                ROLE_NAVIGATION.descriptor.key(&[]),
                LEGACY_NAVIGATION
                    .descriptor
                    .key(&[Argument::string("editor")]),
            ])
        );
    }

    #[test]
    fn service_change_evicts_only_the_shared_route_snapshot() {
        let event: AuthCacheEvictMessage = serde_json::from_str(
            r#"{"userIds":[],"roleIds":[],"roleCodes":[],"evictMenus":false,"evictRoutes":true}"#,
        )
        .unwrap();
        assert_eq!(
            event.keys(),
            BTreeSet::from([AUTHORITIES.descriptor.key(&[])])
        );
    }
}
