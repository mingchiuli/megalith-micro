package wiki.chiu.micro.blog.adapter.out.persistence.convertor;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogDraftEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogRevisionEntity;
import wiki.chiu.micro.blog.application.model.BlogEditorState;
import wiki.chiu.micro.blog.application.model.BlogVersionState;
import wiki.chiu.micro.blog.application.model.BlogVersionSummary;
import wiki.chiu.micro.blog.application.model.BlogWriteState;
import wiki.chiu.micro.blog.application.model.CollaborationAccess;
import wiki.chiu.micro.blog.application.model.Page;
import wiki.chiu.micro.blog.application.model.VersionListing;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.enums.BlogAccessMode;
import wiki.chiu.micro.common.enums.BlogRenderMode;
import wiki.chiu.micro.common.enums.BlogRevisionOrigin;
import wiki.chiu.micro.common.enums.BlogStatusEnum;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;

public final class BlogSnapshotConvertor {
    private BlogSnapshotConvertor() {
    }

    public record Snapshot(BlogIdentity identity, BlogWorkingDraft draft, List<BlogVersion> versions, long latest) {
        private BlogVersion selected() {
            return versions.isEmpty() ? null : versions.getLast();
        }

        public BlogWriteState writeState() {
            return new BlogWriteState(identity, draft, selected(), latest);
        }

        public BlogVersionState versionState() {
            return new BlogVersionState(identity, selected(), versions.size() == 2 ? versions.getFirst() : null);
        }

        public BlogEditorState editorState() {
            var published = BlogPersistenceConvertor.toPublishedBlog(identity, selected());
            return new BlogEditorState(identity, published, draft);
        }
    }

    public static List<Snapshot> read(ResultSet rows) throws SQLException {
        var articles = new LinkedHashMap<Long, BlogIdentity>();
        var latest = new HashMap<Long, Long>();
        var drafts = new HashMap<Long, BlogDraftEntity>();
        var revisions = new HashMap<Long, List<BlogRevisionEntity>>();
        var draftSpans = new HashMap<Long, List<BlogSensitiveSpan>>();
        var revisionSpans = new HashMap<Long, List<BlogSensitiveSpan>>();
        while (rows.next()) {
            long id = rows.getLong("blog_id");
            switch (rows.getString("kind")) {
                case "article" -> {
                    articles.put(id, identity(rows));
                    latest.put(id, rows.getLong("latest"));
                }
                case "draft" -> drafts.put(id, draft(rows));
                case "revision" -> revisions.computeIfAbsent(id, ignored -> new ArrayList<>()).add(revision(rows));
                case "draft-span" -> addSpan(draftSpans, id, rows);
                case "revision-span" -> addSpan(revisionSpans, rows.getLong("row_id"), rows);
                default -> throw new SQLException("Unknown blog snapshot row");
            }
        }
        return articles.values().stream().map(article -> {
            var id = article.id();
            var versions = revisions.getOrDefault(id, List.of()).stream()
                .sorted(Comparator.comparing(BlogRevisionEntity::getVersionNo))
                .map(row -> BlogPersistenceConvertor.toVersion(row, revisionSpans.getOrDefault(row.getId(), List.of())))
                .toList();
            var draft = drafts.get(id);
            return new Snapshot(article, draft == null ? null :
                BlogPersistenceConvertor.toDraft(draft, draftSpans.getOrDefault(id, List.of())), versions, latest.get(id));
        }).toList();
    }

    public static CollaborationAccess collaborationAccess(ResultSet row) throws SQLException {
        String published = row.getString("publication_mode");
        int status = published == null
            ? (BlogRenderMode.SENSITIVE_FILTER.name().equals(row.getString("draft_mode"))
                ? BlogStatusEnum.SENSITIVE_FILTER : BlogStatusEnum.DRAFT).getCode()
            : BlogPersistenceConvertor.publicationStatus(row.getObject("offline_at") != null,
                BlogAccessMode.of(row.getInt("access_mode")), BlogRenderMode.valueOf(published));
        return new CollaborationAccess(row.getLong("user_id"), status, row.getString("collaboration_epoch"));
    }

    public static Optional<VersionListing> versions(ResultSet rows, Long blogId, int page, int size)
        throws SQLException {
        if (!rows.next()) {
            return Optional.empty();
        }
        long owner = rows.getLong("user_id");
        long total = rows.getLong("total");
        int pages = Math.toIntExact(Math.ceilDiv(total, size));
        Long published = rows.getObject("published_revision_id", Long.class);
        List<BlogVersionSummary> summaries = new ArrayList<>();
        do {
            Long id = rows.getObject("id", Long.class);
            if (id != null) {
                summaries.add(new BlogVersionSummary(id, blogId, rows.getLong("version_no"),
                    BlogRevisionOrigin.valueOf(rows.getString("origin")), rows.getObject("base_revision_id", Long.class),
                    rows.getString("title"), rows.getObject("first_published_at", LocalDateTime.class),
                    rows.getLong("created_by"), rows.getObject("created_at", LocalDateTime.class), id.equals(published)));
            }
        } while (rows.next());
        return Optional.of(new VersionListing(owner,
            new Page<>(summaries, total, page, size, page == 1, page >= pages, total == 0, pages)));
    }

    private static BlogIdentity identity(ResultSet row) throws SQLException {
        return new BlogIdentity(row.getLong("blog_id"), row.getLong("user_id"),
            row.getObject("created", LocalDateTime.class), row.getLong("read_count"),
            row.getObject("published_revision_id", Long.class), row.getObject("published_at", LocalDateTime.class),
            row.getObject("offline_at", LocalDateTime.class), BlogAccessMode.of(row.getInt("access_mode")),
            row.getObject("publication_revision", Long.class), row.getObject("admin_revision", Long.class),
            row.getString("collaboration_epoch"), row.getLong("history_generation"));
    }

    private static BlogDraftEntity draft(ResultSet row) throws SQLException {
        return new BlogDraftEntity(row.getLong("row_id"), row.getLong("blog_id"), row.getLong("revision_no"),
            row.getObject("base_id", Long.class), row.getString("title"), row.getString("description"),
            row.getString("content"), row.getString("link"), BlogRenderMode.valueOf(row.getString("render_mode")),
            row.getLong("actor"), row.getObject("recorded_at", LocalDateTime.class));
    }

    private static BlogRevisionEntity revision(ResultSet row) throws SQLException {
        return new BlogRevisionEntity(row.getLong("row_id"), row.getLong("blog_id"), row.getLong("revision_no"),
            BlogRevisionOrigin.valueOf(row.getString("origin")), row.getObject("base_id", Long.class),
            row.getString("title"), row.getString("description"), row.getString("content"), row.getString("link"),
            BlogRenderMode.valueOf(row.getString("render_mode")), row.getObject("first_published_at", LocalDateTime.class),
            row.getLong("actor"), row.getObject("recorded_at", LocalDateTime.class));
    }

    private static void addSpan(Map<Long, List<BlogSensitiveSpan>> spans, long id, ResultSet row) throws SQLException {
        spans.computeIfAbsent(id, ignored -> new ArrayList<>()).add(new BlogSensitiveSpan(
            row.getInt("start_index"), row.getInt("end_index"), row.getInt("span_type")));
    }
}
