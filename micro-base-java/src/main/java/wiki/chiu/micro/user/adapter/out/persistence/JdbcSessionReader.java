package wiki.chiu.micro.user.adapter.out.persistence;

import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.common.observability.SqlRead;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.SessionConvertor;
import wiki.chiu.micro.user.application.model.AuthorizationSnapshot;
import wiki.chiu.micro.user.application.model.LoginSnapshot;
import wiki.chiu.micro.user.application.model.RoleAuthorization;
import wiki.chiu.micro.user.application.model.UserAccess;
import wiki.chiu.micro.user.application.port.out.AuthorizationReader;
import wiki.chiu.micro.user.application.port.out.SessionReader;

@Component
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class JdbcSessionReader implements SessionReader, AuthorizationReader {
    private final JdbcClient jdbc;

    public JdbcSessionReader(DataSource dataSource) {
        jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public Optional<LoginSnapshot> login(String login) {
        return SqlRead.LOGIN.measure(() -> jdbc.sql("""
            WITH accounts AS (
                SELECT id, password, status, nickname, avatar FROM m_user
                WHERE username = :login OR email = :login OR phone = :login
            ), enabled_roles AS (
                SELECT id FROM m_role WHERE status = :enabled AND code REGEXP '[^[:space:]]'
                AND id IN (SELECT role_id FROM m_user_role WHERE user_id IN (SELECT id FROM accounts))
            ), assigned AS (
                SELECT menu_id FROM m_role_menu WHERE role_id IN (SELECT id FROM enabled_roles)
            )
            SELECT 'user' AS kind, id, status, password, nickname, avatar,
                   EXISTS (SELECT 1 FROM enabled_roles) AS enabled_role, NULL AS parent_id,
                   NULL AS title, NULL AS name, NULL AS url, NULL AS component, NULL AS type,
                   NULL AS icon, NULL AS order_num, NULL AS code FROM accounts
            UNION ALL SELECT 'menu', id, status, NULL,NULL,NULL,NULL, parent_id,
                   title, name, url, component, type, icon, order_num, NULL FROM m_menu
            WHERE status = :enabled AND id IN (SELECT menu_id FROM assigned)
            UNION ALL SELECT 'grant', id, status, NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL, code
            FROM m_authority WHERE status = :enabled AND code IS NOT NULL AND id IN (
                SELECT authority_id FROM m_menu_authority WHERE menu_id IN (SELECT menu_id FROM assigned)
            )
            """)
            .param("enabled", StatusEnum.NORMAL.getCode()).param("login", login)
            .query(SessionConvertor::login));
    }

    @Override
    public UserAccess findUserAccess(Long userId) {
        return SqlRead.USER_ACCESS.measure(() -> jdbc.sql("""
            SELECT status, NULL AS role_id FROM m_user WHERE id = :id
            UNION ALL SELECT NULL, role_id FROM m_user_role WHERE user_id = :id AND role_id IS NOT NULL
            """).param("id", userId).query(rows -> {
                return SessionConvertor.access(rows, userId);
            }));
    }

    // Both cached roles and live ticket grants use exactly the same membership traversal.
    private static final String GRANTS = """
        , grants_by_menu AS (
            SELECT role_id, menu_id FROM m_role_menu
            WHERE menu_id IS NOT NULL AND role_id IN (SELECT role_id FROM membership)
        )
        SELECT 'role' AS kind, id, status, NULL AS ref, code, NULL AS method_type,
               NULL AS route_pattern, NULL AS prototype, NULL AS target_host, NULL AS target_port, NULL AS type
        FROM m_role WHERE id IN (SELECT role_id FROM membership)
        UNION ALL SELECT 'permission', role_id, NULL, NULL, permission_code, NULL,NULL,NULL,NULL,NULL,NULL
        FROM m_role_data_permission WHERE role_id IN (SELECT role_id FROM membership)
        UNION ALL SELECT 'menu', role_id, NULL, menu_id, NULL,NULL,NULL,NULL,NULL,NULL,NULL FROM grants_by_menu
        UNION ALL SELECT 'grant', menu_id, NULL, authority_id, NULL,NULL,NULL,NULL,NULL,NULL,NULL
        FROM m_menu_authority WHERE authority_id IS NOT NULL AND menu_id IN (SELECT menu_id FROM grants_by_menu)
        """;

    private static final String CODES = """
        UNION ALL SELECT 'code', id, NULL,NULL, code, NULL,NULL,NULL,NULL,NULL,NULL
        FROM m_authority WHERE status = :enabled
        """;

    @Override
    public List<RoleAuthorization> findAllRoleAuthorizations() {
        return SqlRead.ROLE_GRANTS.measure(() -> jdbc.sql("WITH membership AS (SELECT id AS role_id FROM m_role)" + GRANTS + CODES)
            .param("enabled", StatusEnum.NORMAL.getCode()).query(SessionConvertor::roles));
    }

    @Override
    public AuthorizationSnapshot authorization(Long userId) {
        return SqlRead.AUTHORIZATION.measure(() -> jdbc.sql("WITH membership AS (SELECT role_id FROM m_user_role WHERE user_id = :id)" + GRANTS + """
            UNION ALL SELECT 'user', id, status, NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL FROM m_user WHERE id = :id
            UNION ALL SELECT 'route', id, status, service_id, code, method_type, route_pattern, prototype,
                (SELECT host FROM m_service WHERE id = a.service_id),
                (SELECT port FROM m_service WHERE id = a.service_id), type
            FROM m_authority a WHERE status = :enabled
            """)
            .param("id", userId).param("enabled", StatusEnum.NORMAL.getCode())
            .query(rows -> {
                return SessionConvertor.authorization(rows, userId);
            }));
    }
}
