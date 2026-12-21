package wiki.chiu.micro.blog.adapter.out.persistence;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.blog.adapter.out.persistence.convertor.BlogDetailConvertor;
import wiki.chiu.micro.blog.application.model.BlogDetail;
import wiki.chiu.micro.blog.application.port.out.BlogDetailReader;
import wiki.chiu.micro.common.observability.SqlRead;

@Component
public class JdbcBlogDetailReader implements BlogDetailReader {

    // 同一语句读取发布快照。正文只返回一次，不随敏感区间数量重复传输。
    private static final String DETAIL = """
        WITH online_blog AS (
            SELECT id, published_revision_id, user_id, access_mode, created, published_at, read_count
            FROM m_blog
            WHERE id = :blogId AND published_revision_id IS NOT NULL AND offline_at IS NULL
              AND EXISTS (SELECT 1 FROM m_user WHERE id = m_blog.user_id)
        ), changed AS (
            SELECT published_revision_id FROM online_blog
            WHERE NOT (published_revision_id <=> :knownRevisionId)
        )
        SELECT 0 AS part, published_revision_id, user_id, access_mode, created, published_at, read_count,
               (SELECT nickname FROM m_user WHERE id = b.user_id) AS nickname,
               (SELECT avatar FROM m_user WHERE id = b.user_id) AS avatar,
               NULL AS title, NULL AS description, NULL AS content, NULL AS render_mode,
               NULL AS start_index, NULL AS end_index, NULL AS span_type
        FROM online_blog b
        UNION ALL
        SELECT 1, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
               title, description, content, render_mode, NULL, NULL, NULL
        FROM m_blog_revision
        WHERE id = (SELECT published_revision_id FROM changed) AND blog_id = :blogId
        UNION ALL
        SELECT 2, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
               NULL, NULL, NULL, NULL, start_index, end_index, type
        FROM m_blog_revision_sensitive_content
        WHERE revision_id = (SELECT published_revision_id FROM changed)
        ORDER BY part, span_type, start_index, end_index
        """;

    private final JdbcClient jdbc;

    public JdbcBlogDetailReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<BlogDetail> findOnlineDetail(Long blogId, Long knownRevisionId) {
        return SqlRead.ARTICLE.measure(() -> jdbc.sql(DETAIL)
            .param("blogId", blogId)
            .param("knownRevisionId", knownRevisionId)
            .query(rows -> {
                return BlogDetailConvertor.toDetail(rows, knownRevisionId);
            }));
    }
}
