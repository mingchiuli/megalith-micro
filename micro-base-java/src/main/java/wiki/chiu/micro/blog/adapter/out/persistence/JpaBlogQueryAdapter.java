package wiki.chiu.micro.blog.adapter.out.persistence;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import wiki.chiu.micro.blog.adapter.out.persistence.convertor.BlogPersistenceConvertor;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogDraftEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogRevisionEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogDraftRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogDraftSensitiveContentRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRevisionRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRevisionSensitiveContentRepository;
import wiki.chiu.micro.blog.application.model.BlogDeletionTarget;
import wiki.chiu.micro.blog.application.model.BlogOwnership;
import wiki.chiu.micro.blog.application.model.BlogReadCount;
import wiki.chiu.micro.blog.application.port.out.BlogQueryStore;
import wiki.chiu.micro.common.model.BlogAdminIndexSnapshot;
import wiki.chiu.micro.common.model.BlogRevisionSnapshot;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;
import wiki.chiu.micro.common.model.BlogSnapshot;
import wiki.chiu.micro.common.observability.SqlRead;

@Component
public class JpaBlogQueryAdapter implements BlogQueryStore {

    private final BlogRepository blogs;
    private final BlogRevisionRepository revisions;
    private final BlogDraftRepository drafts;
    private final BlogDraftSensitiveContentRepository draftSensitive;
    private final BlogRevisionSensitiveContentRepository revisionSensitive;
    private final BlogSnapshotQuery snapshots;

    public JpaBlogQueryAdapter(
        BlogRepository blogs,
        BlogRevisionRepository revisions,
        BlogDraftRepository drafts,
        BlogDraftSensitiveContentRepository draftSensitive,
        BlogRevisionSensitiveContentRepository revisionSensitive,
        BlogSnapshotQuery snapshots) {
        this.snapshots = snapshots;
        this.blogs = blogs;
        this.revisions = revisions;
        this.drafts = drafts;
        this.draftSensitive = draftSensitive;
        this.revisionSensitive = revisionSensitive;
    }

    @Override
    public Optional<String> previewBody(Long id, long adminRevision, boolean draft, Long userId, boolean allData) {
        return SqlRead.ADMIN_PREVIEW.measure(() -> snapshots.previewBody(id, adminRevision, draft, userId, allData));
    }

    @Override
    public List<BlogReadCount> findReadCountsByIds(List<Long> ids) {
        return blogs.findReadCountsByIds(ids);
    }

    @Override
    public List<BlogReadCount> findReadCountsAfter(long afterId, int limit) {
        return blogs.findReadCountsAfter(afterId, PageRequest.of(0, limit));
    }

