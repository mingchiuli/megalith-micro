package wiki.chiu.micro.blog.application.port.out;

import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.blog.application.model.BlogEditorState;
import wiki.chiu.micro.blog.application.model.BlogExportRow;
import wiki.chiu.micro.blog.application.model.BlogVersionState;
import wiki.chiu.micro.blog.application.model.BlogWriteState;
import wiki.chiu.micro.blog.application.model.CollaborationAccess;
import wiki.chiu.micro.blog.application.model.VersionListing;
import wiki.chiu.micro.blog.domain.BlogIdentity;

public interface BlogAuthoringReader {

    Optional<BlogEditorState> findEditorState(Long blogId);

    Optional<CollaborationAccess> findCollaborationAccess(Long blogId);

    Optional<BlogIdentity> findIdentity(Long blogId);

    Optional<VersionListing> listVersions(Long blogId, Long userId, boolean allData, int page, int size);

    List<BlogExportRow> exportRows(List<Long> blogIds, Long userId, boolean allData);

    Optional<BlogWriteState> findWriteState(Long blogId, Long revisionToPublish);

    Optional<BlogVersionState> findVersionState(Long blogId, Long revisionId, boolean includePrevious);
}
