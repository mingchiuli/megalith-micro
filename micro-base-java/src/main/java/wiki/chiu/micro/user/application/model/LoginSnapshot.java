package wiki.chiu.micro.user.application.model;

import java.util.List;
import java.util.Set;

import wiki.chiu.micro.user.domain.Menu;

/** Live credentials and session bootstrap for one login. Never cache this projection. */
public record LoginSnapshot(
    Long userId, String password, Integer status, boolean enabledRole,
    String nickname, String avatar, List<Menu> menus, Set<String> authorityCodes) {
}