    @Override
    public List<BlogSnapshot> findPublishedSnapshotsAfter(long afterId, int limit) {
        List<BlogEntity> entities =
            blogs
            .findByPublishedRevisionIdIsNotNullAndIdGreaterThanOrderByIdAsc(
                afterId, PageRequest.of(0, limit));
        if (entities.isEmpty()) {
            return List.of();
        }
        List<Long> revisionIds =
            entities.stream()
                .map(BlogEntity::getPublishedRevisionId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, BlogRevisionEntity> revisionsById =
            revisions.findAllById(revisionIds).stream()
                .collect(Collectors.toMap(BlogRevisionEntity::getId, Function.identity()));
        Map<Long, List<BlogSensitiveSpan>> spansByRevision =
            revisionSensitive.findByRevisionIdIn(revisionIds).stream()
                .collect(
                    Collectors.groupingBy(
                        span -> span.getRevisionId(),
                        Collectors.mapping(
                            BlogPersistenceConvertor::toSpan, Collectors.toList())));
        return entities.stream()
            .map(
                blog -> {
                    BlogRevisionEntity revision =
                        revisionsById.get(blog.getPublishedRevisionId());
                    if (revision == null) {
                        return null;
                    }
                    return BlogPersistenceConvertor.snapshot(
                        blog,
                        revision,
                        spansByRevision.getOrDefault(revision.getId(), List.of()));
                })
            .filter(Objects::nonNull)
            .toList();
    }

    @Override
    public List<BlogAdminIndexSnapshot> findAdminSnapshotsAfter(long afterId, int limit) {
        List<BlogEntity> entities =
            blogs.findByIdGreaterThanOrderByIdAsc(afterId, PageRequest.of(0, limit));
        if (entities.isEmpty()) {
            return List.of();
        }
        List<Long> blogIds = entities.stream().map(BlogEntity::getId).toList();
        List<Long> revisionIds =
            entities.stream()
                .map(BlogEntity::getPublishedRevisionId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, BlogRevisionEntity> revisionsById =
            revisionIds.isEmpty()
                ? Map.of()
                : revisions.findAllById(revisionIds).stream()
                    .collect(Collectors.toMap(BlogRevisionEntity::getId, Function.identity()));
        Map<Long, List<BlogSensitiveSpan>> spansByRevision =
            revisionIds.isEmpty()
                ? Map.of()
                : revisionSensitive.findByRevisionIdIn(revisionIds).stream()
                    .collect(
                        Collectors.groupingBy(
                            span -> span.getRevisionId(),
                            Collectors.mapping(
                                BlogPersistenceConvertor::toSpan, Collectors.toList())));
        Map<Long, BlogDraftEntity> draftsByBlog =
            drafts.findByBlogIdIn(blogIds).stream()
                .collect(Collectors.toMap(BlogDraftEntity::getBlogId, Function.identity()));
        Map<Long, List<BlogSensitiveSpan>> spansByDraft =
            draftSensitive.findByBlogIdIn(blogIds).stream()
                .collect(
                    Collectors.groupingBy(
                        span -> span.getBlogId(),
                        Collectors.mapping(
                            BlogPersistenceConvertor::toSpan, Collectors.toList())));

        return entities.stream()
            .map(
                blog -> {
                    BlogRevisionEntity revision =
                        revisionsById.get(blog.getPublishedRevisionId());
                    BlogRevisionSnapshot publishedRevision =
                        BlogPersistenceConvertor.revisionSnapshot(
                            revision,
                            revision == null
                                ? List.of()
                                : spansByRevision.getOrDefault(revision.getId(), List.of()),
                            blog.getHistoryGeneration());
                    BlogDraftEntity draft = draftsByBlog.get(blog.getId());
                    return BlogPersistenceConvertor.toAdminIndexSnapshot(blog, draft, spansByDraft.getOrDefault(blog.getId(), List.of()), publishedRevision);
                })
            .toList();
    }

    @Override
    public List<BlogRevisionSnapshot> findRevisionSnapshotsAfter(
        long afterRevisionId, int limit) {
        List<BlogRevisionEntity> entities =
            revisions.findByIdGreaterThanOrderByIdAsc(
                afterRevisionId, PageRequest.of(0, limit));
        if (entities.isEmpty()) {
            return List.of();
        }
        List<Long> blogIds = entities.stream().map(BlogRevisionEntity::getBlogId).distinct().toList();
        var generations = blogs.findAllById(blogIds).stream()
            .collect(Collectors.toMap(BlogEntity::getId, BlogEntity::getHistoryGeneration));
        List<Long> revisionIds = entities.stream().map(BlogRevisionEntity::getId).toList();
        Map<Long, List<BlogSensitiveSpan>> spansByRevision =
            revisionSensitive.findByRevisionIdIn(revisionIds).stream()
                .collect(
                    Collectors.groupingBy(
                        span -> span.getRevisionId(),
                        Collectors.mapping(
                            BlogPersistenceConvertor::toSpan, Collectors.toList())));
        return entities.stream()
            .map(
                revision ->
                    BlogPersistenceConvertor.revisionSnapshot(
                        revision,
                        spansByRevision.getOrDefault(revision.getId(), List.of()),
                        generations.get(revision.getBlogId())))
            .toList();
    }

    @Override
    public Optional<BlogOwnership> publishedOwner(Long blogId) {
        return blogs.publishedOwner(blogId);
    }

    @Override
    public Optional<BlogOwnership> assetOwner(Long blogId) {
        return blogs.assetOwner(blogId);
    }

    @Override
    public List<BlogDeletionTarget> findDeletionTargetsByIds(List<Long> blogIds) {
        return deletionTargets(blogIds, false);
    }

    @Override
    public List<BlogDeletionTarget> findDeletionTargetsByUserIds(List<Long> userIds) {
        return deletionTargets(userIds, true);
    }

    @Override
    public long count() {
        return blogs.countByPublishedRevisionIdIsNotNull();
    }

    private List<BlogDeletionTarget> deletionTargets(List<Long> ids, boolean byOwner) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return snapshots.deletion(ids, byOwner).stream()
            .map(BlogPersistenceConvertor::toDeletionTarget)
            .toList();
    }
}
