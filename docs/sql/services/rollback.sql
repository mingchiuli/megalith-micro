-- Before reopening writes only. Restore the post-base snapshot before base/rollback.sql.
DELIMITER //
BEGIN NOT ATOMIC
    IF EXISTS (SELECT 1 FROM m_service_cutover_route old LEFT JOIN m_authority a ON old.id = a.id
               WHERE a.id IS NULL)
       OR EXISTS (SELECT 1 FROM m_authority a LEFT JOIN m_service_cutover_route old ON old.id = a.id
                  WHERE old.id IS NULL AND a.code NOT IN ('sys:service:list','sys:service:save','sys:service:delete'))
       OR EXISTS (SELECT 1 FROM m_service WHERE revision <> 0)
       OR (SELECT COUNT(*) FROM m_service) <> 5 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Directory changed after cutover; reconcile from backup';
    END IF;
END//
DELIMITER ;
ALTER TABLE m_authority ADD COLUMN service_port INT AFTER route_pattern,
    ADD COLUMN service_host VARCHAR(255) AFTER service_port,
    ADD INDEX idx_authority_host (service_host);
START TRANSACTION;
DELETE ma FROM m_menu_authority ma JOIN m_authority a ON a.id = ma.authority_id
WHERE a.code IN ('sys:service:list','sys:service:save','sys:service:delete');
DELETE FROM m_authority WHERE code IN ('sys:service:list','sys:service:save','sys:service:delete');
DELETE rm FROM m_role_menu rm JOIN m_menu m ON rm.menu_id = m.id
WHERE m.name = 'system-services' OR m.name LIKE 'system-services-%';
DELETE FROM m_menu WHERE name LIKE 'system-services-%';
DELETE FROM m_menu WHERE name = 'system-services';
UPDATE m_authority a JOIN m_service_cutover_route old ON old.id = a.id
SET a.service_host = old.service_host, a.service_port = old.service_port;
COMMIT;
ALTER TABLE m_authority DROP COLUMN service_id;
DROP TABLE m_service_cutover_route, m_service;
