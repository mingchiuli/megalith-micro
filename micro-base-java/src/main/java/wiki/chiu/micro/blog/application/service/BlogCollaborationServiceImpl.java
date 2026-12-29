package wiki.chiu.micro.blog.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.NO_FOUND;

import java.util.List;
import java.util.UUID;

import wiki.chiu.micro.blog.application.model.BlogEdit;
import wiki.chiu.micro.blog.application.model.BlogEditorState;
import wiki.chiu.micro.blog.application.model.CollaborationTicket;
import wiki.chiu.micro.blog.application.model.EditorBootstrap;
import wiki.chiu.micro.blog.application.port.in.BlogCollaborationService;
import wiki.chiu.micro.blog.application.port.out.BlogQueryStore;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.CollaborationRoomInitializer;
import wiki.chiu.micro.blog.application.port.out.CollaborationTicketGateway;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.common.error.ExceptionMessage;
import wiki.chiu.micro.common.exception.MissException;

public class BlogCollaborationServiceImpl implements BlogCollaborationService {

    private final BlogQueryStore blogs;
    private final BlogAccessPolicy accessPolicy;
    private final BlogRuntimeStore runtimeStore;
    private final CollaborationTicketGateway tickets;
    private final BlogEditor editor;
    private final CollaborationRoomInitializer rooms;

    public BlogCollaborationServiceImpl(
        BlogQueryStore blogs,
        BlogAccessPolicy accessPolicy,
        BlogRuntimeStore runtimeStore,
        CollaborationTicketGateway tickets,
        BlogEditor editor,
        CollaborationRoomInitializer rooms) {
        this.blogs = blogs;
        this.accessPolicy = accessPolicy;
        this.runtimeStore = runtimeStore;
        this.tickets = tickets;
        this.editor = editor;
        this.rooms = rooms;
    }

    @Override
    public String issueReadToken(Long blogId, Long userId, List<DataPermissionEnum> dataPermissions) {
        var blog = blogs.publishedOwner(blogId).orElseThrow(() -> new MissException(NO_FOUND));
        accessPolicy.requireOwnerOrEditor(blog.userId(), userId, dataPermissions);
        String token = UUID.randomUUID().toString();
        runtimeStore.saveReadToken(blogId, token);
        return token;
    }

    private static void validateLease(Long blogId, long expiresAt) {
        long now = System.currentTimeMillis();
        if (blogId == null || expiresAt <= now || expiresAt > now + 60_000) {
            throw new IllegalArgumentException("invalid collaboration lease");
        }
    }

    @Override
    public EditorBootstrap openEditor(
        Long blogId, Long userId, List<DataPermissionEnum> dataPermissions, long expiresAt) {
        validateLease(blogId, expiresAt);
        // Collaboration alone never authorizes reading unpublished editor metadata.
        var edit = editor.loadEdit(blogId, userId, dataPermissions, false);
        return new EditorBootstrap(edit, initialize(edit, expiresAt));
    }

    @Override
    public EditorBootstrap openCreatedDraft(
        BlogIdentity created, Long userId, List<DataPermissionEnum> dataPermissions, long expiresAt) {
        validateLease(created.id(), expiresAt);
        // 新建事务已提交，此时只有文章标识，没有发布版本和工作副本。
        var edit = editor.select(new BlogEditorState(created, null, null), userId, dataPermissions, false);
        return new EditorBootstrap(edit, initialize(edit, expiresAt));
    }

    @Override
    public CollaborationTicket issueWebSocketTicket(
        Long blogId, Long userId, List<DataPermissionEnum> dataPermissions, long expiresAt, boolean renewal) {
        validateLease(blogId, expiresAt);
        if (renewal) {
            var access = editor.renewal(blogId, userId, dataPermissions);
            String roomId = "blog:" + blogId + ":" + access.epoch();
            if (rooms.initialized(roomId)) {
                return sign(roomId, access.epoch(), expiresAt);
            }
            // A missing seed needs a new complete, independently authorized snapshot.
        }
        return initialize(editor.loadEdit(blogId, userId, dataPermissions, true), expiresAt);
    }

    private CollaborationTicket initialize(BlogEdit edit, long expiresAt) {
        if (!edit.permissions().collaborate()) {
            throw new MissException(ExceptionMessage.EDIT_NO_AUTH);
        }
        String roomId = "blog:" + edit.id() + ":" + edit.collaborationEpoch();
        rooms.initialize(roomId, edit.content());
        return sign(roomId, edit.collaborationEpoch(), expiresAt);
    }

    private CollaborationTicket sign(String roomId, String epoch, long expiresAt) {
        // JWT timestamps have second precision; expose the same non-extending deadline.
        long deadline = expiresAt / 1000 * 1000;
        if (deadline <= System.currentTimeMillis()) {
            throw new IllegalArgumentException("expired collaboration lease");
        }
        return new CollaborationTicket(
            tickets.issueTicket(roomId, deadline), roomId, epoch, deadline);
    }
}
