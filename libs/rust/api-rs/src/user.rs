use serde::{Deserialize, Serialize};

pub const USER_LOGGED_IN_EXCHANGE: &str = "user.logged.in.fanout.exchange";

#[derive(Deserialize, Serialize, Clone, Copy)]
#[serde(rename_all = "UPPERCASE")]
pub enum LoginType {
    Password,
    Email,
    Sms,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UserLoggedInMessage {
    pub event_id: String,
    pub user_id: i64,
    pub login_type: LoginType,
    pub occurred_at: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LoginSnapshot {
    pub user_id: i64,
    pub password: Option<String>,
    pub status: Option<i32>,
    pub enabled_role: bool,
    pub nickname: Option<String>,
    pub avatar: Option<String>,
    // Older Base instances return credentials only during a rolling deployment.
    #[serde(default)]
    pub menus: Vec<MenuRpcVo>,
    #[serde(default)]
    pub authority_codes: Vec<String>,
}

#[derive(Deserialize)]
pub struct AuthorizationSnapshot {
    pub access: UserAccessRpcVo,
    pub roles: Vec<RoleAuthorizationRpcVo>,
    pub routes: Vec<AuthorityRpcVo>,
}

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct AuthorityRpcVo {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub id: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub remark: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub protocol: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub method_type: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub route_pattern: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub service_host: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub service_port: Option<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub r#type: Option<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status: Option<i32>,
}

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct MenuRpcVo {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub id: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub parent_id: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub component: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub r#type: Option<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub icon: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub order_num: Option<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status: Option<i32>,
}

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RoleAuthorizationRpcVo {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub role_id: Option<i64>,
    pub exists: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status: Option<i32>,
    #[serde(default, deserialize_with = "crate::null_default")]
    pub authority_codes: Vec<String>,
    #[serde(default, deserialize_with = "crate::null_default")]
    pub data_permissions: Vec<String>,
}

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct UserAccessRpcVo {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub user_id: Option<i64>,
    pub exists: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status: Option<i32>,
    #[serde(default, deserialize_with = "crate::null_default")]
    pub role_ids: Vec<i64>,
}

#[derive(Deserialize)]
pub struct UserEntityRpcVo {
    pub id: Option<i64>,
    pub nickname: Option<String>,
    pub avatar: Option<String>,
    pub status: Option<i32>,
}
