use axum::{
    body::Body,
    http::{HeaderName, HeaderValue},
    response::Response,
};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use hyper::{HeaderMap, Method, Uri, body::Incoming, header};

use super::model::{AuthPrincipal, AuthRouteRequest, AuthorizedRoute};
use super::request::{REFRESH_TOKEN_COOKIE, cookie_value, get_ip_from_headers};
use crate::constant::UNKNOWN;
use crate::exception::ClientError;

pub(crate) const AUTHORIZATION_EXPIRES_HEADER: &str = "x-megalith-authorization-expires-at";

const REFRESH_TOKEN_PATH: &str = "/token/refresh";
pub(crate) const PRINCIPAL_HEADER: &str = "x-megalith-principal";

pub(crate) fn prepare_route_request(
    method: &Method,
    headers: &HeaderMap,
    uri: &Uri,
) -> AuthRouteRequest {
    let ip_addr = get_ip_from_headers(headers).unwrap_or_else(|| UNKNOWN.to_string());
    let mut request = AuthRouteRequest::new(method, uri.path().to_string(), ip_addr);
    // Forward typed options only, never the query string or a caller-selected permission.
    request.bootstrap = uri
        .query()
        .is_some_and(|q| q.split('&').any(|part| part == "bootstrap=true"));
    if request.bootstrap && method == Method::POST && uri.path().ends_with("/publish") {
        request.revision_id = uri.query().and_then(|q| {
            q.split('&')
                .find_map(|pair| pair.strip_prefix("revisionId="))?
                .parse()
                .ok()
        });
    }
    request
}

pub(crate) fn parse_url(
    route: &AuthorizedRoute,
    uri: &Uri,
    protocol: &str,
) -> Result<Uri, ClientError> {
    let path_and_query = uri
        .path_and_query()
        .ok_or_else(|| ClientError::Request("Invalid URI".to_string()))?;
    format!(
        "{}://{}:{}{}",
        protocol,
        route.service_host(),
        route.service_port(),
        path_and_query
    )
    .parse::<Uri>()
    .map_err(|error| ClientError::Request(format!("parse: {error}")))
}

pub(crate) fn prepare_headers(
    request_headers: &HeaderMap,
    principal: &AuthPrincipal,
    request_path: &str,
    authorization_expires_at: Option<u64>,
) -> Result<HeaderMap, ClientError> {
    let mut headers = request_headers.clone();
    remove_hop_by_hop_headers(&mut headers);
    for name in [header::HOST, header::COOKIE, header::AUTHORIZATION] {
        headers.remove(name);
    }
    headers.remove(PRINCIPAL_HEADER);
    headers.remove(AUTHORIZATION_EXPIRES_HEADER);
    if let Some(expires_at) = authorization_expires_at {
        headers.insert(AUTHORIZATION_EXPIRES_HEADER, HeaderValue::from(expires_at));
    }

    if request_path == REFRESH_TOKEN_PATH
        && let Some(refresh_token) = cookie_value(request_headers, REFRESH_TOKEN_COOKIE)
    {
        headers.insert(
            header::COOKIE,
            HeaderValue::from_str(&format!("{REFRESH_TOKEN_COOKIE}={refresh_token}")).map_err(
                |error| ClientError::Request(format!("invalid refresh cookie: {error}")),
            )?,
        );
    }

    headers.insert(
        HeaderName::from_static(PRINCIPAL_HEADER),
        principal_header_value(principal)?,
    );
    Ok(headers)
}

pub(crate) fn principal_header_value(
    principal: &AuthPrincipal,
) -> Result<HeaderValue, ClientError> {
    let json = serde_json::to_vec(principal)
        .map_err(|error| ClientError::Serialization(error.to_string()))?;
    HeaderValue::from_str(&URL_SAFE_NO_PAD.encode(json))
        .map_err(|error| ClientError::Request(error.to_string()))
}

pub(crate) fn prepare_response(response: Response<Incoming>) -> Response<Body> {
    let (mut parts, body) = response.into_parts();
    remove_hop_by_hop_headers(&mut parts.headers);
    Response::from_parts(parts, Body::new(body))
}

