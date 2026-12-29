package wiki.chiu.micro.blog.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import wiki.chiu.micro.blog.application.model.BlogEditorState;
import wiki.chiu.micro.blog.application.model.CollaborationAccess;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringReader;
import wiki.chiu.micro.blog.application.port.out.BlogQueryStore;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.CollaborationRoomInitializer;
import wiki.chiu.micro.blog.application.port.out.CollaborationTicketGateway;
import wiki.chiu.micro.blog.domain.BlogFixtures;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.common.enums.BlogAccessMode;
import wiki.chiu.micro.common.enums.BlogStatusEnum;
import wiki.chiu.micro.common.exception.MissException;

class BlogCollaborationServiceTest {
    private final BlogQueryStore blogs = mock(BlogQueryStore.class);
    private final BlogAuthoringReader reader = mock(BlogAuthoringReader.class);
    private final CollaborationRoomInitializer rooms = mock(CollaborationRoomInitializer.class);
    private final CollaborationTicketGateway tickets = mock(CollaborationTicketGateway.class);
    private final BlogAccessPolicy policy = new BlogAccessPolicy();
    private final BlogCollaborationServiceImpl service = new BlogCollaborationServiceImpl(
        blogs, policy, mock(BlogRuntimeStore.class), tickets, new BlogEditor(reader, policy), rooms);

    @Test
    void openingCreatedDraftReusesTheCommittedIdentityWithoutReadingItBack() {
        when(tickets.issueTicket(anyString(), anyLong())).thenReturn("ticket");
        long deadline = System.currentTimeMillis() + 45_000;
        var opened = service.openCreatedDraft(identity(7L, "epoch"), 42L, List.of(), deadline);
        assertThat(opened.editor().id()).isEqualTo(7L);
        assertThat(opened.editor().content()).isEmpty();
        assertThat(opened.editor().permissions().commit()).isTrue();
        assertThat(opened.collaboration().roomId()).isEqualTo("blog:7:epoch");
        assertThat(opened.collaboration().expiresAt()).isLessThanOrEqualTo(deadline);
        verifyNoInteractions(reader);
        var ordered = inOrder(rooms, tickets);
        ordered.verify(rooms).initialize("blog:7:epoch", "");
        ordered.verify(tickets).issueTicket("blog:7:epoch", opened.collaboration().expiresAt());
    }

    @Test
    void openingCreatedDraftStillRequiresEditScopeAndAnUnexpiredLease() {
        var created = identity(7L, "epoch");
        long now = System.currentTimeMillis();
        assertThatThrownBy(() -> service.openCreatedDraft(created, 99L, List.of(), now + 45_000))
            .isInstanceOf(MissException.class);
        assertThatThrownBy(() -> service.openCreatedDraft(created, 42L, List.of(), now - 1))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(reader, rooms, tickets);
    }

    @Test
    void openingTheEditorReadsOneSnapshotAndSignsThatExactRoom() {
        when(reader.findEditorState(7L)).thenReturn(Optional.of(new BlogEditorState(identity(7L, "epoch"), null, null)));
        when(tickets.issueTicket(anyString(), anyLong())).thenReturn("ticket");
        var opened = service.openEditor(7L, 42L, List.of(), System.currentTimeMillis() + 45_000);
        assertThat(opened.editor().permissions().commit()).isTrue();
        assertThat(opened.collaboration().collaborationEpoch()).isEqualTo(opened.editor().collaborationEpoch());
        verify(reader).findEditorState(7L);
        verify(rooms).initialize("blog:7:epoch", opened.editor().content());
    }

    @Test
    void collaborationWithoutEditPermissionCannotBootstrapAnEditor() {
        when(reader.findEditorState(7L)).thenReturn(Optional.of(new BlogEditorState(identity(7L, "epoch"), null, null)));
        assertThatThrownBy(() -> service.openEditor(7L, 99L, List.of(), System.currentTimeMillis() + 45_000))
            .isInstanceOf(MissException.class);
        verifyNoInteractions(rooms, tickets);
    }

