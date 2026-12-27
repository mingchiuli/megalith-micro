package wiki.chiu.micro.blog.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.NO_FOUND;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import wiki.chiu.micro.blog.application.model.BlogDeletionTarget;
import wiki.chiu.micro.blog.application.model.BlogDraft;
import wiki.chiu.micro.blog.application.model.BlogDraftDeleteCommand;
import wiki.chiu.micro.blog.application.model.BlogDraftWriteCommand;
import wiki.chiu.micro.blog.application.model.BlogEdit;
import wiki.chiu.micro.blog.application.model.BlogEventContext;
import wiki.chiu.micro.blog.application.model.BlogListItem;
import wiki.chiu.micro.blog.application.model.BlogPublishCommand;
import wiki.chiu.micro.blog.application.model.BlogQuery;
import wiki.chiu.micro.blog.application.model.BlogReadCount;
import wiki.chiu.micro.blog.application.model.BlogSearchQuery;
import wiki.chiu.micro.blog.application.model.BlogSearchSelection;
import wiki.chiu.micro.blog.application.model.BlogStatusWriteCommand;
import wiki.chiu.micro.blog.application.model.BlogVersionComparison;
import wiki.chiu.micro.blog.application.model.BlogVersionState;
import wiki.chiu.micro.blog.application.model.BlogVersionSummary;
import wiki.chiu.micro.blog.application.model.BlogWriteState;
import wiki.chiu.micro.blog.application.model.DeletedBlogEntry;
import wiki.chiu.micro.blog.application.model.DeletedBlogItem;
import wiki.chiu.micro.blog.application.model.DeletedBlogPage;
import wiki.chiu.micro.blog.application.model.DraftExpectation;
import wiki.chiu.micro.blog.application.model.SavedBlogVersion;
import wiki.chiu.micro.blog.application.port.in.BlogService;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringReader;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringWriter;
import wiki.chiu.micro.blog.application.port.out.BlogQueryStore;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.BlogSearchGateway;
import wiki.chiu.micro.blog.application.port.out.BlogWriter;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.enums.BlogOperateEnum;
import wiki.chiu.micro.common.enums.BlogRevisionOrigin;
import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.common.error.CommonErrorCode;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.exception.MissException;

public class BlogServiceImpl implements BlogService {

    private static final int RECYCLE_RETENTION_DAYS = 7;

    private final BlogQueryStore blogs;

    private final BlogRuntimeStore runtimeStore;

    private final BlogWriter blogWrapper;

    private final BlogSearchGateway blogSearch;

    private final BlogAccessPolicy accessPolicy;

    private final BlogAuthoringReader authoring;

    private final BlogAuthoringWriter authoringWriter;

    public BlogServiceImpl(
        BlogQueryStore blogs,
        BlogRuntimeStore runtimeStore,
        BlogWriter blogWrapper,
        BlogSearchGateway blogSearch,
        BlogAccessPolicy accessPolicy,
        BlogAuthoringReader authoring,
        BlogAuthoringWriter authoringWriter) {
        this.blogs = blogs;
        this.runtimeStore = runtimeStore;
        this.blogWrapper = blogWrapper;
        this.blogSearch = blogSearch;
        this.accessPolicy = accessPolicy;
        this.authoring = authoring;
        this.authoringWriter = authoringWriter;
    }

    @Override
    public BlogEdit findEdit(Long id, Long userId, List<DataPermissionEnum> dataPermissions) {
        return new BlogEditor(authoring, accessPolicy).loadEdit(id, userId, dataPermissions, false);
    }

    @Override
    public BlogIdentity createDraftBlog(Long userId) {
        accessPolicy.requireAuthenticated(userId);
        return authoringWriter.createIdentity(userId);
    }

    @Override
    public BlogWorkingDraft saveDraft(
        Long blogId,
        BlogDraft blog,
        Long userId,
        List<DataPermissionEnum> dataPermissions) {
        BlogWriteState prepared = prepareDraftWrite(blogId, blog, userId, dataPermissions);
        return authoringWriter.saveDraft(draftCommand(prepared, blog, userId));
    }

    private BlogWriteState prepareDraftWrite(
        Long blogId, BlogDraft blog, Long userId, List<DataPermissionEnum> dataPermissions) {
        BlogWriteState prepared = prepareWrite(blogId, null, userId, dataPermissions);
        requireEpoch(prepared.identity(), blog.collaborationEpoch());
        requireDraftRevision(blogId, blog.draftRevision(), prepared.draft());
        return prepared;
    }

    private static BlogDraftWriteCommand draftCommand(BlogWriteState prepared, BlogDraft blog, Long userId) {
        return new BlogDraftWriteCommand(
            prepared.identity(), prepared.draft(), BlogModelConvertor.command(blog),
            prepared.revision(), userId, LocalDateTime.now());
    }

    @Override
    public void deleteDraft(
        Long blogId, Long userId, List<DataPermissionEnum> dataPermissions, String collaborationEpoch) {
        BlogWriteState prepared = prepareWrite(blogId, null, userId, dataPermissions);
        requireEpoch(prepared.identity(), collaborationEpoch);
        authoringWriter.deleteDraft(
            new BlogDraftDeleteCommand(
                prepared.identity(), prepared.draft(), prepared.revision()));
    }

