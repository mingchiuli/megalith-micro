package wiki.chiu.micro.user.adapter.out.persistence;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.DirectoryConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.repository.MenuRepository;
import wiki.chiu.micro.user.application.model.MenuExport;
import wiki.chiu.micro.user.application.model.MenuPreparation;
import wiki.chiu.micro.user.application.port.out.MenuReader;
import wiki.chiu.micro.user.domain.Menu;

@Component
public class JpaMenuReader implements MenuReader {

    private final MenuRepository menus;

    private final JdbcClient jdbc;

    public JpaMenuReader(MenuRepository menus, DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.menus = menus;
    }

    @Override
    public Optional<Menu> findById(Long id) {
        return menus.findById(id).map(UserPersistenceConvertor::toDomain);
    }

    @Override
    public List<Menu> findAll() {
        return UserPersistenceConvertor.toMenus(menus.findAll());
    }

    @Override
    public List<Menu> findAllByOrderByOrderNumDesc() {
        return UserPersistenceConvertor.toMenus(menus.findAllByOrderByOrderNumDesc());
    }

    @Override
    public MenuExport export() {
        return menuSnapshot(null);
    }

    @Override
    public MenuExport assignments(Long roleId) {
        return menuSnapshot(roleId);
    }

    private static final String MENU_ROWS = """
            SELECT 'menu' AS kind, id, parent_id, title, name, url, component, type, icon, order_num,
                   status, created, updated, NULL AS role_id, NULL AS menu_id FROM m_menu
            UNION ALL SELECT 'assignment', id, NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,
                   created, updated, role_id, menu_id FROM m_role_menu
            """;

    private MenuExport menuSnapshot(Long roleId) {
        return jdbc.sql(MENU_ROWS + "WHERE :role IS NULL OR role_id = :role")
            .param("role", roleId).query(DirectoryConvertor::menus);
    }

    @Override
    public Map<String, List<Menu>> navigationByRole() {
        return jdbc.sql(MENU_ROWS + """
            UNION ALL SELECT 'role', id, NULL,NULL,code,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL
            FROM m_role WHERE status = :enabled AND code IS NOT NULL
            """).param("enabled", StatusEnum.NORMAL.getCode()).query(DirectoryConvertor::navigation);
    }

    @Override
    public MenuPreparation prepare() {
        return jdbc.sql("""
            SELECT id, parent_id, type, NULL AS role_id, NULL AS code FROM m_menu
            UNION ALL SELECT NULL, NULL, NULL, id, code FROM m_role
            """).query(DirectoryConvertor::menuPreparation);
    }
}
