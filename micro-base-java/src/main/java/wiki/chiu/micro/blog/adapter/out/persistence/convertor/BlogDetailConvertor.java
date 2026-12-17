package wiki.chiu.micro.blog.adapter.out.persistence.convertor;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.blog.application.model.BlogDetail;
import wiki.chiu.micro.common.enums.BlogAccessMode;
import wiki.chiu.micro.common.enums.BlogRenderMode;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;

public final class BlogDetailConvertor {

    private BlogDetailConvertor() {
    }

    public static Optional<BlogDetail> toDetail(ResultSet rows, Long knownRevisionId) throws SQLException {
        if (!rows.next()) {
            return Optional.empty();
        }
        Long revision = rows.getLong("published_revision_id");
        return Optional.of(new BlogDetail(
            revision, rows.getLong("user_id"), BlogAccessMode.of(rows.getInt("access_mode")),
            rows.getObject("created", LocalDateTime.class), rows.getObject("published_at", LocalDateTime.class),
            rows.getLong("read_count"), rows.getString("nickname"), rows.getString("avatar"),
            revision.equals(knownRevisionId) ? null : readBody(rows)));
    }

    private static BlogDetail.Body readBody(ResultSet rows) throws SQLException {
        if (!rows.next() || rows.getInt("part") != 1) {
            throw new SQLException("Missing published revision");
        }
        String title = rows.getString("title");
        String description = rows.getString("description");
        String content = rows.getString("content");
        BlogRenderMode mode = BlogRenderMode.valueOf(rows.getString("render_mode"));
        List<BlogSensitiveSpan> spans = new ArrayList<>();
        while (rows.next()) {
            spans.add(new BlogSensitiveSpan(
                rows.getInt("start_index"), rows.getInt("end_index"), rows.getInt("span_type")));
        }
        return new BlogDetail.Body(title, description, content, mode, List.copyOf(spans));
    }
}
