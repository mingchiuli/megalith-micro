package wiki.chiu.micro.user.application.service;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import wiki.chiu.micro.user.application.model.RoleDraft;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.AuthorizationReader;
import wiki.chiu.micro.user.application.port.out.RoleReader;
import wiki.chiu.micro.user.application.port.out.RoleWriter;
import wiki.chiu.micro.user.domain.Role;

@ExtendWith(MockitoExtension.class)
class RoleServiceImplTest {

    @Mock
    private RoleReader roles;
    @Mock
    private AccountViewReader views;
    @Mock
    private RoleWriter roleWrapper;
    @Mock
    private AuthorizationReader authorizationQueries;
    @InjectMocks
    private RoleServiceImpl service;

    @ParameterizedTest
    @ValueSource(strings = {"editor", "publisher"})
    void updatesCheckThePreviousCodeAndEvictEachAffectedCodeOnce(String code) {
        Role existing = new Role(7L, null, "editor", null, null, null, null);
        when(roles.findById(7L)).thenReturn(Optional.of(existing));

        service.saveOrUpdate(new RoleDraft(7L, "Editor", code, "Edit blogs", 0));

        var affected = code.equals("editor") ? List.of("editor") : List.of("editor", "publisher");
        verify(roleWrapper).saveOrUpdate(
            new Role(7L, "Editor", code, "Edit blogs", null, null, 0), "editor", affected);
    }
}
