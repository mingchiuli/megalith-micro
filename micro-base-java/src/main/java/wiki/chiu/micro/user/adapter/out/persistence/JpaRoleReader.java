package wiki.chiu.micro.user.adapter.out.persistence;

import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.user.adapter.out.persistence.convertor.DirectoryConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RoleRepository;
import wiki.chiu.micro.user.application.model.RoleExport;
import wiki.chiu.micro.user.application.port.out.RoleReader;
import wiki.chiu.micro.user.domain.Role;

@Component
public class JpaRoleReader implements RoleReader {

    private final RoleRepository roles;

    private final JdbcClient jdbc;

    public JpaRoleReader(RoleRepository roles, DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.roles = roles;
    }

    @Override
    public Optional<Role> findById(Long id) {
        return roles.findById(id).map(UserPersistenceConvertor::toDomain);
    }

    @Override
    public List<Role> findAll() {
        return UserPersistenceConvertor.toRoles(roles.findAll());
    }

    @Override
    public List<Role> findAllById(Iterable<Long> ids) {
        return UserPersistenceConvertor.toRoles(roles.findAllById(ids));
    }

    @Override
    public List<Role> findByCodeIn(List<String> codes) {
        return UserPersistenceConvertor.toRoles(roles.findByCodeIn(codes));
    }

    @Override
    public List<Role> findByStatus(Integer status) {
        return UserPersistenceConvertor.toRoles(roles.findByStatus(status));
    }

    @Override
    public RoleExport export() {
        return jdbc.sql("""
            SELECT 'role' AS kind, id, name, code, remark, status, created, updated,
                   NULL AS user_id, NULL AS role_id, NULL AS permission_code FROM m_role
            UNION ALL SELECT 'membership', id, NULL,NULL,NULL,NULL, created, updated,
                   user_id, role_id, NULL FROM m_user_role
            UNION ALL SELECT 'permission', id, NULL,NULL,NULL,NULL, created, updated,
                   NULL, role_id, permission_code FROM m_role_data_permission
            """).query(DirectoryConvertor::roles);
    }
}
