-- Before reopening writes only. Restore the post-base snapshot before base/rollback.sql.
DELIMITER //
BEGIN NOT ATOMIC
    IF EXISTS (SELECT 1 FROM m_service_cutover_route old
               WHERE NOT EXISTS (SELECT 1 FROM m_authority a WHERE a.id = old.id))
       OR EXISTS (SELECT 1 FROM m_authority a WHERE a.id NOT IN (SELECT id FROM m_service_cutover_route)
                  AND a.code NOT IN ('sys:service:list','sys:service:save','sys:service:delete'))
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
DELETE FROM m_menu_authority WHERE authority_id IN (
    SELECT id FROM m_authority WHERE code IN ('sys:service:list','sys:service:save','sys:service:delete')
);
DELETE FROM m_authority WHERE code IN ('sys:service:list','sys:service:save','sys:service:delete');
DELETE FROM m_role_menu WHERE menu_id IN (
    SELECT id FROM m_menu WHERE name = 'system-services' OR name LIKE 'system-services-%'
);
DELETE FROM m_menu WHERE name LIKE 'system-services-%';
DELETE FROM m_menu WHERE name = 'system-services';
UPDATE m_authority a
SET a.service_host = (SELECT service_host FROM m_service_cutover_route WHERE id = a.id),
    a.service_port = (SELECT service_port FROM m_service_cutover_route WHERE id = a.id)
WHERE a.id IN (SELECT id FROM m_service_cutover_route);
COMMIT;
ALTER TABLE m_authority DROP COLUMN service_id;
DROP TABLE m_service_cutover_route, m_service;
