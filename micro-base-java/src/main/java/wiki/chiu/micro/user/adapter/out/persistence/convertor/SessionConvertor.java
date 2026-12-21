package wiki.chiu.micro.user.adapter.out.persistence.convertor;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.user.application.model.AuthorizationSnapshot;
import wiki.chiu.micro.user.application.model.LoginSnapshot;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.application.model.RoleAuthorization;
import wiki.chiu.micro.user.application.model.UserAccess;
import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.Menu;
import wiki.chiu.micro.user.domain.RouteService;

public final class SessionConvertor {
    private SessionConvertor() {
    }

    public static Optional<LoginSnapshot> login(ResultSet rows) throws SQLException {
        Long id = null;
        String password = null;
        Integer status = null;
        boolean enabledRole = false;
        String nickname = null;
        String avatar = null;
        List<Menu> menus = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        while (rows.next()) {
            switch (rows.getString("kind")) {
                case "user" -> {
                    if (id != null) {
                        throw new SQLException("Ambiguous login");
                    }
                    id = rows.getLong("id");
                    password = rows.getString("password");
                    status = rows.getObject("status", Integer.class);
                    enabledRole = rows.getBoolean("enabled_role");
                    nickname = rows.getString("nickname");
                    avatar = rows.getString("avatar");
                }
                case "menu" -> menus.add(DirectoryConvertor.menu(rows, null, null));
                case "grant" -> codes.add(rows.getString("code"));
                default -> throw new SQLException("Unexpected login row");
            }
        }
        return id == null ? Optional.empty() : Optional.of(new LoginSnapshot(id, password, status,
            enabledRole, nickname, avatar, List.copyOf(menus), Set.copyOf(codes)));
    }

    private record RoleState(String code, Integer status) {
    }

    public static UserAccess access(ResultSet rows, Long userId) throws SQLException {
        boolean exists = false;
        Integer status = null;
        Set<Long> ids = new LinkedHashSet<>();
        while (rows.next()) {
            var role = rows.getObject("role_id", Long.class);
            if (role == null) {
                exists = true;
                status = rows.getObject("status", Integer.class);
            } else {
                ids.add(role);
            }
        }
        return exists ? new UserAccess(userId, true, status, List.copyOf(ids)) : UserAccess.missing(userId);
    }

    public static List<RoleAuthorization> roles(ResultSet rows) throws SQLException {
        return authorization(rows, null).roles();
    }

    public static AuthorizationSnapshot authorization(ResultSet rows, Long userId) throws SQLException {
        boolean exists = false;
        Integer status = null;
        Map<Long, RoleState> roles = new LinkedHashMap<>();
        Map<Long, Set<Long>> menus = new HashMap<>();
        Map<Long, Set<Long>> grants = new HashMap<>();
        Map<Long, Set<DataPermissionEnum>> permissions = new HashMap<>();
        Map<Long, ResolvedAuthority> routes = new LinkedHashMap<>();
        Map<Long, String> enabled = new HashMap<>();
        while (rows.next()) {
            long id = rows.getLong("id");
            switch (rows.getString("kind")) {
                case "user" -> {
                    exists = true;
                    status = rows.getObject("status", Integer.class);
                }
                case "role" -> roles.put(id, new RoleState(rows.getString("code"), rows.getObject("status", Integer.class)));
                case "menu" -> menus.computeIfAbsent(id, ignored -> new HashSet<>()).add(rows.getLong("ref"));
                case "grant" -> grants.computeIfAbsent(id, ignored -> new HashSet<>()).add(rows.getLong("ref"));
                case "permission" -> permissions.computeIfAbsent(id, ignored -> new HashSet<>())
                    .add(DataPermissionEnum.valueOf(rows.getString("code")));
                case "code" -> enabled.put(id, rows.getString("code"));
                case "route" -> {
                    var route = route(rows);
                    routes.put(id, route);
                    enabled.put(id, route.authority().code());
                }
                default -> throw new SQLException("Unexpected authorization row");
            }
        }
        var access = new UserAccess(userId, exists, status, List.copyOf(roles.keySet()));
        var resolved = roles.entrySet().stream().map(entry -> {
            Long id = entry.getKey();
            var codes = menus.getOrDefault(id, Set.of()).stream()
                .flatMap(menu -> grants.getOrDefault(menu, Set.of()).stream())
                .map(enabled::get).filter(Objects::nonNull)
                .collect(Collectors.toSet());
            return new RoleAuthorization(id, true, entry.getValue().code(), entry.getValue().status(), codes,
                permissions.getOrDefault(id, Set.of()).stream().sorted().toList());
        }).toList();
        return new AuthorizationSnapshot(access, resolved, List.copyOf(routes.values()));
    }

    private static ResolvedAuthority route(ResultSet row) throws SQLException {
        if (row.getString("target_host") == null || row.getObject("target_port") == null) {
            throw new SQLException("Missing service for authority " + row.getLong("id"));
        }
        var target = new RouteService(row.getLong("ref"), null, row.getString("target_host"), row.getInt("target_port"));
        var authority = new Authority(row.getLong("id"), row.getString("code"), null, row.getString("prototype"),
            row.getString("method_type"), row.getString("route_pattern"), target.id(), null, null,
            row.getObject("type", Integer.class), row.getInt("status"));
        return new ResolvedAuthority(authority, target);
    }
}
