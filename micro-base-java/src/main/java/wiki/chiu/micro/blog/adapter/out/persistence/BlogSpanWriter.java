package wiki.chiu.micro.blog.adapter.out.persistence;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogDraftSensitiveContentRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRevisionSensitiveContentRepository;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.constant.Const;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;

/** 在文章写事务内批量写入区间，不需要取回每行的自增主键。 */
@Component
final class BlogSpanWriter {
    private static final int BATCH_SIZE = 256;
    private static final String DRAFT = "INSERT INTO " + Const.BLOG_DRAFT_SENSITIVE_TABLE
        + " (blog_id, start_index, end_index, type) VALUES ";
    private static final String REVISION = "INSERT INTO " + Const.BLOG_REVISION_SENSITIVE_TABLE
        + " (revision_id, start_index, end_index, type) VALUES ";

    private final JdbcTemplate jdbc;
    private final BlogDraftSensitiveContentRepository drafts;
    private final BlogRevisionSensitiveContentRepository revisions;

    BlogSpanWriter(DataSource dataSource, BlogDraftSensitiveContentRepository drafts,
        BlogRevisionSensitiveContentRepository revisions) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.drafts = drafts;
        this.revisions = revisions;
    }

    void replaceDraft(Long blogId, BlogWorkingDraft current, List<BlogSensitiveSpan> spans) {
        var previous = current == null ? List.<BlogSensitiveSpan>of() : current.sensitiveContent();
        if (previous.equals(spans) || new HashSet<>(previous).equals(new HashSet<>(spans))) {
            return;
        }
        if (!previous.isEmpty()) {
            deleteDrafts(List.of(blogId));
        }
        insert(DRAFT, blogId, spans);
    }

    void insertRevision(Long revisionId, List<BlogSensitiveSpan> spans) {
        insert(REVISION, revisionId, spans);
    }

    void deleteDrafts(List<Long> blogIds) {
        drafts.deleteByBlogIds(blogIds);
    }

    void deleteRevisions(List<Long> blogIds) {
        revisions.deleteByBlogIds(blogIds);
    }

    private void insert(String prefix, Long owner, List<BlogSensitiveSpan> spans) {
        var unique = spans.stream().distinct().toList();
        for (int start = 0; start < unique.size(); start += BATCH_SIZE) {
            var batch = unique.subList(start, Math.min(start + BATCH_SIZE, unique.size()));
            String sql = prefix + String.join(",", Collections.nCopies(batch.size(), "(?,?,?,?)"));
            jdbc.update(sql, statement -> {
                int index = 1;
                for (var span : batch) {
                    statement.setLong(index++, owner);
                    statement.setInt(index++, span.startIndex());
                    statement.setInt(index++, span.endIndex());
                    statement.setInt(index++, span.type());
                }
            });
        }
    }
}
