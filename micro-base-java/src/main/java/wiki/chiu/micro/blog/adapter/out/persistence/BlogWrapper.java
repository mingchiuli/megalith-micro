package wiki.chiu.micro.blog.adapter.out.persistence;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.blog.adapter.out.persistence.convertor.BlogIndexConvertor;
import wiki.chiu.micro.blog.adapter.out.persistence.convertor.BlogPersistenceConvertor;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogRevisionEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogDraftRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogDraftSensitiveContentRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRevisionRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRevisionSensitiveContentRepository;
import wiki.chiu.micro.blog.application.model.BlogDeletionTarget;
import wiki.chiu.micro.blog.application.model.BlogEventContext;
import wiki.chiu.micro.blog.application.model.BlogMaintenanceMode;
import wiki.chiu.micro.blog.application.port.out.BlogWriter;
import wiki.chiu.micro.blog.domain.Blog;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.error.CommonErrorCode;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.model.BlogSnapshot;
import wiki.chiu.micro.common.outbox.application.port.in.OutboxEvents;
import wiki.chiu.micro.common.outbox.domain.OutboxProducer;

/**
 * Deletion and recovery writer kept separate from authoring transactions.
 */
@Component
public class BlogWrapper implements BlogWriter {

    private final BlogRepository blogs;
    private final BlogRevisionRepository revisions;
    private final BlogDraftRepository drafts;
    private final BlogDraftSensitiveContentRepository draftSensitive;
    private final BlogRevisionSensitiveContentRepository revisionSensitive;
    private final OutboxEvents outbox;
    private final BlogMaintenanceMode maintenance;

    public BlogWrapper(
        BlogRepository blogs,
        BlogRevisionRepository revisions,
        BlogDraftRepository drafts,
        BlogDraftSensitiveContentRepository draftSensitive,
        BlogRevisionSensitiveContentRepository revisionSensitive,
        OutboxEvents outbox,
        BlogMaintenanceMode maintenance) {
        this.blogs = blogs;
        this.revisions = revisions;
        this.drafts = drafts;
        this.draftSensitive = draftSensitive;
        this.revisionSensitive = revisionSensitive;
        this.outbox = outbox;
        this.maintenance = maintenance;
    }

    @Transactional
    @Override
    public void recoverDeletedBlog(Blog blog, BlogEventContext event) {
        maintenance.requireWritable();
        LocalDateTime now = LocalDateTime.now();
        long recoveredAdminRevision =
            blog.adminRevision() == null
                ? Math.max(System.currentTimeMillis(), safeRevision(blog.eventRevision()) + 1)
                : blog.adminRevision();
        BlogEntity identity = BlogPersistenceConvertor.toRecoveredEntity(blog, recoveredAdminRevision);
        try {
            blogs.insertRecovered(
                identity.getId(), identity.getUserId(), identity.getCreated(), identity.getReadCount(),
                identity.getAccessMode(), identity.getPublicationRevision(), identity.getAdminRevision(),
                identity.getCollaborationEpoch(), identity.getOfflineAt());
        } catch (org.springframework.dao.DataIntegrityViolationException failure) {
            throw new BaseException(CommonErrorCode.CONFLICT, "blog already restored: " + blog.id());
        }

        BlogRevisionEntity revision =
            revisions.save(
                BlogPersistenceConvertor.toRecoveredRevisionEntity(blog, event, now));
        identity.setHistoryGeneration(revision.getId());
        if (blog.draftOnly()) {
            // The new revision starts a fresh history without making the article public.
            if (blogs.attachRecoveredDraft(blog.id(), revision.getId()) != 1) {
                throw conflict(blog.id());
            }
        } else {
            identity.setPublishedRevisionId(revision.getId());
            identity.setPublishedAt(blog.restoredPublicationTime(now));
            identity.setPublicationRevision(Math.max(1L, identity.getPublicationRevision()));
            if (blogs.attachRecoveredPublication(
                    identity.getId(), revision.getId(), identity.getPublishedAt(),
                    identity.getPublicationRevision()) != 1) {
                throw conflict(blog.id());
            }
            enqueue(BlogIndexConvertor.snapshot(identity, revision, blog.sensitiveContent()),
                event, recoveredAdminRevision);
        }
        revisionSensitive.saveAll(
            blog.sensitiveContent().stream()
                .distinct()
                .map(
                    span ->
                        BlogPersistenceConvertor.toRevisionSpanEntity(revision.getId(), span))
                .toList());
        BlogWorkingDraft restoredDraft = null;
        var extra = blog.recovery() == null ? null : blog.recovery().workingDraft();
        if (blog.draftOnly() || extra != null) {
            var draft = drafts.save(BlogPersistenceConvertor.recoveredDraft(blog, identity.getPublishedRevisionId(), now));
            var spans = blog.draftOnly() ? blog.sensitiveContent() : extra.sensitiveContent();
            draftSensitive.saveAll(spans.stream().distinct()
                .map(span -> BlogPersistenceConvertor.toDraftSpanEntity(blog.id(), span)).toList());
            restoredDraft = BlogPersistenceConvertor.toDraft(draft, spans);
        }
        enqueueAdminRecovery(blog, revision, BlogPersistenceConvertor.toIdentity(identity), restoredDraft);
    }

