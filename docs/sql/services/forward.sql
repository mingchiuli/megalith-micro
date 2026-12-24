-- MariaDB, writers stopped, after base/forward.sql. Set @service_admin_role to one
-- authorized role code in this session. Run without --force; DDL implicitly commits.
CREATE TEMPORARY TABLE service_map (
    name VARCHAR(100) PRIMARY KEY, old_host VARCHAR(255), host VARCHAR(255), port INT
);
INSERT INTO service_map VALUES
    ('micro-base',    'micro-base',    'base.svc.chiu.wiki',    8082),
    ('micro-auth',    'micro-auth',    'auth.svc.chiu.wiki',    8081),
    ('micro-exhibit', 'micro-exhibit', 'exhibit.svc.chiu.wiki', 8083),
    ('micro-search',  'micro-search',  'search.svc.chiu.wiki',  8085),
    ('micro-sync-rs', 'micro-sync-rs', 'sync.svc.chiu.wiki',    8089);

SET @admin_id = (SELECT id FROM m_role WHERE code = @service_admin_role AND status = 0);
SET @authority_menu = (SELECT id FROM m_menu WHERE name = 'system-authorities');
SELECT a.id AS unmapped_route FROM m_authority a WHERE NOT EXISTS (
    SELECT 1 FROM service_map s WHERE BINARY a.service_host IN (s.old_host, s.host) AND a.service_port = s.port
);
DELIMITER //
BEGIN NOT ATOMIC
    IF @admin_id IS NULL OR @authority_menu IS NULL OR NOT EXISTS (
        SELECT 1 FROM m_role_menu WHERE role_id = @admin_id AND menu_id = @authority_menu
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Choose an enabled service admin with authority management';
    END IF;
    IF EXISTS (SELECT 1 FROM m_authority a WHERE NOT EXISTS (
        SELECT 1 FROM service_map s WHERE BINARY a.service_host IN (s.old_host, s.host) AND a.service_port = s.port
    )) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Unmapped routes: check base cutover and service_map';
    END IF;
    IF EXISTS (SELECT 1 FROM m_menu WHERE name = 'system-services' OR name LIKE 'system-services-%'
               OR url = '/sys/services')
       OR EXISTS (SELECT 1 FROM m_authority WHERE code LIKE 'sys:service:%' OR route_pattern LIKE '/sys/service/%') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Service navigation or permissions already exist';
    END IF;
END//
DELIMITER ;

CREATE TABLE m_service (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL UNIQUE,
    host VARCHAR(255) NOT NULL,
    port INT NOT NULL CHECK (port BETWEEN 1 AND 65535),
    revision BIGINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_service_endpoint (host, port)
) ENGINE=InnoDB;
CREATE TABLE m_service_cutover_route (
    id BIGINT PRIMARY KEY, service_host VARCHAR(255) NOT NULL, service_port INT NOT NULL
) ENGINE=InnoDB;
ALTER TABLE m_authority ADD COLUMN service_id BIGINT, ADD INDEX idx_authority_service (service_id);

START TRANSACTION;
INSERT INTO m_service (name, host, port) SELECT name, host, port FROM service_map;
INSERT INTO m_service_cutover_route SELECT id, service_host, service_port FROM m_authority;
UPDATE m_authority a SET a.service_id = (
    SELECT id FROM m_service WHERE name = (
        SELECT name FROM service_map x
        WHERE BINARY a.service_host IN (x.old_host, x.host) AND a.service_port = x.port
    )
);
SET @base_id = (SELECT id FROM m_service WHERE name = 'micro-base');
INSERT INTO m_authority (code, remark, prototype, method_type, route_pattern, service_id, type, status, created, updated)
VALUES
    ('sys:service:list', '服务列表', 'http', 'GET', '/sys/service/list', @base_id, 1, 0, NOW(), NOW()),
    ('sys:service:save', '保存服务', 'http', 'POST', '/sys/service/save', @base_id, 1, 0, NOW(), NOW()),
    ('sys:service:delete', '删除服务', 'http', 'POST', '/sys/service/delete/*', @base_id, 1, 0, NOW(), NOW());
INSERT INTO m_menu (parent_id, title, name, url, component, type, icon, order_num, status, created, updated)
SELECT parent_id, '服务管理', 'system-services', '/sys/services', 'sys/ServicesView', 1,
       'Connection', order_num, 0, NOW(), NOW() FROM m_menu WHERE id = @authority_menu;
SET @service_menu = LAST_INSERT_ID();
INSERT INTO m_menu (parent_id, title, name, url, component, type, icon, order_num, status, created, updated)
VALUES
    (@service_menu, '新增', 'system-services-create', '', '', 2, 'primary', 4, 0, NOW(), NOW()),
    (@service_menu, '编辑', 'system-services-edit', '', '', 2, 'primary', 3, 0, NOW(), NOW()),
    (@service_menu, '保存', 'system-services-save', '', '', 2, 'primary', 2, 0, NOW(), NOW()),
    (@service_menu, '删除', 'system-services-delete', '', '', 2, 'danger', 1, 0, NOW(), NOW());
INSERT INTO m_role_menu (role_id, menu_id, created, updated)
SELECT @admin_id, id, NOW(), NOW() FROM m_menu WHERE id = @service_menu OR parent_id = @service_menu;
-- Existing authority editors need the dropdown, not permission to modify endpoints.
INSERT INTO m_menu_authority (menu_id, authority_id, created, updated)
SELECT m.id, (SELECT id FROM m_authority WHERE code = CASE m.name
    WHEN 'system-services-save' THEN 'sys:service:save'
    WHEN 'system-services-delete' THEN 'sys:service:delete'
    ELSE 'sys:service:list' END), NOW(), NOW()
FROM m_menu m WHERE m.id IN (@authority_menu, @service_menu)
    OR m.name IN ('system-services-save', 'system-services-delete');
COMMIT;
ALTER TABLE m_authority MODIFY service_id BIGINT NOT NULL, DROP COLUMN service_host, DROP COLUMN service_port;
DROP TEMPORARY TABLE service_map;
