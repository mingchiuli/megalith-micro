package wiki.chiu.micro.user.adapter.out.persistence.convertor;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.user.application.model.AuthorityExport;
import wiki.chiu.micro.user.application.model.MenuAuthorityView;
import wiki.chiu.micro.user.application.model.MenuExport;
import wiki.chiu.micro.user.application.model.MenuPreparation;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.application.model.RoleExport;
import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.Menu;
import wiki.chiu.micro.user.domain.MenuAuthority;
import wiki.chiu.micro.user.domain.Role;
import wiki.chiu.micro.user.domain.RoleDataPermission;
import wiki.chiu.micro.user.domain.RoleMenu;
import wiki.chiu.micro.user.domain.RouteService;
import wiki.chiu.micro.user.domain.UserRole;

public final class DirectoryConvertor {
    private DirectoryConvertor() {
    }

    public static RoleExport roles(ResultSet rows) throws SQLException {
        List<Role> roles = new ArrayList<>();
        List<UserRole> members = new ArrayList<>();
        List<RoleDataPermission> permissions = new ArrayList<>();
        while (rows.next()) {
            long id = rows.getLong("id");
            var created = rows.getObject("created", LocalDateTime.class);
            var updated = rows.getObject("updated", LocalDateTime.class);
            switch (rows.getString("kind")) {
                case "role" -> roles.add(new Role(id, rows.getString("name"), rows.getString("code"),
                    rows.getString("remark"), created, updated, rows.getObject("status", Integer.class)));
                case "membership" -> members.add(new UserRole(id, rows.getLong("user_id"),
                    rows.getLong("role_id"), created, updated));
                case "permission" -> permissions.add(new RoleDataPermission(id, rows.getLong("role_id"),
                    DataPermissionEnum.valueOf(rows.getString("permission_code")), created, updated));
                default -> throw new SQLException("Unexpected role export row");
            }
        }
        return new RoleExport(roles, members, permissions);
    }

    public static MenuPreparation menuPreparation(ResultSet rows) throws SQLException {
        List<MenuPreparation.Node> nodes = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        while (rows.next()) {
            var role = rows.getObject("role_id", Long.class);
            if (role == null) {
                nodes.add(new MenuPreparation.Node(rows.getLong("id"), rows.getLong("parent_id"), rows.getInt("type")));
            } else {
                ids.add(role);
                var code = rows.getString("code");
                if (code != null) {
                    codes.add(code);
                }
            }
        }
        return new MenuPreparation(nodes, ids, codes);
    }

    public static MenuExport menus(ResultSet rows) throws SQLException {
        return menus(rows, new HashMap<>());
    }

    public static Map<String, List<Menu>> navigation(ResultSet rows) throws SQLException {
        Map<Long, String> codes = new HashMap<>();
        var snapshot = menus(rows, codes);
        var menus = snapshot.menus().stream().collect(Collectors.toMap(Menu::id, Function.identity()));
        Map<String, List<Menu>> result = new HashMap<>();
        for (var link : snapshot.roleMenus()) {
            var code = codes.get(link.roleId());
            var menu = menus.get(link.menuId());
            if (code != null && menu != null) {
                result.computeIfAbsent(code, ignored -> new ArrayList<>()).add(menu);
            }
        }
        return result;
    }

    static Menu menu(ResultSet rows, LocalDateTime created, LocalDateTime updated) throws SQLException {
        return new Menu(rows.getLong("id"), rows.getLong("parent_id"), rows.getString("title"),
            rows.getString("name"), rows.getString("url"), rows.getString("component"),
            rows.getObject("type", Integer.class), rows.getString("icon"), rows.getObject("order_num", Integer.class),
            rows.getObject("status", Integer.class), created, updated);
    }

    private static MenuExport menus(ResultSet rows, Map<Long, String> codes) throws SQLException {
        List<Menu> menus = new ArrayList<>();
        List<RoleMenu> assignments = new ArrayList<>();
        while (rows.next()) {
            long id = rows.getLong("id");
            var created = rows.getObject("created", LocalDateTime.class);
            var updated = rows.getObject("updated", LocalDateTime.class);
            switch (rows.getString("kind")) {
                case "role" -> codes.put(id, rows.getString("name"));
                case "menu" -> menus.add(menu(rows, created, updated));
                case "assignment" -> assignments.add(new RoleMenu(id, rows.getLong("role_id"),
                    rows.getLong("menu_id"), created, updated));
                default -> throw new SQLException("Unexpected menu export row");
            }
        }
        return new MenuExport(menus, assignments);
    }

    public static AuthorityExport authorities(ResultSet rows) throws SQLException {
        List<RouteService> services = new ArrayList<>();
        List<Authority> authorities = new ArrayList<>();
        List<MenuAuthority> assignments = new ArrayList<>();
        while (rows.next()) {
            long id = rows.getLong("id");
            var created = rows.getObject("created", LocalDateTime.class);
            var updated = rows.getObject("updated", LocalDateTime.class);
            switch (rows.getString("kind")) {
                case "authority" -> authorities.add(new Authority(id, rows.getString("code"), rows.getString("remark"),
                    rows.getString("prototype"), rows.getString("method_type"), rows.getString("route_pattern"),
                    rows.getLong("service_id"), created, updated, rows.getObject("type", Integer.class),
                    rows.getObject("status", Integer.class)));
                case "service" -> services.add(new RouteService(id, rows.getString("name"),
                    rows.getString("host"), rows.getInt("port")));
                case "assignment" -> assignments.add(new MenuAuthority(id, rows.getLong("menu_id"),
                    rows.getLong("authority_id"), created, updated));
                default -> throw new SQLException("Unexpected authority export row");
            }
        }
        return new AuthorityExport(services, authorities, assignments);
    }

    public static List<ResolvedAuthority> routes(AuthorityExport snapshot) {
        var targets = snapshot.services().stream().collect(Collectors.toMap(RouteService::id, Function.identity()));
        return snapshot.authorities().stream().map(authority -> {
            var target = targets.get(authority.serviceId());
            if (target == null) {
                throw new IllegalStateException("Missing service for authority " + authority.id());
            }
            return new ResolvedAuthority(authority, target);
        }).toList();
    }

    public static MenuAuthorityView assignment(ResultSet row, int index) throws SQLException {
        return new MenuAuthorityView(row.getLong("id"), row.getString("code"), row.getBoolean("selected"));
    }
}
