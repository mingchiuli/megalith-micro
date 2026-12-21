package wiki.chiu.micro.blog.adapter.out.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.blog.adapter.out.persistence.convertor.BlogPersistenceConvertor;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRepository;
import wiki.chiu.micro.blog.application.model.BlogEditorState;
import wiki.chiu.micro.blog.application.model.BlogExportRow;
import wiki.chiu.micro.blog.application.model.BlogVersionState;
import wiki.chiu.micro.blog.application.model.BlogWriteState;
import wiki.chiu.micro.blog.application.model.CollaborationAccess;
import wiki.chiu.micro.blog.application.model.VersionListing;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringReader;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.common.observability.SqlRead;

@Component
public class JpaBlogAuthoringReader implements BlogAuthoringReader {

    private final BlogRepository blogs;
    private final BlogSnapshotQuery snapshots;

    public JpaBlogAuthoringReader(BlogRepository blogs, BlogSnapshotQuery snapshots) {
        this.snapshots = snapshots;
        this.blogs = blogs;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<BlogEditorState> findEditorState(Long blogId) {
        return SqlRead.EDITOR.measure(() -> snapshots.article(blogId, null, true, false).map(row -> row.editorState()));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<CollaborationAccess> findCollaborationAccess(Long blogId) {
        return SqlRead.RENEWAL.measure(() -> snapshots.collaborationAccess(blogId));
    }

    @Override
    public Optional<BlogIdentity> findIdentity(Long blogId) {
        return blogs.findById(blogId).map(BlogPersistenceConvertor::toIdentity);
    }

    @Override
    public Optional<VersionListing> listVersions(Long blogId, Long userId, boolean allData, int page, int size) {
        return SqlRead.VERSIONS.measure(() -> snapshots.listVersions(blogId, userId, allData, page, size));
    }

    @Override
    public List<BlogExportRow> exportRows(List<Long> blogIds, Long userId, boolean allData) {
        if (blogIds.isEmpty()) {
            return List.of();
        }
        return snapshots.export(blogIds, userId, allData).stream()
            .map(row -> new BlogExportRow(row.identity(), row.versions())).toList();
    }

    @Override
    public Optional<BlogVersionState> findVersionState(Long blogId, Long revisionId, boolean includePrevious) {
        return SqlRead.VERSION_DETAIL.measure(() -> snapshots.article(blogId, revisionId, false, includePrevious).map(row -> row.versionState()));
    }

    @Override
    public Optional<BlogWriteState> findWriteState(Long blogId, Long revisionToPublish) {
        return SqlRead.WRITE_SNAPSHOT.measure(() -> snapshots.article(blogId, revisionToPublish, true, false).map(row -> row.writeState()));
    }
}
