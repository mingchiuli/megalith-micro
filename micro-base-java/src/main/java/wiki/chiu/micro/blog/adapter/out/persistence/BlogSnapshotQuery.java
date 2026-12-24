package wiki.chiu.micro.blog.adapter.out.persistence;

import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.blog.adapter.out.persistence.convertor.BlogSnapshotConvertor;
import wiki.chiu.micro.blog.adapter.out.persistence.convertor.BlogSnapshotConvertor.Snapshot;
import wiki.chiu.micro.blog.application.model.CollaborationAccess;
import wiki.chiu.micro.blog.application.model.VersionListing;

/** One statement per projection. Never repeat a body per span or aggregate text into a size-limited string. */
@Component
final class BlogSnapshotQuery {
    private static final String AUTHORING = """
        WITH articles AS (SELECT * FROM m_blog WHERE id = :id),
        selected AS (
            SELECT id, version_no FROM m_blog_revision
            WHERE blog_id = :id AND id = COALESCE(:revision, (SELECT published_revision_id FROM articles))
        ),
        versions AS (
            SELECT * FROM m_blog_revision WHERE blog_id = :id AND (
                id = (SELECT id FROM selected) OR
                (:previous AND version_no = (
                    SELECT MAX(version_no) FROM m_blog_revision
                    WHERE blog_id = :id AND version_no < (SELECT version_no FROM selected)
                ))
            )
        )
        """;

    private static final String EXPORT = """
        WITH articles AS (SELECT * FROM m_blog WHERE id IN (:ids) AND (:allData OR user_id = :owner)),
        versions AS (SELECT * FROM m_blog_revision WHERE blog_id IN (SELECT id FROM articles))
        """;

    private static final String DELETE = """
        WITH articles AS (SELECT * FROM m_blog WHERE %s IN (:ids)),
        versions AS (
            SELECT * FROM m_blog_revision WHERE (blog_id, id) IN (SELECT id, published_revision_id FROM articles)
        )
        """;

    // Each branch emits the same groups: kind/blog, identity, row id, body and span.
    private static final String NO_IDENTITY = "NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL";
    private static final String NO_BODY = "NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL";
    private static final String ROWS = """
        SELECT 'article' AS kind, id AS blog_id, user_id, created, read_count, published_revision_id,
               published_at, offline_at, access_mode, publication_revision, admin_revision,
               collaboration_epoch, history_generation,
               (SELECT MAX(version_no) FROM m_blog_revision WHERE blog_id = articles.id) AS latest,
               NULL AS row_id, NULL AS revision_no, NULL AS base_id, NULL AS title, NULL AS description,
               NULL AS content, NULL AS link, NULL AS render_mode, NULL AS actor, NULL AS recorded_at,
               NULL AS origin, NULL AS first_published_at, NULL AS start_index, NULL AS end_index, NULL AS span_type
        FROM articles
        UNION ALL
        SELECT 'draft', blog_id, %1$s,
               id, draft_revision, base_published_revision_id, title, description, content, link,
               render_mode, updated_by, updated_at, NULL, NULL, NULL, NULL, NULL
        FROM m_blog_draft WHERE :draft AND blog_id IN (SELECT id FROM articles)
        UNION ALL
        SELECT 'revision', blog_id, %1$s,
               id, version_no, base_revision_id, title, description, content, link, render_mode,
               created_by, created_at, origin, first_published_at, NULL, NULL, NULL
        FROM versions
        UNION ALL
        SELECT 'draft-span', blog_id, %1$s, NULL, %2$s, start_index, end_index, type
        FROM m_blog_draft_sensitive_content WHERE :draft AND blog_id IN (SELECT id FROM articles)
        UNION ALL
        SELECT 'revision-span', NULL, %1$s, revision_id, %2$s, start_index, end_index, type
        FROM m_blog_revision_sensitive_content WHERE revision_id IN (SELECT id FROM versions)
        """.formatted(NO_IDENTITY, NO_BODY);

