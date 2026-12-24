package wiki.chiu.micro.user.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import wiki.chiu.micro.common.error.ExceptionMessage;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.model.RegistrationDraft;
import wiki.chiu.micro.user.application.model.UserPreparation;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.RegistrationTokenStore;

class UserServiceImplTest {

    private final AccountViewReader users = mock(AccountViewReader.class);
    private final UserPreparation prepared = new UserPreparation(null, null, null, null, List.of(1L));

    @Test
    void registrationRejectsExpiredTokenBeforePersistence() {
        RegistrationTokenStore tokens = mock(RegistrationTokenStore.class);
        UserDraftPersister userDrafts = mock(UserDraftPersister.class);
        RegistrationServiceImpl service =
            new RegistrationServiceImpl(
                tokens, users, userDrafts, "https://example.com/register/");
        when(users.prepareUser(null, "alice", List.of("user"))).thenReturn(prepared);
        RegistrationDraft request =
            new RegistrationDraft(
                "alice",
                "Alice",
                "https://example.com/avatar.jpg",
                "secret",
                "alice@example.com",
                "13800138000",
                "expired-token");

        doThrow(new MissException(ExceptionMessage.NO_AUTH))
            .when(tokens)
            .consumeForUsername("expired-token", "alice");

        MissException exception = assertThrows(MissException.class, () -> service.register(request));

        assertEquals("没有权限", exception.getMessage());
        verifyNoInteractions(userDrafts);
    }

    @Test
    void registrationConsumesTokenBeforePersistingUser() {
        RegistrationTokenStore tokens = mock(RegistrationTokenStore.class);
        UserDraftPersister userDrafts = mock(UserDraftPersister.class);
        RegistrationServiceImpl service =
            new RegistrationServiceImpl(
                tokens, users, userDrafts, "https://example.com/register/");
        when(users.prepareUser(null, "alice", List.of("user"))).thenReturn(prepared);
        Runnable restore = mock(Runnable.class);
        when(tokens.consumeForUsername("token", "alice")).thenReturn(restore);
        RegistrationDraft request =
            new RegistrationDraft(
                "alice",
                "Alice",
                "https://example.com/avatar.jpg",
                "secret",
                "alice@example.com",
                "13800138000",
                "token");

        service.register(request);

        InOrder order = inOrder(tokens, userDrafts);
        order.verify(tokens).consumeForUsername("token", "alice");
        order.verify(userDrafts).persist(any(), eq(prepared), eq(restore));
    }

    @Test
    void registrationPageEncodesUsernameAsOneQueryParameter() {
        RegistrationTokenStore tokens = mock(RegistrationTokenStore.class);
        when(tokens.issue("张 三&#")).thenReturn("token");
        RegistrationServiceImpl service =
            new RegistrationServiceImpl(
                tokens,
                users,
                mock(UserDraftPersister.class),
                "https://example.com/register/");

        String page = service.issuePage("张 三&#");

        String rawQuery = URI.create(page).getRawQuery();
        assertFalse(rawQuery.substring("username=".length()).contains("&"));
        assertFalse(rawQuery.contains("#"));
        assertEquals("username=张 三&#", URLDecoder.decode(rawQuery, StandardCharsets.UTF_8));
    }
}
