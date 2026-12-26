package wiki.chiu.micro.user.adapter.in.http;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.page.PageAdapter;
import wiki.chiu.micro.common.web.convertor.PageConvertor;
import wiki.chiu.micro.user.adapter.in.http.contract.AuthorityRpcVo;
import wiki.chiu.micro.user.adapter.in.http.contract.AuthorizationSnapshotRpcVo;
import wiki.chiu.micro.user.adapter.in.http.contract.LoginSnapshotRpcVo;
import wiki.chiu.micro.user.adapter.in.http.contract.MenuRpcVo;
import wiki.chiu.micro.user.adapter.in.http.contract.RoleAuthorizationRpcVo;
import wiki.chiu.micro.user.adapter.in.http.contract.UserAccessRpcVo;
import wiki.chiu.micro.user.adapter.in.http.contract.UserEntityRpcVo;
import wiki.chiu.micro.user.application.model.AuthorityExport;
import wiki.chiu.micro.user.application.model.AuthorizationSnapshot;
import wiki.chiu.micro.user.application.model.LoginSnapshot;
import wiki.chiu.micro.user.application.model.MenuAuthorityView;
import wiki.chiu.micro.user.application.model.MenuNode;
import wiki.chiu.micro.user.application.model.MenuSelection;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.application.model.RoleAuthorization;
import wiki.chiu.micro.user.application.model.RoleView;
import wiki.chiu.micro.user.application.model.UserAccess;
import wiki.chiu.micro.user.application.model.UserListing;
import wiki.chiu.micro.user.application.model.UserView;
import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.Menu;
import wiki.chiu.micro.user.domain.Role;
import wiki.chiu.micro.user.domain.RouteService;
import wiki.chiu.micro.user.domain.User;

/**
 * Renders the user use-case results as the HTTP bodies and published RPC payloads callers expect.
 */
public final class UserViewConvertor {

    private UserViewConvertor() {
    }

    public static UserListingVo toVo(UserListing listing) {
        return new UserListingVo(toUserVos(listing.users()), listing.roles());
    }

    public static AuthorityListingVo toVo(AuthorityExport listing) {
        var services = listing.services().stream().sorted(Comparator.comparing(RouteService::name)).toList();
        return new AuthorityListingVo(toAuthorityVos(listing.authorities()), toServiceVos(services));
    }

    public static List<RouteServiceVo> toServiceVos(List<RouteService> services) {
        return services.stream()
            .map(s -> new RouteServiceVo(s.id(), s.name(), s.host(), s.port()))
            .toList();
    }

    public static AuthorityVo toVo(Authority authority) {
        return AuthorityVo.builder()
            .id(authority.id())
            .code(authority.code())
            .protocol(authority.protocol())
            .methodType(authority.methodType())
            .serviceId(authority.serviceId())
            .routePattern(authority.routePattern())
            .created(authority.created())
            .updated(authority.updated())
            .type(authority.type())
            .status(authority.status())
            .remark(authority.remark())
            .build();
    }

    public static List<AuthorityVo> toAuthorityVos(List<Authority> authorities) {
        return authorities.stream().map(UserViewConvertor::toVo).toList();
    }

    public static MenuEntityVo toVo(Menu menu) {
        return MenuEntityVo.builder()
            .id(menu.id())
            .url(menu.url())
            .title(menu.title())
            .type(menu.type())
            .name(menu.name())
            .component(menu.component())
            .orderNum(menu.orderNum())
            .parentId(menu.parentId())
            .icon(menu.icon())
            .status(menu.status())
            .build();
    }

    public static MenuDisplayVo toVo(MenuNode node) {
        return MenuDisplayVo.builder()
            .id(node.menu().id())
            .parentId(node.menu().parentId())
            .icon(node.menu().icon())
            .url(node.menu().url())
            .updated(node.menu().updated())
            .created(node.menu().created())
            .title(node.menu().title())
            .name(node.menu().name())
            .component(node.menu().component())
            .type(node.menu().type())
            .orderNum(node.menu().orderNum())
            .status(node.menu().status())
            .children(node.children().stream().map(UserViewConvertor::toVo).toList())
            .build();
    }

    public static List<MenuDisplayVo> toMenuDisplayVos(List<MenuNode> nodes) {
        return nodes.stream().map(UserViewConvertor::toVo).toList();
    }

    public static RoleEntityVo toVo(RoleView view) {
        return RoleEntityVo.builder()
            .id(view.role().id())
            .name(view.role().name())
            .code(view.role().code())
            .remark(view.role().remark())
            .created(view.role().created())
            .updated(view.role().updated())
            .status(view.role().status())
            .dataPermissions(view.dataPermissions())
            .build();
    }

    public static List<RoleEntityVo> toRoleVos(List<Role> roles) {
        return roles.stream()
            .map(role -> new RoleView(role, List.of()))
            .map(UserViewConvertor::toVo)
            .toList();
    }