    private final JdbcClient jdbc;

    BlogSnapshotQuery(DataSource dataSource) {
        jdbc = JdbcClient.create(dataSource);
    }

    Optional<Snapshot> article(Long id, Long revision, boolean draft, boolean previous) {
        return jdbc.sql(AUTHORING + ROWS).param("id", id).param("revision", revision)
            .param("draft", draft).param("previous", previous)
            .query(BlogSnapshotConvertor::read).stream().findFirst();
    }

    Optional<String> previewBody(Long id, long adminRevision, boolean draft, Long userId, boolean allData) {
        return jdbc.sql("""
            SELECT CASE WHEN :draft THEN
                (SELECT content FROM m_blog_draft WHERE blog_id = b.id)
            ELSE
                (SELECT content FROM m_blog_revision WHERE blog_id = b.id AND id = b.published_revision_id)
            END AS content
            FROM m_blog b WHERE b.id = :id AND COALESCE(b.admin_revision, 0) = :revision
              AND (b.user_id = :user OR :allData)
            """).param("id", id).param("revision", adminRevision).param("draft", draft)
            .param("user", userId).param("allData", allData).query(String.class).optional();
    }

    Optional<CollaborationAccess> collaborationAccess(Long id) {
        return jdbc.sql("""
            SELECT b.user_id, b.collaboration_epoch, b.offline_at, b.access_mode,
                   (SELECT render_mode FROM m_blog_revision
                    WHERE blog_id = b.id AND id = b.published_revision_id) AS publication_mode,
                   (SELECT render_mode FROM m_blog_draft WHERE blog_id = b.id) AS draft_mode
            FROM m_blog b WHERE b.id = :id
            """).param("id", id).query((row, index) -> BlogSnapshotConvertor.collaborationAccess(row)).optional();
    }

    Optional<VersionListing> listVersions(Long id, Long userId, boolean allData, int page, int size) {
        // Deletion removes revisions transactionally. Only the live article's history is present.
        return jdbc.sql("""
            WITH article AS (
                SELECT id, user_id, published_revision_id FROM m_blog WHERE id = :id
            ), visible AS (
                SELECT id FROM article WHERE user_id = :user OR :allData
            ), summaries AS (
                SELECT id, version_no, origin, base_revision_id, title, first_published_at, created_by, created_at
                FROM m_blog_revision WHERE blog_id IN (SELECT id FROM visible)
                ORDER BY version_no DESC LIMIT :size OFFSET :offset
            )
            SELECT user_id, published_revision_id,
                   (SELECT COUNT(*) FROM m_blog_revision WHERE blog_id IN (SELECT id FROM visible)) AS total,
                   NULL AS id, NULL AS version_no, NULL AS origin, NULL AS base_revision_id,
                   NULL AS title, NULL AS first_published_at, NULL AS created_by, NULL AS created_at
            FROM article
            UNION ALL
            SELECT NULL, NULL, NULL, id, version_no, origin, base_revision_id,
                   title, first_published_at, created_by, created_at FROM summaries
            ORDER BY total DESC, version_no DESC
            """)
            .param("id", id).param("user", userId).param("allData", allData)
            .param("size", size).param("offset", (long) (page - 1) * size)
            .query(rows -> {
                return BlogSnapshotConvertor.versions(rows, id, page, size);
            });
    }

    List<Snapshot> export(List<Long> ids, Long owner, boolean allData) {
        return jdbc.sql(EXPORT + ROWS).param("ids", ids).param("owner", owner).param("allData", allData)
            .param("draft", false).query(BlogSnapshotConvertor::read);
    }

    List<Snapshot> deletion(List<Long> ids, boolean byOwner) {
        return jdbc.sql(DELETE.formatted(byOwner ? "user_id" : "id") + ROWS)
            .param("ids", ids).param("draft", !byOwner)
            .query(BlogSnapshotConvertor::read);
    }
}