    @Override
    public SavedBlogVersion saveDraftVersion(
        Long blogId,
        BlogDraft blog,
        Long userId,
        List<DataPermissionEnum> dataPermissions) {
        BlogWriteState prepared = prepareDraftWrite(blogId, blog, userId, dataPermissions);
        return authoringWriter.saveDraftVersion(
            draftCommand(prepared, blog, userId), prepared.latestVersionNo() + 1);
    }

    @Override
    public BlogVersion publish(
        Long blogId,
        Long revisionId,
        Integer accessMode,
        DraftExpectation expected,
        Long userId,
        List<DataPermissionEnum> dataPermissions) {
        BlogWriteState prepared = prepareWrite(blogId, revisionId, userId, dataPermissions);
        BlogWorkingDraft draft = prepared.draft();
        if (expected != null) {
            requireEpoch(prepared.identity(), expected.collaborationEpoch());
            requireDraftRevision(blogId, expected.draftRevision(), draft);
        }
        BlogVersion selected = prepared.revision();
        if (selected == null || !selected.id().equals(revisionId)) {
            throw new MissException(NO_FOUND.getMsg());
        }
        // Publishing another version can archive an unfinished working draft.
        requireNotBlank(selected.title(), "title");
        requireNotBlank(selected.description(), "description");
        requireNotBlank(selected.content(), "content");
        boolean unpublishedDraft = selected.firstPublishedAt() == null && selected.origin() == BlogRevisionOrigin.DRAFT;
        if ((expected != null || unpublishedDraft) && selected.versionNo() != prepared.latestVersionNo()) {
            throw conflict(blogId);
        }
        BlogWorkingDraft archived =
            draft != null && !same(draft, selected) ? draft : null;
        if (expected != null && archived != null) {
            throw conflict(blogId);
        }
        return authoringWriter.publish(
            new BlogPublishCommand(
                prepared.identity(),
                selected,
                draft,
                archived,
                prepared.latestVersionNo() + 1,
                accessMode,
                userId,
                LocalDateTime.now()));
    }

    @Override
    public void offline(Long blogId, Long userId, List<DataPermissionEnum> dataPermissions) {
        changeStatus(blogId, userId, dataPermissions, false);
    }

    @Override
    public void online(Long blogId, Long userId, List<DataPermissionEnum> dataPermissions) {
        changeStatus(blogId, userId, dataPermissions, true);
    }

    @Override
    public BlogVersion findVersion(
        Long blogId, Long revisionId, Long userId, List<DataPermissionEnum> dataPermissions) {
        return readVersion(blogId, revisionId, userId, dataPermissions, false).selected();
    }

    @Override
    public BlogVersionComparison compareVersion(
        Long blogId, Long revisionId, Long userId, List<DataPermissionEnum> dataPermissions) {
        var state = readVersion(blogId, revisionId, userId, dataPermissions, true);
        if (state.previous() == null) {
            throw new MissException("previous revision not found");
        }
        return new BlogVersionComparison(state.previous(), state.selected());
    }

    private BlogVersionState readVersion(Long blogId, Long revisionId, Long userId,
        List<DataPermissionEnum> dataPermissions, boolean includePrevious) {
        var state = authoring.findVersionState(blogId, revisionId, includePrevious)
            .orElseThrow(() -> new MissException(NO_FOUND.getMsg()));
        accessPolicy.requireEdit(state.identity(), userId, dataPermissions);
        if (state.selected() == null) {
            throw new MissException(NO_FOUND.getMsg());
        }
        return state;
    }

    @Override
    public Page<BlogVersionSummary> findVersions(
        Long blogId,
        Integer page,
        Integer pageSize,
        String keywords,
        Long userId,
        List<DataPermissionEnum> dataPermissions) {
        boolean allData = dataPermissions.contains(DataPermissionEnum.BLOG_VIEW_ALL);
        if (keywords == null || keywords.isBlank()) {
            var listing = authoring.listVersions(blogId, userId,
                allData && dataPermissions.contains(DataPermissionEnum.BLOG_EDIT_ALL), page, pageSize)
                .orElseThrow(() -> new MissException(NO_FOUND.getMsg()));
            accessPolicy.requireOwnerOrEditor(listing.owner(), userId, dataPermissions);
            return listing.page();
        }
        var identity = authoring.findIdentity(blogId).orElseThrow(() -> new MissException(NO_FOUND.getMsg()));
        accessPolicy.requireEdit(identity, userId, dataPermissions);
        return blogSearch.searchVersions(identity, page, pageSize, keywords, userId, allData);
    }

    private BlogWriteState prepareWrite(
        Long blogId, Long revisionId, Long userId, List<DataPermissionEnum> dataPermissions) {
        var state = authoring.findWriteState(blogId, revisionId)
            .orElseThrow(() -> new MissException(NO_FOUND.getMsg()));
        accessPolicy.requireEdit(state.identity(), userId, dataPermissions);
        return state;
    }

