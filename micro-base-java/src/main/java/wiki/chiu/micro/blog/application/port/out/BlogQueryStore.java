package wiki.chiu.micro.blog.application.port.out;

import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.blog.application.model.BlogDeletionTarget;
import wiki.chiu.micro.blog.application.model.BlogOwnership;
import wiki.chiu.micro.blog.application.model.BlogReadCount;
import wiki.chiu.micro.common.model.BlogAdminIndexSnapshot;
import wiki.chiu.micro.common.model.BlogRevisionSnapshot;
import wiki.chiu.micro.common.model.BlogSnapshot;

public interface BlogQueryStore {

    Optional<String> previewBody(Long id, long adminRevision, boolean draft, Long userId, boolean allData);

    List<BlogReadCount> findReadCountsByIds(List<Long> ids);

    List<BlogReadCount> findReadCountsAfter(long afterId, int limit);

    List<BlogSnapshot> findPublishedSnapshotsAfter(long afterId, int limit);

    List<BlogAdminIndexSnapshot> findAdminSnapshotsAfter(long afterId, int limit);

    List<BlogRevisionSnapshot> findRevisionSnapshotsAfter(long afterRevisionId, int limit);

    Optional<BlogOwnership> publishedOwner(Long blogId);

    Optional<BlogOwnership> assetOwner(Long blogId);

    List<BlogDeletionTarget> findDeletionTargetsByIds(List<Long> blogIds);

    List<BlogDeletionTarget> findDeletionTargetsByUserIds(List<Long> userIds);

    long count();
}
