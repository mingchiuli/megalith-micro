INSERT INTO m_user (id, username, status) VALUES (101, 'contract-reader', 0);
INSERT INTO m_role (id, code, name, status) VALUES (201, 'reader', 'Contract reader', 0);
INSERT INTO m_user_role (user_id, role_id) VALUES (101, 201);
INSERT INTO m_role_data_permission (role_id, permission_code) VALUES (201, 'BLOG_VIEW_ALL');

INSERT INTO m_blog (id, user_id, created, read_count, access_mode, publication_revision,
                    admin_revision, collaboration_epoch, history_generation)
VALUES (301, 101, CURRENT_TIMESTAMP, 12, 0, 2, 3, UUID(), 0);
INSERT INTO m_blog_revision (id, blog_id, version_no, origin, title, description, content,
                             render_mode, first_published_at, created_by, created_at)
VALUES (401, 301, 1, 'PUBLICATION', 'Contract article', 'Summary', 'Content',
        'SENSITIVE_FILTER', CURRENT_TIMESTAMP, 101, CURRENT_TIMESTAMP);
UPDATE m_blog SET published_revision_id = 401, published_at = CURRENT_TIMESTAMP WHERE id = 301;
INSERT INTO m_blog_revision_sensitive_content (revision_id, start_index, end_index, type)
VALUES (401, 4, 6, 2), (401, 0, 2, 2);
