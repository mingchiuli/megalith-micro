package wiki.chiu.micro.blog.adapter.out.persistence.convertor;

import java.time.LocalDateTime;
import java.util.List;

import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogDraftEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogRevisionEntity;
import wiki.chiu.micro.blog.application.model.BlogDeletionTarget;
import wiki.chiu.micro.blog.application.model.BlogEventContext;
import wiki.chiu.micro.blog.domain.Blog;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.enums.BlogAccessMode;
import wiki.chiu.micro.common.enums.BlogOperateEnum;
import wiki.chiu.micro.common.message.BlogAdminIndexMessage;
import wiki.chiu.micro.common.message.BlogChangedMessage;
import wiki.chiu.micro.common.model.BlogAdminIndexSnapshot;
import wiki.chiu.micro.common.model.BlogAdminSnapshot;
import wiki.chiu.micro.common.model.BlogDraftSnapshot;
import wiki.chiu.micro.common.model.BlogRevisionSnapshot;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;
import wiki.chiu.micro.common.model.BlogSnapshot;

/** 索引重建和增量事件共用同一套文章投影。 */
public final class BlogIndexConvertor {
    private BlogIndexConvertor() {
    }

    public static BlogSnapshot snapshot(
        BlogEntity blog, BlogRevisionEntity revision, List<BlogSensitiveSpan> spans) {
        return snapshot(BlogPersistenceConvertor.toIdentity(blog), BlogPersistenceConvertor.toVersion(revision, spans));
    }

    public static BlogSnapshot snapshot(BlogIdentity identity, BlogVersion revision) {
        return new BlogSnapshot(
            identity.id(), identity.userId(), revision.title(), revision.description(), revision.content(),
            identity.created(), revision.firstPublishedAt(), BlogPersistenceConvertor.status(identity, revision.renderMode()),
            revision.link(), identity.readCount(), identity.publicationRevision(), revision.id(),
            identity.publishedAt(), identity.offlineAt(), identity.accessMode().getCode(),
            revision.renderMode().getCode(), revision.sensitiveContent());
    }

    private static BlogAdminSnapshot adminSnapshot(BlogIdentity identity) {
        return new BlogAdminSnapshot(
            identity.id(), identity.userId(), identity.publishedRevisionId(), identity.publishedAt(),
            identity.offlineAt(), identity.accessMode().getCode(), identity.publicationRevision(),
            identity.adminRevision(), identity.readCount(), identity.created(), identity.historyGeneration());
    }

    private static BlogDraftSnapshot draftSnapshot(BlogWorkingDraft draft) {
        if (draft == null) {
            return null;
        }
        return new BlogDraftSnapshot(
            draft.blogId(), draft.draftRevision(), draft.basePublishedRevisionId(), draft.title(),
            draft.description(), draft.content(), draft.link(), draft.renderMode(), draft.updatedBy(),
            draft.updatedAt(), draft.sensitiveContent());
    }

    public static BlogRevisionSnapshot revisionSnapshot(
        BlogRevisionEntity revision, List<BlogSensitiveSpan> spans, long historyGeneration) {
        return revision == null ? null
            : revisionSnapshot(BlogPersistenceConvertor.toVersion(revision, spans), historyGeneration);
    }

    private static BlogRevisionSnapshot revisionSnapshot(BlogVersion version, long historyGeneration) {
        if (version == null) {
            return null;
        }
        return new BlogRevisionSnapshot(
            version.id(), version.blogId(), version.versionNo(), version.origin(), version.baseRevisionId(),
            version.title(), version.description(), version.content(), version.link(), version.renderMode(),
            version.firstPublishedAt(), version.createdBy(), version.createdAt(), version.sensitiveContent(),
            historyGeneration);
    }

    public static BlogAdminIndexSnapshot toAdminIndexSnapshot(
        BlogEntity blog, BlogDraftEntity draft, List<BlogSensitiveSpan> draftSpans,
        BlogRevisionSnapshot publishedRevision) {
        var working = draft == null ? null : BlogPersistenceConvertor.toDraft(draft, draftSpans);
        return new BlogAdminIndexSnapshot(
            adminSnapshot(BlogPersistenceConvertor.toIdentity(blog)), draftSnapshot(working),
            publishedRevision, publishedRevision);
    }

    public static BlogAdminIndexMessage toAdminMessage(
        String eventId, String operation, BlogIdentity identity, BlogWorkingDraft draft,
        BlogVersion revision, BlogVersion publishedRevision) {
        // The indexer resolves the publication by ID from either revision field.
        boolean sameRevision = revision != null && publishedRevision != null
            && revision.id().equals(publishedRevision.id());
        return new BlogAdminIndexMessage(
            eventId, operation, adminSnapshot(identity), draftSnapshot(draft),
            revisionSnapshot(revision, identity.historyGeneration()),
            sameRevision ? null : revisionSnapshot(publishedRevision, identity.historyGeneration()));
    }

    public static BlogChangedMessage toPublicMessage(
        String eventId, BlogOperateEnum operation, BlogSnapshot snapshot, Long userId,
        Long adminRevision, Long previousPublishedRevisionId) {
        return new BlogChangedMessage(eventId, operation.getCode(), snapshot.revision(),
            userId, snapshot, adminRevision, previousPublishedRevisionId);
    }

    public static BlogChangedMessage deletionEvent(
        String eventId, BlogEventContext event, BlogDeletionTarget target, long publicationRevision,
        long adminRevision, LocalDateTime deletedAt) {
        var blog = target.blog();
        var expected = target.identity();
        var snapshot = new BlogSnapshot(
            blog.id(), blog.userId(), blog.title(), blog.description(), blog.content(), blog.created(),
            blog.updated(), blog.status(), blog.link(), blog.readCount(), publicationRevision,
            expected.publishedRevisionId(), expected.publishedAt(), expected.offlineAt(),
            expected.accessMode().getCode(), target.renderMode().getCode(), blog.sensitiveContent());
        return new BlogChangedMessage(eventId, event.operation().getCode(), publicationRevision,
            event.operatorUserId(), snapshot, adminRevision, null, deletedAt, draftSnapshot(target.workingDraft()));
    }

    public static BlogAdminIndexMessage toAdminDeleteMessage(
        String eventId, Blog blog, BlogIdentity identity, long adminRevision) {
        var deleted = new BlogAdminSnapshot(
            blog.id(), blog.userId(), null, null, null, BlogAccessMode.RESTRICTED.getCode(),
            identity.publicationRevision(), adminRevision, blog.readCount(), blog.created(), identity.historyGeneration());
        return new BlogAdminIndexMessage(eventId, "DELETE", deleted, null, null, null);
    }
}
