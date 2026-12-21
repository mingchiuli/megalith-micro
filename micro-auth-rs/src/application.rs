pub mod ports;
pub mod route_warmup;

use crate::domain::{
    Channel, authorization,
    token::{Tokens, now_ms},
};
use anyhow::{Context, Result, ensure};
use megalith_api::auth::{AuthPrincipal, AuthRouteRequest, AuthorizedRoute};
use megalith_api::user::{LoginType, UserLoggedInMessage};
use megalith_service_runtime::tasks::BackgroundTasks;
use megalith_service_runtime::web::WebError;
use ports::{Delivery, LoginEvents, LoginStore, UserDirectory};
use serde::Deserialize;
use std::sync::Arc;
use uuid::Uuid;

#[derive(Clone)]
pub struct Auth {
    pub tasks: BackgroundTasks,
    pub directory: Arc<dyn UserDirectory>,
    pub tokens: Tokens,
    pub codes: Arc<dyn LoginStore>,
    pub login_events: Arc<dyn LoginEvents>,
    pub delivery: Arc<dyn Delivery>,
    pub cookies: CookiePolicy,
}

#[derive(Clone)]
pub struct CookiePolicy {
    pub path: String,
    pub secure: bool,
    pub same_site: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LoginRequest {
    login_type: LoginType,
    principal: String,
    credential: String,
}

#[derive(Debug)]
pub struct LoginPublicationFailed;

impl std::fmt::Display for LoginPublicationFailed {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("login temporarily unavailable")
    }
}

pub struct LoginResult {
    pub access: String,
    pub refresh: String,
    pub session: Option<LoginSession>,
}

pub struct LoginSession {
    pub user_id: i64,
    pub nickname: Option<String>,
    pub avatar: Option<String>,
    pub menu: authorization::MenuNode,
}

// Bundling these two resources must enforce the same GET permissions as the gateway.
fn can_bootstrap(routes: &[authorization::Authority], grants: &[String]) -> bool {
    ["/token/userinfo", "/auth/menu/nav"]
        .into_iter()
        .all(|path| {
            authorization::route(routes, "GET", path)
                .is_some_and(|route| route.allows(|code| grants.iter().any(|grant| grant == code)))
        })
}

// A combined response must not grant access unavailable via the separate GET.
fn included_read(
    routes: &[authorization::Authority],
    primary: &authorization::Authority,
    method: &str,
    path: &str,
    revision_id: Option<i64>,
    granted: impl Fn(&str) -> bool,
) -> Option<String> {
    let version;
    let read: &str = match (method, path) {
        ("POST", publish) if publish.ends_with("/publish") => {
            let blog_id = publish
                .strip_prefix("/sys/blog/")?
                .strip_suffix("/publish")?
                .parse::<i64>()
                .ok()?;
            let revision_id = revision_id.filter(|id| *id > 0)?;
            version = format!("/sys/blog/{blog_id}/versions/{revision_id}");
            &version
        }
        ("POST", "/sys/blog/edit/ticket") => "/sys/blog/edit/pull/echo",
        ("GET", "/sys/authority/list") => "/sys/service/list",
        ("GET", page)
            if page
                .strip_prefix("/sys/user/page/")
                .is_some_and(|n| n.parse::<u32>().is_ok()) =>
        {
            "/sys/role/valid/all"
        }
        _ => return None,
    };
    let extra = authorization::route(routes, "GET", read)?;
    (extra.service_host == primary.service_host
        && extra.service_port == primary.service_port
        && extra.allows(granted))
    .then(|| read.to_owned())
}

