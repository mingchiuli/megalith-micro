package wiki.chiu.micro.user.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import wiki.chiu.micro.user.application.port.in.AuthorityService;
import wiki.chiu.micro.user.application.port.in.MenuAuthorityService;
import wiki.chiu.micro.user.application.port.in.MenuService;
import wiki.chiu.micro.user.application.port.in.RegistrationService;
import wiki.chiu.micro.user.application.port.in.RoleDataPermissionService;
import wiki.chiu.micro.user.application.port.in.RoleMenuService;
import wiki.chiu.micro.user.application.port.in.RoleService;
import wiki.chiu.micro.user.application.port.in.ServiceDirectory;
import wiki.chiu.micro.user.application.port.in.UserAssetService;
import wiki.chiu.micro.user.application.port.in.UserExportService;
import wiki.chiu.micro.user.application.port.in.UserIdentityService;
import wiki.chiu.micro.user.application.port.in.UserService;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.AuthorityReader;
import wiki.chiu.micro.user.application.port.out.AuthorityWriter;
import wiki.chiu.micro.user.application.port.out.AuthorizationReader;
import wiki.chiu.micro.user.application.port.out.MenuReader;
import wiki.chiu.micro.user.application.port.out.MenuWriter;
import wiki.chiu.micro.user.application.port.out.PasswordHasher;
import wiki.chiu.micro.user.application.port.out.RegistrationTokenStore;
import wiki.chiu.micro.user.application.port.out.RoleDataPermissionWriter;
import wiki.chiu.micro.user.application.port.out.RoleMenuWriter;
import wiki.chiu.micro.user.application.port.out.RoleReader;
import wiki.chiu.micro.user.application.port.out.RoleWriter;
import wiki.chiu.micro.user.application.port.out.ServiceStore;
import wiki.chiu.micro.user.application.port.out.SessionReader;
import wiki.chiu.micro.user.application.port.out.UserAssetStorage;
import wiki.chiu.micro.user.application.port.out.UserIdentityWriter;
import wiki.chiu.micro.user.application.port.out.UserReader;
import wiki.chiu.micro.user.application.port.out.UserWriter;
import wiki.chiu.micro.user.application.service.AuthorityServiceImpl;
import wiki.chiu.micro.user.application.service.MenuAuthorityServiceImpl;
import wiki.chiu.micro.user.application.service.MenuServiceImpl;
import wiki.chiu.micro.user.application.service.RegistrationServiceImpl;
import wiki.chiu.micro.user.application.service.RoleDataPermissionServiceImpl;
import wiki.chiu.micro.user.application.service.RoleMenuServiceImpl;
import wiki.chiu.micro.user.application.service.RoleServiceImpl;
import wiki.chiu.micro.user.application.service.ServiceDirectoryImpl;
import wiki.chiu.micro.user.application.service.UserAssetServiceImpl;
import wiki.chiu.micro.user.application.service.UserDraftPersister;
import wiki.chiu.micro.user.application.service.UserExportServiceImpl;
import wiki.chiu.micro.user.application.service.UserIdentityServiceImpl;
import wiki.chiu.micro.user.application.service.UserServiceImpl;

/**
 * Wires the use cases to the adapters that implement their ports. The application layer carries no
 * Spring annotations, so every service bean is declared here.
 */
@Configuration(proxyBeanMethods = false)
public class UserApplicationConfig {

    @Bean
    AuthorityService authorityService(
        AuthorityReader authorities,
        AuthorityWriter authorityWriter,
        RoleReader roles) {
        return new AuthorityServiceImpl(authorities, authorityWriter, roles);
    }

    @Bean
    ServiceDirectory serviceDirectory(ServiceStore services) {
        return new ServiceDirectoryImpl(services);
    }

    @Bean
    MenuService menuService(
        MenuReader menus, MenuWriter menuWriter, RoleReader roles) {
        return new MenuServiceImpl(menus, menuWriter, roles);
    }

    @Bean
    MenuAuthorityService menuAuthorityService(
        AuthorityWriter authorityWriter,
        AuthorityReader authorities,
        RoleReader roles) {
        return new MenuAuthorityServiceImpl(authorityWriter, authorities, roles);
    }

    @Bean
    RoleService roleService(
        RoleReader roles,
        AccountViewReader views,
        RoleWriter roleWriter,
        AuthorizationReader authorizationQueries) {
        return new RoleServiceImpl(roles, views, roleWriter, authorizationQueries);
    }

    @Bean
    RoleMenuService roleMenuService(
        MenuReader menus, RoleMenuWriter roleMenuWriter, RoleReader roles) {
        return new RoleMenuServiceImpl(menus, roleMenuWriter, roles);
    }

    @Bean
    RoleDataPermissionService roleDataPermissionService(
        RoleReader roles,
        AccountViewReader views,
        RoleDataPermissionWriter dataPermissionWriter) {
        return new RoleDataPermissionServiceImpl(roles, views, dataPermissionWriter);
    }

    @Bean
    UserDraftPersister userDraftPersister(
        UserReader users, UserWriter writer, PasswordHasher passwordHasher, RoleReader roles) {
        return new UserDraftPersister(users, writer, passwordHasher, roles);
    }

    @Bean
    UserService userService(AccountViewReader views, UserWriter userWriter, UserDraftPersister userDrafts) {
        return new UserServiceImpl(views, userWriter, userDrafts);
    }

    @Bean
    UserIdentityService userIdentityService(
        UserReader users,
        UserIdentityWriter identityWriter,
        AuthorizationReader authorizationQueries,
        SessionReader sessions,
        @Value("${megalith.user.password-lock.batch-size:100}") int unlockBatchSize) {
        return new UserIdentityServiceImpl(
            users, identityWriter, authorizationQueries, sessions, unlockBatchSize);
    }

    @Bean
    RegistrationService registrationService(
        RegistrationTokenStore tokens,
        UserReader users,
        UserDraftPersister userDrafts,
        @Value("${megalith.blog.register.page-prefix}") String registerPagePrefix) {
        return new RegistrationServiceImpl(tokens, users, userDrafts, registerPagePrefix);
    }

    @Bean
    UserAssetService userAssetService(
        RegistrationTokenStore tokens, UserAssetStorage storage) {
        return new UserAssetServiceImpl(tokens, storage);
    }

    @Bean
    UserExportService userExportService(UserReader users) {
        return new UserExportServiceImpl(users);
    }
}