fn remove_hop_by_hop_headers(headers: &mut HeaderMap) {
    let nominated: Vec<HeaderName> = headers
        .get_all(header::CONNECTION)
        .iter()
        .filter_map(|value| value.to_str().ok())
        .flat_map(|value| value.split(','))
        .filter_map(|name| HeaderName::from_bytes(name.trim().as_bytes()).ok())
        .collect();
    for name in nominated {
        headers.remove(name);
    }
    for name in [
        header::CONNECTION,
        HeaderName::from_static("keep-alive"),
        header::PROXY_AUTHENTICATE,
        header::PROXY_AUTHORIZATION,
        header::TE,
        header::TRAILER,
        header::TRANSFER_ENCODING,
        header::UPGRADE,
    ] {
        headers.remove(name);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::engine::general_purpose::URL_SAFE_NO_PAD;

    fn route() -> AuthorizedRoute {
        serde_json::from_str(
            r#"{"serviceHost":"example.com","servicePort":8080,"principal":{"userId":42,"roles":["user"]}}"#,
        )
        .unwrap()
    }

    #[test]
    fn prepares_route_metadata() {
        let mut headers = HeaderMap::new();
        headers.insert("CF-Connecting-IP", "8.8.8.8".parse().unwrap());
        let uri = "/api/v1/foo".parse::<Uri>().unwrap();
        let request = prepare_route_request(&Method::GET, &headers, &uri);
        let json = serde_json::to_string(&request).unwrap();
        assert!(json.contains("8.8.8.8"));
        assert!(json.contains("/api/v1/foo"));
    }

    #[test]
    fn bootstrap_forwards_typed_options_only() {
        let publish = "/sys/blog/7/publish?bootstrap=true&revisionId=11"
            .parse()
            .unwrap();
        assert_eq!(
            prepare_route_request(&Method::POST, &HeaderMap::new(), &publish).revision_id,
            Some(11)
        );
        for (query, expected) in [
            ("id=1&bootstrap=true", true),
            ("renew=true", false),
            ("q=bootstrap=true", false),
        ] {
            let uri = format!("/sys/blog/edit/ticket?{query}").parse().unwrap();
            let request = prepare_route_request(&Method::POST, &HeaderMap::new(), &uri);
            assert_eq!(request.bootstrap, expected);
            assert_eq!(request.route_mapping, "/sys/blog/edit/ticket");
        }
    }

    #[test]
    fn refresh_forwards_only_refresh_cookie_and_trusted_principal() {
        let mut headers = HeaderMap::new();
        headers.insert(
            header::COOKIE,
            HeaderValue::from_static(
                "other=1; megalith_access_token=access; megalith_refresh_token=refresh",
            ),
        );
        headers.insert(
            header::AUTHORIZATION,
            HeaderValue::from_static("client-token"),
        );
        headers.insert(PRINCIPAL_HEADER, HeaderValue::from_static("forged"));

        let result =
            prepare_headers(&headers, route().principal(), REFRESH_TOKEN_PATH, None).unwrap();
        assert_eq!(
            result.get(header::COOKIE).unwrap(),
            "megalith_refresh_token=refresh"
        );
        assert!(!result.contains_key(header::AUTHORIZATION));
        let encoded = result.get(PRINCIPAL_HEADER).unwrap().to_str().unwrap();
        let json = String::from_utf8(URL_SAFE_NO_PAD.decode(encoded).unwrap()).unwrap();
        assert_eq!(
            json,
            r#"{"userId":42,"roles":["user"],"dataPermissions":[]}"#
        );
    }

    #[test]
    fn forwards_only_the_read_authorized_by_auth() {
        let mut headers = HeaderMap::new();
        headers.insert(PRINCIPAL_HEADER, HeaderValue::from_static("client-input"));
        let mut authorized = route();
        authorized.principal.included_read = Some("/sys/blog/edit/pull/echo".into());
        let headers = prepare_headers(
            &headers,
            authorized.principal(),
            "/sys/blog/edit/ticket",
            Some(123),
        )
        .unwrap();
        let bytes = URL_SAFE_NO_PAD
            .decode(headers[PRINCIPAL_HEADER].as_bytes())
            .unwrap();
        assert_eq!(
            serde_json::from_slice::<AuthPrincipal>(&bytes).unwrap(),
            authorized.principal
        );
    }

    #[test]
    fn strips_hop_by_hop_and_client_credentials() {
        let mut headers = HeaderMap::new();
        headers.insert(header::CONNECTION, HeaderValue::from_static("x-remove"));
        headers.insert("x-remove", HeaderValue::from_static("value"));
        headers.insert(header::COOKIE, HeaderValue::from_static("session=x"));
        headers.insert(header::AUTHORIZATION, HeaderValue::from_static("Bearer x"));

        let result = prepare_headers(&headers, route().principal(), "/blog/list", None).unwrap();
        assert!(!result.contains_key(header::CONNECTION));
        assert!(!result.contains_key("x-remove"));
        assert!(!result.contains_key(header::COOKIE));
        assert!(!result.contains_key(header::AUTHORIZATION));
    }

    #[test]
    fn removes_forged_deadlines_and_only_forwards_authorized_deadlines() {
        let mut headers = HeaderMap::new();
        headers.insert(
            AUTHORIZATION_EXPIRES_HEADER,
            HeaderValue::from_static("9999999999999"),
        );
        let stripped = prepare_headers(&headers, route().principal(), "/other", None).unwrap();
        assert!(!stripped.contains_key(AUTHORIZATION_EXPIRES_HEADER));
        let forwarded = prepare_headers(
            &headers,
            route().principal(),
            "/sys/blog/edit/ticket",
            Some(123),
        )
        .unwrap();
        assert_eq!(forwarded.get(AUTHORIZATION_EXPIRES_HEADER).unwrap(), "123");
    }

    #[test]
    fn http_and_websocket_use_the_resolved_endpoint_and_preserve_query() {
        let target: AuthorizedRoute = serde_json::from_str(
            r#"{"serviceHost":"backend.svc.test","servicePort":9100,"principal":{"userId":42,"roles":[]}}"#,
        )
        .unwrap();
        let uri = "/rooms/42?x=1".parse::<Uri>().unwrap();
        for scheme in ["http", "ws"] {
            assert_eq!(
                parse_url(&target, &uri, scheme).unwrap().to_string(),
                format!("{scheme}://backend.svc.test:9100/rooms/42?x=1")
            );
        }
    }
}
