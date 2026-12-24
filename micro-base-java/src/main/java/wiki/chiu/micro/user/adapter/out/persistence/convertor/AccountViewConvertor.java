package wiki.chiu.micro.user.adapter.out.persistence.convertor;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.user.application.model.Page;
import wiki.chiu.micro.user.application.model.RoleView;
import wiki.chiu.micro.user.application.model.UserListing;
import wiki.chiu.micro.user.application.model.UserPreparation;
import wiki.chiu.micro.user.application.model.UserView;
import wiki.chiu.micro.user.domain.Role;
import wiki.chiu.micro.user.domain.User;

public final class AccountViewConvertor {
    private AccountViewConvertor() {
    }

    public static UserPreparation preparation(ResultSet rows) throws SQLException {
        Long id = null;
        Integer status = null;
        LocalDateTime lockedUntil = null;
        LocalDateTime updated = null;
        List<Long> roles = new ArrayList<>();
        while (rows.next()) {
            Long role = rows.getObject("role_id", Long.class);
            if (role != null) {
                roles.add(role);
            } else {
                if (id != null) {
                    throw new SQLException("Ambiguous account");
                }
                id = rows.getLong("id");
                status = rows.getObject("status", Integer.class);
                lockedUntil = rows.getObject("password_locked_until", LocalDateTime.class);
                updated = rows.getObject("updated", LocalDateTime.class);
            }
        }
        return new UserPreparation(id, status, lockedUntil, updated, List.copyOf(roles));
    }

    public static UserListing users(ResultSet rows, int page, int size, boolean list) throws SQLException {
        List<User> users = new ArrayList<>();
        List<UserListing.RoleOption> options = new ArrayList<>();
        Map<Long, Set<String>> codes = new HashMap<>();
        Map<Long, LocalDateTime> updates = new HashMap<>();
        long total = 0;
        while (rows.next()) {
            long id = rows.getLong("id");
            recordUpdate(rows, id, updates);
            switch (rows.getString("kind")) {
                case "total" -> total = id;
                case "option" -> options.add(new UserListing.RoleOption(
                    rows.getString("role_code"), rows.getString("role_name")));
                case "user" -> users.add(new User(id, rows.getString("username"), rows.getString("nickname"),
                    rows.getString("avatar"), rows.getString("email"), rows.getString("phone"), null,
                    rows.getObject("status", Integer.class), null, rows.getObject("created", LocalDateTime.class),
                    rows.getObject("updated", LocalDateTime.class), rows.getObject("last_login", LocalDateTime.class)));
                case "role" -> {
                    String code = rows.getString("role_code");
                    if (code != null) {
                        codes.computeIfAbsent(id, ignored -> new TreeSet<>()).add(code);
                    }
                }
                default -> throw new SQLException("Unexpected user projection");
            }
        }
        var views = users.stream().map(user -> new UserView(list ? user.withUpdated(updates.get(user.id())) : user,
            List.copyOf(codes.getOrDefault(user.id(), Set.of())))).toList();
        return new UserListing(page(views, list ? total : views.size(), page, size), List.copyOf(options));
    }

    public static Page<RoleView> roles(ResultSet rows, int page, int size, boolean list) throws SQLException {
        List<Role> roles = new ArrayList<>();
        Map<Long, Set<DataPermissionEnum>> permissions = new HashMap<>();
        Map<Long, LocalDateTime> updates = new HashMap<>();
        long total = 0;
        while (rows.next()) {
            long id = rows.getLong("id");
            recordUpdate(rows, id, updates);
            switch (rows.getString("kind")) {
                case "total" -> total = id;
                case "role" -> roles.add(new Role(id, rows.getString("name"), rows.getString("code"),
                    rows.getString("remark"), rows.getObject("created", LocalDateTime.class),
                    rows.getObject("updated", LocalDateTime.class), rows.getObject("status", Integer.class)));
                case "permission" -> permissions.computeIfAbsent(id, ignored -> new TreeSet<>())
                    .add(DataPermissionEnum.valueOf(rows.getString("permission_code")));
                case "menu" -> { /* Only the change timestamp is needed. */ }
                default -> throw new SQLException("Unexpected role projection");
            }
        }
        var views = roles.stream().map(role -> new RoleView(list ? role.withUpdated(updates.get(role.id())) : role,
            List.copyOf(permissions.getOrDefault(role.id(), Set.of())))).toList();
        return page(views, list ? total : views.size(), page, size);
    }

    private static void recordUpdate(ResultSet row, long id, Map<Long, LocalDateTime> updates) throws SQLException {
        var updated = row.getObject("updated", LocalDateTime.class);
        if (updated != null) {
            updates.merge(id, updated, (a, b) -> a.isAfter(b) ? a : b);
        }
    }

    private static <T> Page<T> page(List<T> content, long total, int page, int size) {
        int pages = Math.toIntExact(Math.ceilDiv(total, size));
        return new Page<>(content, total, page - 1, size, page == 1, page >= pages, content.isEmpty(), pages);
    }
}
