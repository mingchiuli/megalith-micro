-- Execute with writers stopped and the route snapshot from forward.sql present.
ALTER TABLE m_menu DROP FOREIGN KEY IF EXISTS fk_menu_parent;
ALTER TABLE m_role_data_permission DROP FOREIGN KEY IF EXISTS fk_role_data_permission_role;
START TRANSACTION;
UPDATE m_authority a
SET a.service_host = (SELECT service_host FROM m_base_cutover_route WHERE id = a.id),
    a.service_port = (SELECT service_port FROM m_base_cutover_route WHERE id = a.id)
WHERE a.id IN (SELECT id FROM m_base_cutover_route);
UPDATE m_menu SET parent_id = 0 WHERE parent_id IS NULL;
COMMIT;