    @Transactional
    @Override
    public void deleteByIds(List<BlogDeletionTarget> deleted, BlogEventContext event) {
        maintenance.requireWritable();
        var ordered = deleted.stream().sorted(Comparator.comparing(target -> target.identity().id())).toList();
        for (int start = 0; start < ordered.size(); start += 100) {
            deleteBatch(ordered.subList(start, Math.min(start + 100, ordered.size())), event);
        }
    }

    private void deleteBatch(List<BlogDeletionTarget> batch, BlogEventContext event) {
        // All roots in this batch must be reserved before touching any child row.
        for (var target : batch) {
            var expected = target.identity();
            if (blogs.reserveDeletion(expected.id(), expected.publicationRevision(), expected.adminRevision(),
                    expected.collaborationEpoch()) != 1) {
                throw conflict(expected.id());
            }
        }
        var ids = batch.stream().map(target -> target.identity().id()).toList();
        revisionSensitive.deleteByBlogIds(ids);
        revisions.deleteByBlogIds(ids);
        draftSensitive.deleteByBlogIds(ids);
        drafts.deleteByBlogIds(ids);
        var deletedAt = LocalDateTime.now();
        for (var target : batch) {
            Blog blog = target.blog();
            BlogIdentity expected = target.identity();
            long publicationRevision =
                (expected.publicationRevision() == null ? 0L : expected.publicationRevision()) + 1;
            long adminRevision =
                (expected.adminRevision() == null ? 0L : expected.adminRevision()) + 1;
            if (blogs.deleteByIdAndRevisions(
                    blog.id(),
                    expected.publicationRevision(),
                    adminRevision, expected.collaborationEpoch())
                != 1) {
                throw conflict(blog.id());
            }
            outbox.enqueue(OutboxProducer.BLOG, "BLOG", blog.id(),
                eventId -> BlogIndexConvertor.deletionEvent(
                    eventId, event, target, publicationRevision, adminRevision, deletedAt));
            enqueueAdminDelete(blog, expected, adminRevision);
        }
    }

    @Transactional
    @Override
    public void incrementViews(Long blogId, long delta) {
        blogs.incrementViews(blogId, delta);
    }

    private void enqueue(
        BlogSnapshot snapshot, BlogEventContext event, Long adminRevision) {
        outbox.enqueue(
            OutboxProducer.BLOG,
            "BLOG",
            snapshot.id(),
            eventId ->
                BlogIndexConvertor.toPublicMessage(
                    eventId, event.operation(), snapshot, event.operatorUserId(), adminRevision, null));
    }

    private void enqueueAdminDelete(
        Blog blog, BlogIdentity identity, long adminRevision) {
        outbox.enqueue(
            OutboxProducer.BLOG,
            "BLOG",
            blog.id(),
            eventId ->
                BlogIndexConvertor.toAdminDeleteMessage(eventId, blog, identity, adminRevision));
    }

    private void enqueueAdminRecovery(
        Blog blog,
        BlogRevisionEntity revision,
        BlogIdentity identity,
        BlogWorkingDraft draft) {
        outbox.enqueue(
            OutboxProducer.BLOG,
            "BLOG",
            identity.id(),
            eventId ->
                BlogIndexConvertor.toAdminMessage(eventId, "RECOVER", identity, draft,
                    BlogPersistenceConvertor.toVersion(revision, blog.sensitiveContent()), null));
    }

    private static long safeRevision(Long revision) {
        return revision == null ? 0L : revision;
    }

    private static BaseException conflict(Long blogId) {
        return new BaseException(CommonErrorCode.CONFLICT, "blog changed: " + blogId);
    }
}
