package wiki.chiu.micro.user.application.model;

import java.util.List;

import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.MenuAuthority;
import wiki.chiu.micro.user.domain.RouteService;

/**
 * The rows the authority export delivers: the authorities with their menu bindings.
 */
public record AuthorityExport(
    List<RouteService> services, List<Authority> authorities, List<MenuAuthority> menuAuthorities) {
}
