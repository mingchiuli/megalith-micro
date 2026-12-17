package wiki.chiu.micro.user.adapter.in.http;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import wiki.chiu.micro.common.web.ValidatedRequest;
import wiki.chiu.micro.user.application.port.in.AuthorityService;
import wiki.chiu.micro.user.application.port.in.MenuAuthorityService;
import wiki.chiu.micro.user.application.port.in.MenuService;
import wiki.chiu.micro.user.application.port.in.RegistrationService;
import wiki.chiu.micro.user.application.port.in.RoleDataPermissionService;
import wiki.chiu.micro.user.application.port.in.RoleMenuService;
import wiki.chiu.micro.user.application.port.in.RoleService;
import wiki.chiu.micro.user.application.port.in.UserAssetService;
import wiki.chiu.micro.user.application.port.in.UserExportService;
import wiki.chiu.micro.user.application.port.in.UserIdentityService;
import wiki.chiu.micro.user.application.port.in.UserService;

@ExtendWith(MockitoExtension.class)
abstract class UserRouteFixture {
    @Mock UserService userService;
    @Mock RegistrationService registrationService;
    @Mock UserAssetService assetService;
    @Mock UserExportService exportService;
    @Mock UserIdentityService identityService;
    @Mock RoleService roleService;
    @Mock RoleMenuService roleMenuService;
    @Mock RoleDataPermissionService roleDataPermissionService;
    @Mock MenuService menuService;
    @Mock MenuAuthorityService menuAuthorityService;
    @Mock AuthorityService authorityService;

    MockMvc mockMvc;

    @BeforeEach
    void setUpRoutes() {
        var validation = new ValidatedRequest();
        var routes = new UserRoutes().userRouter(
            new UserHttpHandler(userService, registrationService, assetService, exportService, validation),
            new RoleHttpHandler(roleService, roleMenuService, roleDataPermissionService, validation),
            new MenuHttpHandler(menuService, menuAuthorityService, validation),
            new AuthorityHttpHandler(authorityService, validation),
            new UserInternalHttpHandler(identityService, roleService, validation),
            new MenuInternalHttpHandler(roleMenuService),
            new AuthorityInternalHttpHandler(authorityService));
        mockMvc = MockMvcBuilders.routerFunctions(routes).build();
    }

    void assertMissing(String path) throws Exception {
        mockMvc.perform(get(path))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(1))
            .andExpect(jsonPath("$.msg").value("not found"));
    }
}