    @ParameterizedTest
    @EnumSource(value = BlogStatusEnum.class, names = {"HIDE", "SENSITIVE_FILTER"})
    void restrictedPublicationsRejectOtherCollaboratorsBeforeRoomInitialization(BlogStatusEnum status) {
        var published = BlogFixtures.builder().userId(42L).status(status.getCode()).build();
        when(reader.findEditorState(7L)).thenReturn(Optional.of(
            new BlogEditorState(identity(7L, "epoch"), published, null)));
        assertThatThrownBy(() -> service.issueWebSocketTicket(7L, 99L, List.of(),
            System.currentTimeMillis() + 45_000, false)).isInstanceOf(MissException.class);
        verifyNoInteractions(rooms, tickets);
    }

    @Test
    void newUnpublishedArticlesUseIndependentRoomsAndInitializeBeforeSigning() {
        String firstEpoch = UUID.randomUUID().toString();
        String secondEpoch = UUID.randomUUID().toString();
        when(reader.findEditorState(7L)).thenReturn(Optional.of(new BlogEditorState(identity(7L, firstEpoch), null, null)));
        when(reader.findEditorState(8L)).thenReturn(Optional.of(new BlogEditorState(identity(8L, secondEpoch), null, null)));
        when(tickets.issueTicket(anyString(), anyLong())).thenReturn("Bearer ticket");
        long deadline = System.currentTimeMillis() + 45_000;
        var first = service.issueWebSocketTicket(7L, 42L, List.of(), deadline, false);
        var second = service.issueWebSocketTicket(8L, 42L, List.of(), deadline, false);
        assertThat(first.roomId()).isNotEqualTo(second.roomId());
        assertThat(first.roomId()).isEqualTo("blog:7:" + firstEpoch);
        assertThat(first.expiresAt()).isLessThanOrEqualTo(deadline);
        var ordered = inOrder(rooms, tickets);
        ordered.verify(rooms).initialize(first.roomId(), "");
        ordered.verify(tickets).issueTicket(first.roomId(), first.expiresAt());
    }

    @Test
    void renewalUsesLiveScopeAndOnlyLoadsTextForMissingRooms() {
        long deadline = System.currentTimeMillis() + 45_000;
        when(reader.findCollaborationAccess(7L)).thenReturn(Optional.of(
            new CollaborationAccess(42L, BlogStatusEnum.NORMAL.getCode(), "current")));
        when(rooms.initialized("blog:7:current")).thenReturn(true, false);
        when(tickets.issueTicket(anyString(), anyLong())).thenReturn("ticket");
        var renewed = service.issueWebSocketTicket(7L, 99L, List.of(), deadline, true);
        assertThat(renewed.roomId()).isEqualTo("blog:7:current");
        when(reader.findEditorState(7L)).thenReturn(Optional.of(new BlogEditorState(identity(7L, "rotated"), null, null)));
        var recovered = service.issueWebSocketTicket(7L, 42L, List.of(), deadline, true);
        assertThat(recovered.roomId()).isEqualTo("blog:7:rotated");
        var ordered = inOrder(rooms, tickets);
        ordered.verify(rooms).initialize(recovered.roomId(), "");
        ordered.verify(tickets).issueTicket(recovered.roomId(), recovered.expiresAt());
    }

    @Test
    void revokedAccessFailsBeforeCheckingTheRoom() {
        when(reader.findCollaborationAccess(7L)).thenReturn(Optional.of(
            new CollaborationAccess(42L, BlogStatusEnum.HIDE.getCode(), "unchanged")));
        assertThatThrownBy(() -> service.issueWebSocketTicket(7L, 99L, List.of(),
            System.currentTimeMillis() + 45_000, true)).isInstanceOf(MissException.class);
        verifyNoInteractions(rooms, tickets);
    }

    @Test
    void expiredAuthorizationNeverInitializesOrSigns() {
        assertThatThrownBy(() -> service.issueWebSocketTicket(7L, 42L, List.of(), System.currentTimeMillis() - 1, true))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(rooms, tickets, reader);
    }

    private BlogIdentity identity(long id, String epoch) {
        return new BlogIdentity(id, 42L, LocalDateTime.now(), 0L, null, null, null,
            BlogAccessMode.PUBLIC, 0L, 0L, epoch);
    }
}
