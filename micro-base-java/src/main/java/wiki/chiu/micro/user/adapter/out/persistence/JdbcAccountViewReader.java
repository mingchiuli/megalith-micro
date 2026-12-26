package wiki.chiu.micro.user.adapter.out.persistence;

import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.common.observability.SqlRead;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.AccountViewConvertor;
import wiki.chiu.micro.user.application.model.RoleView;
import wiki.chiu.micro.user.application.model.UserListing;
import wiki.chiu.micro.user.application.model.UserPreparation;
import wiki.chiu.micro.user.application.model.UserView;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;

/** Page the parent rows first. Memberships must never change the page size or total. */
@Component
public class JdbcAccountViewReader implements AccountViewReader {
    private static final String USERS = """
        WITH items AS (
            SELECT id, username, nickname, avatar, email, phone, status, created, updated, last_login
            FROM m_user WHERE :id IS NULL OR id = :id ORDER BY created, id LIMIT :size OFFSET :offset
        )
        SELECT 'user' AS kind, id, username, nickname, avatar, email, phone, status, created, updated, last_login,
               NULL AS role_code, NULL AS role_name FROM items
        UNION ALL
        SELECT 'role', user_id, NULL,NULL,NULL,NULL,NULL,NULL,NULL, updated, NULL,
               (SELECT code FROM m_role WHERE id = ur.role_id AND (:id IS NULL OR status = :enabled)), NULL
        FROM m_user_role ur WHERE user_id IN (SELECT id FROM items)
        UNION ALL
        SELECT 'option', id, NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL, code, name
        FROM m_role WHERE :options AND status = :enabled
        UNION ALL
        SELECT 'total', COUNT(*), NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL FROM m_user WHERE :id IS NULL
        ORDER BY created, id
        """;

    private static final String ROLES = """
        WITH items AS (
            SELECT id, name, code, remark, status, created, updated FROM m_role
            WHERE :id IS NULL OR id = :id ORDER BY created, id LIMIT :size OFFSET :offset
        )
        SELECT 'role' AS kind, id, name, code, remark, status, created, updated, NULL AS permission_code FROM items
        UNION ALL
        SELECT 'permission', role_id, NULL,NULL,NULL,NULL,NULL, updated, permission_code
        FROM m_role_data_permission WHERE role_id IN (SELECT id FROM items)
        UNION ALL
        SELECT 'menu', role_id, NULL,NULL,NULL,NULL,NULL, MAX(updated), NULL
        FROM m_role_menu WHERE :id IS NULL AND role_id IN (SELECT id FROM items) GROUP BY role_id
        UNION ALL
        SELECT 'total', COUNT(*), NULL,NULL,NULL,NULL,NULL,NULL,NULL FROM m_role WHERE :id IS NULL
        ORDER BY created, id
        """;

    private final JdbcClient jdbc;

    public JdbcAccountViewReader(DataSource dataSource) {
        jdbc = JdbcClient.create(dataSource);
    }

    private JdbcClient.StatementSpec select(String sql, Long id, int page, int size) {
        if (page < 1 || size < 1) {
            throw new IllegalArgumentException("Invalid page or size");
        }
        return jdbc.sql(sql).param("id", id).param("size", size).param("offset", (page - 1L) * size);
    }

    private UserListing users(Long id, int page, int size, boolean options) {
        return SqlRead.USERS.measure(() -> select(USERS, id, page, size).param("options", options).param("enabled", StatusEnum.NORMAL.getCode())
            .query(rows -> {
                return AccountViewConvertor.users(rows, page, size, id == null);
            }));
    }

    private Page<RoleView> roles(Long id, int page, int size) {
        return SqlRead.ROLES.measure(() -> select(ROLES, id, page, size).query(rows -> {
            return AccountViewConvertor.roles(rows, page, size, id == null);
        }));
    }

    @Override
    public UserPreparation prepareUser(Long id, String registrationName, List<String> roles) {
        return jdbc.sql("""
            SELECT id, status, password_locked_until, updated, NULL AS role_id
            FROM m_user WHERE id = :id OR username = :registrationName
            UNION ALL SELECT NULL, NULL, NULL, NULL, id FROM m_role WHERE code IN (:roles)
            """).param("id", id).param("registrationName", registrationName).param("roles", roles)
            .query(AccountViewConvertor::preparation);
    }

    @Override
    public UserListing usersWithRoles(int page, int size) {
        return users(null, page, size, true);
    }

    @Override
    public Page<UserView> users(int page, int size) {
        return users(null, page, size, false).users();
    }

    @Override
    public Optional<UserView> user(Long id) {
        return users(id, 1, 1, false).users().content().stream().findFirst();
    }

    @Override
    public Page<RoleView> roles(int page, int size) {
        return roles(null, page, size);
    }

    @Override
    public Optional<RoleView> role(Long id) {
        return roles(id, 1, 1).content().stream().findFirst();
    }
}
