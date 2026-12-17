package wiki.chiu.micro.blog.application.port.out;

import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.blog.application.model.BlogEditorState;
import wiki.chiu.micro.blog.application.model.BlogExportRow;
import wiki.chiu.micro.blog.application.model.BlogVersionState;
import wiki.chiu.micro.blog.application.model.BlogWriteState;
import wiki.chiu.micro.blog.domain.BlogIdentity;

public interface BlogAuthoringReader {

    Optional<BlogEditorState> findEditorState(Long blogId);

    Optional<BlogIdentity> findIdentity(Long blogId);

    List<BlogExportRow> exportRows(List<Long> blogIds, Long userId, boolean allData);

    Optional<BlogWriteState> findWriteState(Long blogId, Long revisionToPublish);

    Optional<BlogVersionState> findVersionState(Long blogId, Long revisionId, boolean includePrevious);
}