    public static PageAdapter<RoleEntityVo> toRoleVos(Page<RoleView> page) {
        return PageConvertor.of(page, page.content().stream().map(UserViewConvertor::toVo).toList());
    }

    public static RoleMenuVo toVo(MenuSelection selection) {
        return RoleMenuVo.builder()
            .menuId(selection.menuId())
            .title(selection.title())
            .check(selection.selected())
            .children(selection.children().stream().map(UserViewConvertor::toVo).toList())
            .build();
    }

    public static List<RoleMenuVo> toRoleMenuVos(List<MenuSelection> selections) {
        return selections.stream().map(UserViewConvertor::toVo).toList();
    }

    public static MenuAuthorityVo toVo(MenuAuthorityView view) {
        return MenuAuthorityVo.builder()
            .authorityId(view.authorityId())
            .code(view.code())
            .check(view.selected())
            .build();
    }

    public static List<MenuAuthorityVo> toMenuAuthorityVos(List<MenuAuthorityView> views) {
        return views.stream().map(UserViewConvertor::toVo).toList();
    }

    public static UserEntityVo toVo(UserView view) {
        User user = view.user();
        return UserEntityVo.builder()
            .id(user.id())
            .username(user.username())
            .nickname(user.nickname())
            .avatar(user.avatar())
            .email(user.email())
            .phone(user.phone())
            .status(user.status())
            .created(user.created())
            .updated(user.updated())
            .lastLogin(user.lastLogin())
            .roles(view.roles())
            .build();
    }

    public static PageAdapter<UserEntityVo> toUserVos(Page<UserView> page) {
        return PageConvertor.of(page, page.content().stream().map(UserViewConvertor::toVo).toList());
    }

    public static AuthorizationSnapshotRpcVo toRpc(AuthorizationSnapshot snapshot) {
        return new AuthorizationSnapshotRpcVo(
            toRpc(snapshot.access()), toRpcs(snapshot.roles()), toAuthorityRpcs(snapshot.routes()));
    }

    public static LoginSnapshotRpcVo toRpc(LoginSnapshot snapshot) {
        return new LoginSnapshotRpcVo(snapshot.userId(), snapshot.password(), snapshot.status(), snapshot.enabledRole(),
            snapshot.nickname(), snapshot.avatar(), toMenuRpcs(snapshot.menus()), snapshot.authorityCodes());
    }

    public static UserAccessRpcVo toRpc(UserAccess access) {
        return new UserAccessRpcVo(
            access.userId(), access.exists(), access.status(), access.roleIds());
    }

    public static RoleAuthorizationRpcVo toRpc(RoleAuthorization authorization) {
        return new RoleAuthorizationRpcVo(
            authorization.roleId(),
            authorization.exists(),
            authorization.code(),
            authorization.status(),
            authorization.authorityCodes(),
            authorization.dataPermissions());
    }

    public static List<RoleAuthorizationRpcVo> toRpcs(List<RoleAuthorization> authorizations) {
        return authorizations.stream().map(UserViewConvertor::toRpc).toList();
    }

    public static AuthorityRpcVo toRpc(ResolvedAuthority route) {
        Authority authority = route.authority();
        return AuthorityRpcVo.builder()
            .id(authority.id())
            .code(authority.code())
            .protocol(authority.protocol())
            .methodType(authority.methodType())
            .serviceHost(route.service().host())
            .servicePort(route.service().port())
            .routePattern(authority.routePattern())
            .type(authority.type())
            .status(authority.status())
            .remark(authority.remark())
            .build();
    }

    public static List<AuthorityRpcVo> toAuthorityRpcs(List<ResolvedAuthority> authorities) {
        return authorities.stream().map(UserViewConvertor::toRpc).toList();
    }

    public static UserEntityRpcVo toRpc(User user) {
        return UserEntityRpcVo.builder()
            .id(user.id())
            .username(user.username())
            .nickname(user.nickname())
            .avatar(user.avatar())
            .email(user.email())
            .phone(user.phone())
            .password(user.password())
            .status(user.status())
            .created(user.created())
            .updated(user.updated())
            .lastLogin(user.lastLogin())
            .build();
    }

    public static MenuRpcVo toRpc(Menu menu) {
        return MenuRpcVo.builder()
            .id(menu.id())
            .parentId(menu.parentId())
            .icon(menu.icon())
            .url(menu.url())
            .title(menu.title())
            .name(menu.name())
            .component(menu.component())
            .type(menu.type())
            .orderNum(menu.orderNum())
            .status(menu.status())
            .build();
    }

    public static Map<String, List<MenuRpcVo>> toNavigation(Map<String, List<Menu>> navigation) {
        return navigation.entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, entry -> toMenuRpcs(entry.getValue())));
    }

    private static List<MenuRpcVo> toMenuRpcs(List<Menu> menus) {
        return menus.stream().map(UserViewConvertor::toRpc).toList();
    }
}
