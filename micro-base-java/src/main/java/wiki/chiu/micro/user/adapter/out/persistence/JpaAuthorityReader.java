package wiki.chiu.micro.user.adapter.out.persistence;

import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.common.observability.SqlRead;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.DirectoryConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.repository.AuthorityRepository;
import wiki.chiu.micro.user.application.model.AuthorityExport;
import wiki.chiu.micro.user.application.model.MenuAuthorityView;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.application.port.out.AuthorityReader;
import wiki.chiu.micro.user.domain.Authority;

@Component
public class JpaAuthorityReader implements AuthorityReader {

    private final AuthorityRepository authorities;
    private final JdbcClient jdbc;

    public JpaAuthorityReader(AuthorityRepository authorities, DataSource dataSource) {
        this.authorities = authorities;
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public List<Authority> findAll() {
        return UserPersistenceConvertor.toAuthorities(authorities.findAll());
    }

    @Override
    public Optional<Authority> findById(Long id) {
        return authorities.findById(id).map(UserPersistenceConvertor::toDomain);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ResolvedAuthority> findRoutesByStatus(Integer status) {
        return DirectoryConvertor.routes(snapshot(status, false));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuthorityExport export() {
        return snapshot(null, true);
    }

    @Override
    public AuthorityExport listWithServices() {
        return SqlRead.AUTHORITIES.measure(() -> snapshot(null, false));
    }

    private AuthorityExport snapshot(Integer status, boolean assignments) {
        return jdbc.sql("""
            SELECT 'authority' AS kind, id, code, remark, prototype, method_type, route_pattern, service_id,
                   created, updated, type, status, NULL AS name, NULL AS host, NULL AS port,
                   NULL AS menu_id, NULL AS authority_id
            FROM m_authority WHERE :status IS NULL OR status = :status
            UNION ALL SELECT 'service', id, NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,
                   name, host, port, NULL,NULL FROM m_service
            UNION ALL SELECT 'assignment', id, NULL,NULL,NULL,NULL,NULL,NULL, created, updated,
                   NULL,NULL,NULL,NULL,NULL, menu_id, authority_id FROM m_menu_authority WHERE :assignments
            """).param("status", status).param("assignments", assignments).query(DirectoryConvertor::authorities);
    }

    @Override
    public List<MenuAuthorityView> assignments(Long menuId, Integer status, Integer type) {
        return jdbc.sql("""
            SELECT id, code, EXISTS (
                SELECT 1 FROM m_menu_authority WHERE menu_id = :menuId AND authority_id = a.id
            ) AS selected FROM m_authority a WHERE status = :status AND type = :type
            """).param("menuId", menuId).param("status", status).param("type", type)
            .query(DirectoryConvertor::assignment).list();
    }
}
