package wiki.chiu.micro.user.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.user.application.port.out.AuthorizationReader;
import wiki.chiu.micro.user.application.port.out.SessionReader;
import wiki.chiu.micro.user.application.port.out.UserIdentityWriter;
import wiki.chiu.micro.user.application.port.out.UserReader;

@ExtendWith(MockitoExtension.class)
class UserIdentityServiceImplTest {

    private static final int UNLOCK_BATCH_SIZE = 100;

    @Mock
    private UserReader users;
    @Mock
    private UserIdentityWriter identityWrapper;
    @Mock
    private AuthorizationReader authorizationQueries;
    @Mock
    private SessionReader sessions;

    @Test
    void selectsExpiredIdsBeforeDelegatingTheConditionalWrite() {
        var service = new UserIdentityServiceImpl(
            users, identityWrapper, authorizationQueries, sessions, UNLOCK_BATCH_SIZE);
        when(users.findExpiredPasswordLockIds(StatusEnum.HIDE.getCode(), UNLOCK_BATCH_SIZE))
            .thenReturn(List.of(7L, 8L));
        when(identityWrapper.unlockExpired(List.of(7L, 8L))).thenReturn(2);

        assertEquals(2, service.unlockExpiredBatch());

        verify(identityWrapper).unlockExpired(List.of(7L, 8L));
    }
}