impl Auth {
    pub async fn login(&self, request: LoginRequest) -> Result<LoginResult> {
        let LoginRequest {
            login_type,
            principal,
            credential,
        } = request;
        ensure!(
            !principal.trim().is_empty() && !credential.trim().is_empty(),
            "非法登录"
        );
        let user = self.directory.login_snapshot(&principal).await?;
        let id = user.user_id;
        ensure!(user.status == Some(0), "账户被锁");
        ensure!(user.enabled_role, "role disabled");
        match login_type {
            LoginType::Password => {
                let hash = user.password.unwrap_or_default();
                let valid = tokio::task::spawn_blocking(move || {
                    bcrypt::verify(credential, &hash).unwrap_or(false)
                })
                .await?;
                if !valid {
                    if self.codes.password_failure(id).await? {
                        self.directory.lock_account(id).await?;
                    }
                    anyhow::bail!(
                        "Failed to authenticate since password does not match stored value"
                    );
                }
            }
            LoginType::Email => {
                self.codes
                    .verify(Channel::Email, &principal, &credential)
                    .await?
            }
            LoginType::Sms => {
                self.codes
                    .verify(Channel::Sms, &principal, &credential)
                    .await?
            }
        }
        let access = self.tokens.access(id)?;
        let refresh = self.tokens.refresh(id)?;
        let event = UserLoggedInMessage {
            event_id: Uuid::new_v4().to_string(),
            user_id: id,
            login_type,
            occurred_at: now_ms(),
        };
        let (cleared, routes) =
            tokio::join!(self.codes.clear_failures(id), self.directory.authorities());
        cleared?;
        self.login_events
            .publish(&event)
            .await
            .context(LoginPublicationFailed)?;
        // If unavailable, keep the original cookie-only contract without returning protected data.
        let session = match routes {
            Ok(routes) if can_bootstrap(&routes, &user.authority_codes) => {
                authorization::navigation(user.menus).map(|menu| LoginSession {
                    user_id: id,
                    nickname: user.nickname,
                    avatar: user.avatar,
                    menu,
                })
            }
            _ => None,
        };
        Ok(LoginResult {
            access,
            refresh,
            session,
        })
    }
    pub async fn send_code(&self, channel: Channel, principal: &str) -> Result<(), WebError> {
        self.directory.require_recipient(channel, principal).await?;
        let code = channel.generate();
        let reservation = Uuid::new_v4().to_string();
        if !self
            .codes
            .reserve(channel, principal, &code, &reservation)
            .await?
        {
            return Err(WebError(409, 23, "code existed".into()));
        }
        let result = match channel {
            Channel::Email => self.delivery.email(principal, &code).await,
            Channel::Sms => self.delivery.sms(principal, &code).await,
        };
        if let Err(failure) = result {
            if let Err(error) = self.codes.cancel(channel, principal, &reservation).await {
                tracing::warn!(%error,"login code cancellation failed");
            }
            return Err(failure.into());
        }
        Ok(())
    }
    pub async fn authorize(
        &self,
        query: AuthRouteRequest,
        bearer: &str,
    ) -> Result<AuthorizedRoute, WebError> {
        let fresh = query.route_mapping == "/sys/blog/edit/ticket";
        let mut expires = fresh.then(|| now_ms() + self.tokens.websocket_seconds * 1000);
        let claims = self
            .tokens
            .route(&query.route_mapping, bearer)
            .map_err(|_| WebError::token())?;
        let id = claims
            .as_ref()
            .map(|c| c.user_id())
            .transpose()
            .map_err(|_| WebError::token())?;
        let snapshot = self.directory.authorization(id, fresh).await?;
        let route = authorization::route(&snapshot.routes, &query.method, &query.route_mapping)
            .ok_or_else(WebError::denied)?;
        let mut principal = AuthPrincipal {
            user_id: 0,
            roles: vec![],
            data_permissions: vec![],
            included_read: None,
        };
        if let Some(access) = snapshot.access {
            if !access.exists || access.status != Some(0) {
                return Err(WebError::denied());
            }
            principal.user_id = access
                .user_id
                .and_then(|i| i.try_into().ok())
                .ok_or_else(WebError::denied)?;
            let roles = access
                .role_ids
                .iter()
                .filter_map(|id| snapshot.roles.iter().find(|role| role.role_id == Some(*id)))
                .filter(|r| r.exists && r.status == Some(0))
                .collect::<Vec<_>>();
            for r in &roles {
                if let Some(code) = &r.code
                    && !principal.roles.contains(code)
                {
                    principal.roles.push(code.clone());
                }
            }
            for permission in [
                "BLOG_VIEW_ALL",
                "BLOG_EDIT_ALL",
                "BLOG_DELETE_ALL",
                "BLOG_EXPORT_ALL",
            ] {
                if roles
                    .iter()
                    .any(|r| r.data_permissions.iter().any(|p| p == permission))
                {
                    principal.data_permissions.push(permission.to_owned());
                }
            }
            let granted = |code: &str| {
                roles
                    .iter()
                    .any(|role| role.authority_codes.iter().any(|c| c == code))
            };
            if !query.route_mapping.starts_with("/rooms/") && !route.allows(granted) {
                return Err(WebError::denied());
            }
            if query.bootstrap {
                principal.included_read = included_read(
                    &snapshot.routes,
                    route,
                    &query.method,
                    &query.route_mapping,
                    query.revision_id,
                    granted,
                );
            }
        } else if route.r#type != Some(0) {
            return Err(WebError::token());
        }
        if !query.ip_addr.is_empty() {
            let codes = self.codes.clone();
            self.tasks.spawn(async move {
                if let Err(error) = codes.record_visit(&query.ip_addr).await {
                    tracing::warn!(%error,"visit recording failed");
                }
            });
        }
        if query.route_mapping.starts_with("/rooms/") {
            expires = Some(claims.ok_or_else(WebError::token)?.exp * 1000);
        }
        Ok(AuthorizedRoute {
            service_host: route.service_host.clone().context("missing service host")?,
            service_port: route
                .service_port
                .and_then(|p| p.try_into().ok())
                .context("invalid service port")?,
            principal,
            authorization_expires_at: expires,
            route_pattern: route.route_pattern.clone(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn bundled_reads_require_a_matching_get_grant_on_the_same_service() {
        for (method, path, extra) in [
            ("POST", "/sys/blog/edit/ticket", "/sys/blog/edit/pull/echo"),
            ("GET", "/sys/authority/list", "/sys/service/list"),
            ("GET", "/sys/user/page/17", "/sys/role/valid/all"),
            ("POST", "/sys/blog/7/publish", "/sys/blog/7/versions/11"),
        ] {
            let mut routes: Vec<authorization::Authority> = serde_json::from_value(json!([
                {"methodType":method, "routePattern":path, "serviceHost":"base.test", "servicePort":80},
                {"methodType":"GET", "routePattern":extra, "serviceHost":"base.test", "servicePort":80, "code":"read", "type":1}
            ])).unwrap();
            assert_eq!(
                included_read(&routes, &routes[0], method, path, Some(11), |c| c == "read")
                    .as_deref(),
                Some(extra)
            );
            assert!(
                included_read(&routes, &routes[0], method, path, Some(11), |_| false).is_none()
            );
            assert!(
                included_read(&routes[..1], &routes[0], method, path, Some(11), |_| true).is_none()
            );
            if path.ends_with("/publish") {
                assert!(
                    included_read(&routes, &routes[0], method, path, Some(12), |_| true).is_none()
                );
                assert!(included_read(&routes, &routes[0], method, path, None, |_| true).is_none());
            }
            routes[1].service_port = Some(81);
            assert!(included_read(&routes, &routes[0], method, path, Some(11), |_| true).is_none());
        }
    }

    #[test]
    fn bootstrap_requires_both_get_routes_and_their_grants() {
        let mut routes: Vec<authorization::Authority> = serde_json::from_value(json!([
            {"methodType":"GET", "routePattern":"/auth/menu/nav", "code":"menu", "type":1},
            {"methodType":"GET", "routePattern":"/token/userinfo", "code":"profile", "type":1}
        ]))
        .unwrap();
        let grants = ["profile".to_string(), "menu".to_string()];
        assert!(can_bootstrap(&routes, &grants));
        assert!(!can_bootstrap(&routes, &grants[..1]));
        assert!(!can_bootstrap(&routes[..1], &grants));
        routes[0].r#type = Some(0);
        assert!(can_bootstrap(&routes, &grants[..1]));
        routes[1].method_type = Some("POST".into());
        assert!(!can_bootstrap(&routes, &grants));
    }
}