    private void changeStatus(
        Long blogId, Long userId, List<DataPermissionEnum> dataPermissions, boolean online) {
        BlogWriteState prepared = prepareWrite(blogId, null, userId, dataPermissions);
        BlogVersion published = prepared.revision();
        if (published == null) {
            throw new MissException(NO_FOUND.getMsg());
        }
        authoringWriter.changeStatus(
            new BlogStatusWriteCommand(
                prepared.identity(),
                published,
                prepared.draft(),
                userId,
                LocalDateTime.now(),
                online));
    }

    private static boolean same(BlogWorkingDraft draft, BlogVersion revision) {
        return Objects.equals(draft.title(), revision.title())
            && Objects.equals(draft.description(), revision.description())
            && Objects.equals(draft.content(), revision.content())
            && Objects.equals(draft.link(), revision.link())
            && draft.renderMode() == revision.renderMode()
            && new HashSet<>(draft.sensitiveContent())
                .equals(new HashSet<>(revision.sensitiveContent()));
    }

    private static void requireNotBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requireDraftRevision(
        Long blogId, Long expected, BlogWorkingDraft current) {
        // An absent revision means the editor opened before the first draft existed.
        if (!Objects.equals(expected, current == null ? null : current.draftRevision())) {
            throw conflict(blogId);
        }
    }

    private static void requireEpoch(BlogIdentity identity, String epoch) {
        if (!Objects.equals(identity.collaborationEpoch(), epoch)) {
            throw conflict(identity.id());
        }
    }

    private static BaseException conflict(Long blogId) {
        return new BaseException(
            CommonErrorCode.CONFLICT,
            "blog revision conflict: " + blogId);
    }

    @Override
    public String previewBody(Long id, long adminRevision, boolean draft, Long userId, List<DataPermissionEnum> dataPermissions) {
        accessPolicy.requireAuthenticated(userId);
        return blogs.previewBody(id, adminRevision, draft, userId, dataPermissions.contains(DataPermissionEnum.BLOG_VIEW_ALL))
            .orElseThrow(() -> new MissException(NO_FOUND.getMsg()));
    }

    @Override
    public Page<BlogListItem> findAllBlogs(
        BlogQuery query, Long userId, List<DataPermissionEnum> dataPermissions) {

        BlogSearchQuery searchQuery =
            new BlogSearchQuery(
                query.currentPage(),
                query.size(),
                query.keywords(),
                new BlogSearchSelection(
                    query.status(),
                    query.createStart(),
                    query.createEnd(),
                    userId,
                    dataPermissions.contains(DataPermissionEnum.BLOG_VIEW_ALL)),
                false, query.compact());
        Page<BlogListItem> result = blogSearch.searchAdmin(searchQuery);
        List<Long> missing = result.content().stream()
            .filter(item -> item.readCount() == null).map(BlogListItem::id).distinct().toList();
        if (missing.isEmpty()) {
            return result;
        }
        Map<Long, Long> counts = blogs.findReadCountsByIds(missing).stream()
            .collect(Collectors.toMap(BlogReadCount::blogId, BlogReadCount::readCount));
        return result.withContent(
            result.content().stream()
                .map(item -> item.readCount() == null
                    ? BlogModelConvertor.withReadCount(item, counts.get(item.id()))
                    : item)
                .toList());
    }

    @Override
    public Page<DeletedBlogItem> findDeletedBlogs(
        Integer currentPage, Integer size, Long userId) {
        DeletedBlogPage deleted =
            runtimeStore.deletedBlogs(
                userId, currentPage, size, LocalDateTime.now().minusDays(RECYCLE_RETENTION_DAYS));
        return BlogModelConvertor.toDeletedPage(deleted, currentPage, size);
    }

    @Override
    public void recoverDeletedBlog(String recoveryId, Long userId) {
        DeletedBlogEntry deleted = runtimeStore.deletedBlog(
            userId, recoveryId, LocalDateTime.now().minusDays(RECYCLE_RETENTION_DAYS))
            .orElseThrow(() -> new MissException(NO_FOUND));
        blogWrapper.recoverDeletedBlog(
            deleted.blog(), new BlogEventContext(BlogOperateEnum.CREATE, userId));
        runtimeStore.removeDeletedBlog(userId, deleted.receipt());
    }

    @Override
    public void deleteBatch(List<Long> ids, Long userId, List<DataPermissionEnum> dataPermissions) {
        List<BlogDeletionTarget> deleted =
            blogs.findDeletionTargetsByIds(ids).stream()
                .filter(target -> accessPolicy.canDelete(target.blog(), userId, dataPermissions))
                .toList();
        deletePrepared(deleted, userId);
    }

    @Override
    public void deleteByUserIds(List<Long> userIds) {
        deletePrepared(blogs.findDeletionTargetsByUserIds(userIds), null);
    }

    private void deletePrepared(List<BlogDeletionTarget> deleted, Long operatorUserId) {
        if (deleted.isEmpty()) {
            return;
        }
        blogWrapper.deleteByIds(
            deleted,
            new BlogEventContext(
                BlogOperateEnum.REMOVE, operatorUserId));
    }
}
