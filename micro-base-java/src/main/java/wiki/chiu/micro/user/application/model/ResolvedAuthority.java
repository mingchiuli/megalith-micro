package wiki.chiu.micro.user.application.model;

import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.RouteService;

/** 权限与目标服务的一致路由快照。 */
public record ResolvedAuthority(Authority authority, RouteService service) {
}
