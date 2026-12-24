package wiki.chiu.micro.user.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static wiki.chiu.micro.ReadBudget.oneSelect;

import jakarta.persistence.EntityManagerFactory;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import wiki.chiu.micro.SqlCapture;
import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.message.AuthCacheEvictMessage;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.OutboxStoreAdapter;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.entity.OutboxEventEntity;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.repository.OutboxEventRepository;
import wiki.chiu.micro.common.outbox.application.port.out.OutboxStore;
import wiki.chiu.micro.common.outbox.application.service.OutboxServiceImpl;
import wiki.chiu.micro.common.outbox.domain.OutboxProducer;
import wiki.chiu.micro.user.adapter.out.messaging.AuthCacheEvictionOutbox;
import wiki.chiu.micro.user.adapter.out.messaging.UserDeletionOutbox;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.entity.AuthorityEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.MenuAuthorityEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.MenuEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.RoleDataPermissionEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.RoleEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.RoleMenuEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.RouteServiceEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.UserEntity;
import wiki.chiu.micro.user.adapter.out.persistence.entity.UserRoleEntity;
import wiki.chiu.micro.user.adapter.out.persistence.repository.AuthorityRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.MenuAuthorityRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.MenuRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RoleDataPermissionRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RoleMenuRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RoleRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RouteServiceRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.UserRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.UserRoleRepository;
import wiki.chiu.micro.user.application.model.UserPreparation;
import wiki.chiu.micro.user.application.port.out.AuthorityReader;
import wiki.chiu.micro.user.application.port.out.AuthorizationReader;
import wiki.chiu.micro.user.application.port.out.SessionReader;
import wiki.chiu.micro.user.domain.RoleMenu;
import wiki.chiu.micro.user.domain.RouteService;
import wiki.chiu.micro.user.domain.User;

@Testcontainers(disabledWithoutDocker = true)
class PersistenceQueryIntegrationTest {

    private static final SqlCapture SQL = new SqlCapture();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 19, 12, 0);

    @Container
    private static final GenericContainer<?> DATABASE = databaseContainer();

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaction;
    private static OutboxEventRepository outbox;
    private static OutboxStore outboxStore;
    private static RoleRepository roles;
    private static UserRoleRepository userRoles;
    private static RoleMenuRepository roleMenus;
    private static RoleDataPermissionRepository dataPermissions;
    private static MenuRepository menus;
    private static MenuAuthorityRepository menuAuthorities;
    private static UserRepository users;
    private static AuthorityRepository authorities;
    private static RouteServiceRepository services;

    private static GenericContainer<?> databaseContainer() {
        GenericContainer<?> result = new GenericContainer<>(DockerImageName.parse("mariadb:12.3.2"));
        result.addEnv("MARIADB_DATABASE", "user_test");
        result.addEnv("MARIADB_ROOT_PASSWORD", "test-password");
        result.addExposedPort(3306);
        return result;
    }

    @BeforeAll
    static void startContext() {
        context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        outbox = context.getBean(OutboxEventRepository.class);
        outboxStore = new OutboxStoreAdapter(outbox, ignored -> {});
        roles = context.getBean(RoleRepository.class);
        userRoles = context.getBean(UserRoleRepository.class);
        roleMenus = context.getBean(RoleMenuRepository.class);
        dataPermissions = context.getBean(RoleDataPermissionRepository.class);
        menus = context.getBean(MenuRepository.class);
        menuAuthorities = context.getBean(MenuAuthorityRepository.class);
        users = context.getBean(UserRepository.class);
        authorities = context.getBean(AuthorityRepository.class);
        services = context.getBean(RouteServiceRepository.class);
    }

    @AfterAll
    static void stopContext() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void userAccessReadsStatusAndMembershipFromOneSnapshot() {
        var reader = context.getBean(AuthorizationReader.class);
        Long userId = users.save(user("snapshot-reader", NOW)).getId();
        Long roleId = roles.save(role("snapshot-role")).getId();

        var access = repeatableRead().execute(ignored -> {
            var first = reader.findUserAccess(userId);
            CompletableFuture.runAsync(() -> transaction.executeWithoutResult(status -> {
                jdbc.update("UPDATE m_user SET status = 1 WHERE id = ?", userId);
                userRoles.save(userRole(userId, roleId));
            })).orTimeout(10, TimeUnit.SECONDS).join();
            assertThat(reader.findUserAccess(userId)).isEqualTo(first);
            return first;
        });

        assertThat(access.status()).isZero();
        assertThat(access.roleIds()).isEmpty();
        var updated = reader.findUserAccess(userId);
        assertThat(updated.status()).isOne();
        assertThat(updated.roleIds()).containsExactly(roleId);
    }

    @Test
    void roleAuthorizationsReadRoleAndPermissionsFromOneSnapshot() {
        var reader = context.getBean(AuthorizationReader.class);
        var role = roles.save(role("snapshot-permissions"));
        Long id = role.getId();
        var result = repeatableRead().execute(ignored -> {
            var first = reader.findAllRoleAuthorizations();
            CompletableFuture.runAsync(() -> transaction.executeWithoutResult(status -> {
                jdbc.update("UPDATE m_role SET code = ? WHERE id = ?", "updated-role", id);
                dataPermissions.save(dataPermission(id));
            })).orTimeout(10, TimeUnit.SECONDS).join();
            assertThat(reader.findAllRoleAuthorizations())
                .containsExactlyInAnyOrderElementsOf(first);
            return first;
        });

        var original = result.stream().filter(item -> id.equals(item.roleId())).findFirst().orElseThrow();
        assertThat(original.code()).isEqualTo(role.getCode());
        assertThat(original.dataPermissions()).isEmpty();
        var updated = reader.findAllRoleAuthorizations().stream()
            .filter(item -> id.equals(item.roleId())).findFirst().orElseThrow();
        assertThat(updated.code()).isEqualTo("updated-role");
        assertThat(updated.dataPermissions()).containsExactly(DataPermissionEnum.BLOG_VIEW_ALL);
    }

    @Test
    void liveAndCachedGrantsAgreeAndReflectRevocation() {
        var sessions = context.getBean(SessionReader.class);
        var access = context.getBean(AuthorizationReader.class);
        long user = users.save(user("snapshot-login", NOW)).getId();
        long role = roles.save(new RoleEntity(null, "editor", "snapshot-editor", "", NOW, NOW, 0)).getId();
        long other = roles.save(role("no-menus")).getId();
        long target = services.save(new RouteServiceEntity("snapshot", "snapshot.test", 8000)).getId();
        var authority = authorities.save(new AuthorityEntity(null, "snapshot-edit", "", "http", "POST",
            "/snapshot", target, NOW, NOW, 1, 0));
        long menu = menus.save(menu(null, "grant")).getId();
        userRoles.save(userRole(user, role));
        roleMenus.save(roleMenu(role, menu));
        dataPermissions.save(dataPermission(role));
        menuAuthorities.save(new MenuAuthorityEntity(null, menu, authority.getId(), NOW, NOW));
        var directory = new JpaAuthorityReader(authorities, context.getBean(DataSource.class));
        var listing = oneSelect(context, directory::listWithServices);
        assertThat(listing.services()).extracting(item -> item.id()).contains(target);
        assertThat(listing.authorities()).extracting(item -> item.id()).contains(authority.getId());
        assertThat(listing.menuAuthorities()).isEmpty();
        var live = oneSelect(context, () -> sessions.authorization(user));
        assertThat(live.access()).isEqualTo(oneSelect(context, () -> access.findUserAccess(user)));
        var cached = oneSelect(context, access::findAllRoleAuthorizations);
        assertThat(cached).filteredOn(item -> item.roleId() == role).containsExactlyElementsOf(live.roles());
        assertThat(live.roles().getFirst().authorityCodes()).containsExactly("snapshot-edit");
        assertThat(live.roles().getFirst().dataPermissions()).containsExactly(DataPermissionEnum.BLOG_VIEW_ALL);
        assertThat(cached).filteredOn(item -> item.roleId() == other)
            .singleElement().satisfies(item -> assertThat(item.authorityCodes()).isEmpty());
        assertThat(access.findUserAccess(-1L).exists()).isFalse();
        assertThat(context.getBean(AuthorityReader.class).assignments(menu, 0, 1))
            .anyMatch(item -> item.authorityId().equals(authority.getId()) && item.selected());
        var menuReader = new JpaMenuReader(menus, context.getBean(DataSource.class));
        assertThat(oneSelect(context, menuReader::navigationByRole).get("snapshot-editor"))
            .extracting(item -> item.id()).containsExactly(menu);
        jdbc.update("UPDATE m_menu SET status = 0 WHERE id = ?", menu);
        var login = oneSelect(context, () -> sessions.login("snapshot-login")).orElseThrow();
        assertThat(login.enabledRole()).isTrue();
        assertThat(login.nickname()).isEqualTo("nickname");
        assertThat(login.avatar()).isEqualTo("avatar");
        assertThat(login.menus()).extracting(item -> item.id()).containsExactly(menu);
        assertThat(login.authorityCodes()).containsExactly("snapshot-edit");
        assertThat(oneSelect(context, () -> sessions.login("missing-snapshot"))).isEmpty();
        jdbc.update("UPDATE m_authority SET status = 1 WHERE id = ?", authority.getId());
        assertThat(sessions.authorization(user).roles().getFirst().authorityCodes()).isEmpty();
        jdbc.update("UPDATE m_role SET status = 1 WHERE id = ?", role);
        var revoked = oneSelect(context, () -> sessions.login("snapshot-login")).orElseThrow();
        assertThat(revoked.enabledRole()).isFalse();
        assertThat(revoked.menus()).isEmpty();
        assertThat(revoked.authorityCodes()).isEmpty();
        assertThat(menuReader.navigationByRole()).doesNotContainKey("snapshot-editor");
    }

    private TransactionTemplate repeatableRead() {
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        return tx;
    }

    @Test
    void outboxHintsOnlyFollowCommittedWrites() {
        var hints = new java.util.ArrayList<OutboxProducer>();
        var store = new OutboxStoreAdapter(outbox, hints::add);
        transaction.executeWithoutResult(tx -> {
            store.insert("hint-rollback", OutboxProducer.USER, "USER", "1", "update", "{}");
            tx.setRollbackOnly();
        });
        transaction.executeWithoutResult(tx -> {
            store.insert("hint-commit", OutboxProducer.BLOG, "BLOG", "2", "update", "{}");
            assertThat(hints).isEmpty();
        });
        assertThat(hints).containsExactly(OutboxProducer.BLOG);
        jdbc.update("DELETE FROM m_outbox_event WHERE event_id = 'hint-commit'");
    }

    @Test
    void outboxSchemaDeclaresDedicatedIndexes() {
        List<String> indexNames =
            jdbc.query("SHOW INDEX FROM m_outbox_event", (rs, rowNum) -> rs.getString("Key_name"));

        assertThat(indexNames)
            .contains("idx_outbox_poll", "idx_outbox_aggregate", "idx_outbox_manage");
    }

    @Test
    void outboxPollingPlanAvoidsFullTableScans() {
        seedBacklog();
        LocalDateTime polledAt = NOW.plusDays(1);

        SQL.clear();
        outbox.findReady(OutboxProducer.BLOG, polledAt, PageRequest.ofSize(50));
        String sql = SQL.lastMatching(statement -> statement.toLowerCase().contains("m_outbox_event"));

        List<PlanRow> plan = explain(sql, OutboxProducer.BLOG.name(), polledAt, 50);

        assertThat(plan).noneMatch(row -> "ALL".equalsIgnoreCase(row.type()));
        assertThat(plan.stream().map(PlanRow::key).toList())
            .contains("idx_outbox_poll", "idx_outbox_aggregate");
    }

    @Test
    void outboxManagementLookupUsesEventIndex() {
        seedBacklog();

        SQL.clear();
        outboxStore.manage("missing-event", OutboxProducer.BLOG, "pause");
        String sql =
            SQL.lastMatching(
                statement ->
                    statement.toLowerCase().startsWith("update")
                        && statement.toLowerCase().contains("m_outbox_event"));

        List<PlanRow> plan = explain(sql, "missing-event", OutboxProducer.BLOG.name());

        assertThat(plan).noneMatch(row -> "ALL".equalsIgnoreCase(row.type()));
        assertThat(plan.stream().map(PlanRow::key).toList()).contains("idx_outbox_manage");
    }

    @Test
    void earlierPendingEventBlocksLaterReadyEventsOfTheSameAggregate() {
        jdbc.update("DELETE FROM m_outbox_event WHERE producer = ?", OutboxProducer.USER.name());
        transaction.executeWithoutResult(
            status -> {
                outbox.save(event("blocked-1", OutboxProducer.USER, "blocked", "PAUSED"));
                outbox.save(event("blocked-2", OutboxProducer.USER, "blocked", "READY"));
                outbox.save(event("free-1", OutboxProducer.USER, "free", "READY"));
                outbox.save(event("paused-only", OutboxProducer.USER, "paused", "PAUSED"));
            });

        List<OutboxEventEntity> ready =
            outbox.findReady(OutboxProducer.USER, NOW.plusDays(1), PageRequest.ofSize(50));

        assertThat(ready.stream().map(OutboxEventEntity::getEventId).toList())
            .containsExactly("free-1");
    }

    @Test
    void roleDeletionRemovesEveryRelatedRowThroughBulkDeletes() {
        Long firstRole = roles.save(role("A")).getId();
        Long secondRole = roles.save(role("B")).getId();
        Long untouchedRole = roles.save(role("C")).getId();
        transaction.executeWithoutResult(
            status -> {
                userRoles.saveAll(
                    List.of(
                        userRole(1L, firstRole),
                        userRole(2L, secondRole),
                        userRole(3L, untouchedRole)));
                roleMenus.saveAll(
                    List.of(roleMenu(firstRole, 11L), roleMenu(secondRole, 12L), roleMenu(untouchedRole, 13L)));
                dataPermissions.saveAll(
                    List.of(
                        dataPermission(firstRole),
                        dataPermission(secondRole),
                        dataPermission(untouchedRole)));
            });

        var wrapper =
            new RoleWrapper(
                roles, roleMenus, userRoles, dataPermissions, mock(AuthCacheEvictionOutbox.class));
        transaction.executeWithoutResult(
            status -> wrapper.delete(List.of(firstRole, secondRole), List.of("A", "B")));

        assertThat(count("SELECT COUNT(*) FROM m_role WHERE id IN (?, ?)", firstRole, secondRole)).isZero();
        assertThat(
                count(
                    "SELECT COUNT(*) FROM m_user_role WHERE role_id IN (?, ?)", firstRole, secondRole))
            .isZero();
        assertThat(
                count(
                    "SELECT COUNT(*) FROM m_role_menu WHERE role_id IN (?, ?)", firstRole, secondRole))
            .isZero();
        assertThat(
                count(
                    "SELECT COUNT(*) FROM m_role_data_permission WHERE role_id IN (?, ?)",
                    firstRole,
                    secondRole))
            .isZero();
        assertThat(count("SELECT COUNT(*) FROM m_role WHERE id = ?", untouchedRole)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM m_user_role WHERE role_id = ?", untouchedRole))
            .isEqualTo(1);
    }

    @Test
    void roleMenuReplacementDeletesOldRowsAndStoresNewOnes() {
        Long roleId = roles.save(role("D")).getId();
        transaction.executeWithoutResult(
            status -> roleMenus.saveAll(List.of(roleMenu(roleId, 21L))));
        var wrapper = new RoleMenuWrapper(roleMenus, mock(AuthCacheEvictionOutbox.class));

        transaction.executeWithoutResult(
            status -> wrapper.saveMenu(
                roleId, "D", List.of(new RoleMenu(null, roleId, 22L, null, null))));

        List<Long> menuIds =
            jdbc.queryForList(
                "SELECT menu_id FROM m_role_menu WHERE role_id = ?", Long.class, roleId);
        assertThat(menuIds).containsExactly(22L);
    }

    @Test
    void menuWritePreparationAndSubtreeUpdateAreEachOneStatement() {
        var parent = menus.save(menu(null, "hide-parent"));
        var a = menus.save(menu(parent.getId(), "hide-a"));
        var b = menus.save(menu(parent.getId(), "hide-b"));
        var role = roles.save(role("menu-preparation"));
        var reader = new JpaMenuReader(menus, context.getBean(DataSource.class));
        var prepared = oneSelect(context, reader::prepare);
        assertThat(prepared.roleIds()).contains(role.getId());
        assertThat(prepared.roleCodes()).contains(role.getCode());
        var ids = prepared.nodes().stream().filter(n -> n.parentId() == parent.getId()).map(n -> n.id()).toList();
        assertThat(ids).containsExactlyInAnyOrder(a.getId(), b.getId());
        var writer = new RoleMenuAuthorityWrapper(menus, menuAuthorities, roleMenus, mock(AuthCacheEvictionOutbox.class));
        jdbc.update("UPDATE m_menu SET status = 0 WHERE parent_id = ?", parent.getId());
        SQL.clear();
        transaction.executeWithoutResult(tx -> writer.saveMenu(UserPersistenceConvertor.toDomain(parent),
            ids, prepared.roleIds(), prepared.roleCodes()));
        assertThat(SQL.statements()).hasSize(2).allMatch(sql -> sql.startsWith("update"));
        assertThat(menus.findAllById(ids)).allMatch(node -> node.getStatus() == 1);
    }

    @Test
    void menuDeletionRemovesRelatedRowsWithoutSelectingEntities() {
        Long menuId = menus.save(menu(null, "delete-me")).getId();
        Long roleId = roles.save(role("E")).getId();
        transaction.executeWithoutResult(
            status -> {
                roleMenus.saveAll(List.of(roleMenu(roleId, menuId)));
                menuAuthorities.saveAll(List.of(new MenuAuthorityEntity(null, menuId, 55L, null, null)));
            });

        var wrapper =
            new RoleMenuAuthorityWrapper(
                menus, menuAuthorities, roleMenus, mock(AuthCacheEvictionOutbox.class));
        SQL.clear();
        transaction.executeWithoutResult(
            status -> wrapper.deleteMenu(menuId, List.of(roleId), List.of("E")));

        assertThat(SQL.statements()).hasSize(3)
            .allMatch(sql -> sql.toLowerCase().startsWith("delete"));

        assertThat(count("SELECT COUNT(*) FROM m_menu WHERE id = ?", menuId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM m_role_menu WHERE menu_id = ?", menuId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM m_menu_authority WHERE menu_id = ?", menuId)).isZero();
    }

    @Test
    void serviceChangesRefreshRoutesAndGuardLogicalReferences() {
        var events = new OutboxServiceImpl(outboxStore, event -> {
            var eviction = (AuthCacheEvictMessage) event;
            assertThat(eviction.evictRoutes()).isTrue();
            assertThat(eviction.evictMenus()).isFalse();
            return "{}";
        });
        var cache = new AuthCacheEvictionOutbox(events);
        var store = new JpaServiceStore(services, cache);
        var reader = context.getBean(AuthorityReader.class);
        var writer = new MenuAuthorityWrapper(menuAuthorities, authorities, services, cache);
        long before = outbox.count();
        transaction.executeWithoutResult(tx ->
            store.saveOrUpdate(new RouteService(null, "chat", "old.test", 9000)));
        Long id = store.findAll().stream().filter(s -> s.name().equals("chat")).findFirst().orElseThrow().id();
        var authority = UserPersistenceConvertor.toDomain(new AuthorityEntity(
            null, "chat-room", "", "ws", "GET", "/chat/*", id, NOW, NOW, 1, 0));
        transaction.executeWithoutResult(tx -> writer.saveAuthorityEntity(authority, List.of()));
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> store.deleteUnused(id)))
            .isInstanceOf(BaseException.class);
        var changed = new RouteService(id, "chat", "new.test", 9100);
        transaction.executeWithoutResult(tx -> store.saveOrUpdate(changed));
        assertThat(outbox.count()).isEqualTo(before + 3);

        var routes = oneSelect(context, () -> reader.findRoutesByStatus(0));
        assertThat(oneSelect(context, reader::export).services()).contains(changed);
        var route = routes.stream().filter(r -> r.authority().code().equals("chat-room")).findFirst().orElseThrow();
        assertThat(route.service()).isEqualTo(changed);
        assertThat(count("""
            SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema = DATABASE()
            AND table_name = 'm_authority' AND referenced_table_name = 'm_service'
            """)).isZero();
        transaction.executeWithoutResult(tx -> writer.deleteAuthorities(List.of(route.authority().id()), List.of()));
        transaction.executeWithoutResult(tx -> store.deleteUnused(id));
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx ->
            writer.saveAuthorityEntity(authority, List.of()))).isInstanceOf(BaseException.class);
        assertThat(outbox.count()).isEqualTo(before + 5);
    }

    @Test
    void concurrentDeleteAndRouteCreationCannotLeaveAnOrphan() throws Exception {
        var cache = new AuthCacheEvictionOutbox(new OutboxServiceImpl(outboxStore, event -> "{}"));
        var store = new JpaServiceStore(services, cache);
        var writer = new MenuAuthorityWrapper(menuAuthorities, authorities, services, cache);
        Long id = services.save(new RouteServiceEntity("race", "race.test", 9000)).getId();
        var authority = UserPersistenceConvertor.toDomain(new AuthorityEntity(
            null, "race", "", "http", "GET", "/race", id, NOW, NOW, 1, 0));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var create = executor.submit(() -> {
                start.await();
                return attemptWrite(() -> writer.saveAuthorityEntity(authority, List.of()));
            });
            var delete = executor.submit(() -> {
                start.await();
                return attemptWrite(() -> store.deleteUnused(id));
            });
            start.countDown();
            assertThat(create.get(10, TimeUnit.SECONDS)).isNotEqualTo(delete.get(10, TimeUnit.SECONDS));
            assertThat(services.existsById(id)).isEqualTo(create.get());
            assertThat(count("SELECT COUNT(*) FROM m_authority WHERE service_id = ?", id))
                .isEqualTo(create.get() ? 1 : 0);
        }
    }

    private static boolean attemptWrite(Runnable write) {
        try {
            transaction.executeWithoutResult(tx -> write.run());
            return true;
        } catch (BaseException conflict) {
            return false;
        }
    }

    @Test
    void loginDeliveryOnlyAdvancesTheTimestampForTheOriginalAccount() {
        Long id = users.save(user("login-delivery", NOW)).getId();
        jdbc.update("UPDATE m_user SET username = ?, email = ?, last_login = NULL WHERE id = ?",
            "renamed", "renamed@example.test", id);
        Long replacement = users.save(user("login-delivery", NOW)).getId();
        var latest = NOW.plusHours(2);
        transaction.executeWithoutResult(tx -> users.recordLoginTime(id, latest));
        transaction.executeWithoutResult(tx -> {
            users.recordLoginTime(id, latest);
            users.recordLoginTime(id, NOW.plusHours(1));
            users.recordLoginTime(-1L, latest);
        });
        assertThat(users.findById(id).orElseThrow().getLastLogin()).isEqualTo(latest);
        assertThat(users.findById(replacement).orElseThrow().getLastLogin()).isEqualTo(NOW);
    }

    @Test
    void accountPreparationUsesOneReadAndProfileUpdatesCannotReplayOldSecretsOrClearLocks() {
        var views = new JdbcAccountViewReader(context.getBean(DataSource.class));
        var role = roles.save(role("profile-test"));
        var codes = List.of(role.getCode());
        assertThat(oneSelect(context, () -> views.prepareUser(null, "profile-test", codes)).id()).isNull();
        var account = users.save(user("profile-test", NOW));
        var id = account.getId();
        var existing = oneSelect(context, () -> views.prepareUser(null, "profile-test", codes));
        assertThat(existing.roleIds()).containsExactly(role.getId());
        assertThat(oneSelect(context, () -> views.prepareUser(id, null, codes))).isEqualTo(existing);
        var writer = new UserRoleWrapper(users, userRoles, mock(AuthCacheEvictionOutbox.class),
            mock(UserDeletionOutbox.class));
        var edit = new User(id, account.getUsername(), "edited", account.getAvatar(), account.getEmail(),
            account.getPhone(), null, 0, null, null, null, null);
        jdbc.update("UPDATE m_user SET password = 'changed' WHERE id = ?", id);
        transaction.executeWithoutResult(tx -> writer.saveOrUpdate(edit, existing, null));
        assertThat(users.findById(id).orElseThrow().getPassword()).isEqualTo("changed");
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> writer.saveOrUpdate(edit, existing, null)))
            .isInstanceOf(BaseException.class);
        var beforeLock = views.prepareUser(id, null, codes);
        transaction.executeWithoutResult(tx -> users.lockAfterPasswordFailures(id, 0, 1, 900));
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> writer.saveOrUpdate(edit, beforeLock, null)))
            .isInstanceOf(BaseException.class);
        var locked = views.prepareUser(id, null, codes);
        assertThat(locked.lockedUntil()).isNotNull();
        transaction.executeWithoutResult(tx -> writer.saveOrUpdate(edit.withStatus(1), locked, null));
        assertThat(views.prepareUser(id, null, codes).lockedUntil()).isEqualTo(locked.lockedUntil());
    }

    @Test
    void preparedUpdatesOnlyWritePreserveCreatedAndDoNotOverwriteNewLoginTime() {
        UserEntity stored = users.save(user("update", NOW));
        User prepared = new User(stored.getId(), "updated-user", "edited", stored.getAvatar(),
            stored.getEmail(), stored.getPhone(), stored.getPassword(), 0, null,
            NOW.minusYears(1), NOW.minusYears(1), NOW.minusYears(1));
        RoleEntity role = roles.save(role("update-role"));
        MenuEntity menu = menus.save(menu(null, "update-menu"));
        Long serviceId = services.save(new RouteServiceEntity("update", "update.test", 8080)).getId();
        AuthorityEntity authority = authorities.save(new AuthorityEntity(null, "update-authority",
            "remark", "http", "GET", "/test", serviceId, NOW, NOW, 0, 0));
        transaction.executeWithoutResult(status -> users.recordLoginTime(stored.getId(), NOW.plusHours(1)));
        var events = new OutboxServiceImpl(outboxStore, event -> "{}");
        var cache = new AuthCacheEvictionOutbox(events);
        var userWriter = new UserRoleWrapper(users, userRoles, cache, mock(UserDeletionOutbox.class));
        var roleWriter = new RoleWrapper(roles, roleMenus, userRoles, dataPermissions, cache);
        var menuWriter = new RoleMenuAuthorityWrapper(menus, menuAuthorities, roleMenus, cache);
        var authorityWriter = new MenuAuthorityWrapper(menuAuthorities, authorities, services, cache);
        SQL.clear();

        transaction.executeWithoutResult(status -> {
            userWriter.saveOrUpdate(prepared, new UserPreparation(stored.getId(), 0, null, NOW, List.of()), null);
            roleWriter.saveOrUpdate(UserPersistenceConvertor.toDomain(role).withRemark("edited"), role.getCode(), List.of());
            menuWriter.saveMenu(UserPersistenceConvertor.toDomain(menu).withStatus(0), List.of(), List.of(), List.of());
            authorityWriter.saveAuthorityEntity(UserPersistenceConvertor.toDomain(authority), List.of());
        });

        assertThat(SQL.statements()).noneMatch(sql -> sql.toLowerCase().startsWith("select"));
        UserEntity updated = users.findById(stored.getId()).orElseThrow();
        assertThat(updated.getNickname()).isEqualTo("edited");
        assertThat(updated.getCreated()).isEqualTo(NOW);
        assertThat(updated.getUpdated()).isAfter(NOW);
        assertThat(updated.getLastLogin()).isEqualTo(NOW.plusHours(1));
        RoleEntity updatedRole = roles.findById(role.getId()).orElseThrow();
        assertThat(updatedRole.getRemark()).isEqualTo("edited");
        assertThat(updatedRole.getCreated()).isEqualTo(NOW);
        assertThat(updatedRole.getUpdated()).isAfter(NOW);
        assertThat(menus.findById(menu.getId()).orElseThrow().getUpdated()).isAfter(NOW);
        assertThat(authorities.findById(authority.getId()).orElseThrow().getUpdated()).isAfter(NOW);
    }

    @Test
    void outboxFailureAndMissingUpdateTargetRollBackPreparedWrites() {
        UserEntity stored = users.save(user("rollback", NOW));
        userRoles.save(userRole(stored.getId(), 12345L));
        var events = new OutboxServiceImpl(outboxStore, event -> "{}");
        var writer = new UserRoleWrapper(users, userRoles, new AuthCacheEvictionOutbox(events),
            mock(UserDeletionOutbox.class));
        var failing = new AuthCacheEvictionOutbox(new OutboxServiceImpl(outboxStore, event -> {
            throw new IllegalStateException("outbox unavailable");
        }));
        var failingWriter = new UserRoleWrapper(users, userRoles, failing, mock(UserDeletionOutbox.class));
        User prepared = UserPersistenceConvertor.toDomain(stored).withStatus(1);
        long count = outbox.count();
        var expected = new UserPreparation(stored.getId(), 0, null, NOW, List.of());
        var released = new AtomicBoolean();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            failingWriter.saveOrUpdate(prepared, expected, () -> released.set(true));
        })).isInstanceOf(IllegalStateException.class).hasMessage("outbox unavailable");

        assertThat(released).isTrue();
        assertThat(users.findById(stored.getId()).orElseThrow().getStatus()).isZero();
        assertThat(count("SELECT COUNT(*) FROM m_user_role WHERE user_id = ? AND role_id = ?",
            stored.getId(), 12345L)).isOne();
        assertThat(outbox.count()).isEqualTo(count);
        User missing = prepared.withId(Long.MAX_VALUE);
        var absent = new UserPreparation(missing.id(), 0, null, NOW, List.of());
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> writer.saveOrUpdate(missing, absent, null)))
            .isInstanceOf(BaseException.class);
        assertThat(outbox.count()).isEqualTo(count);
    }

    @Test
    void passwordLockUsesDatabaseTimeAndOnlyOneConcurrentAttemptSucceeds() throws Exception {
        UserEntity stored = users.save(user("password-lock", NOW));
        LocalDateTime before = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(6)", LocalDateTime.class);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> {
                start.await();
                return transaction.execute(status -> users.lockAfterPasswordFailures(stored.getId(), 0, 1, 900));
            });
            var second = executor.submit(() -> {
                start.await();
                return transaction.execute(status -> users.lockAfterPasswordFailures(stored.getId(), 0, 1, 900));
            });
            start.countDown();
            assertThat(first.get() + second.get()).isEqualTo(1);
        }
        LocalDateTime after = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(6)", LocalDateTime.class);
        UserEntity locked = users.findById(stored.getId()).orElseThrow();
        assertThat(locked.getStatus()).isEqualTo(1);
        assertThat(locked.getPasswordLockedUntil()).isBetween(before.plusSeconds(900), after.plusSeconds(900));
        transaction.executeWithoutResult(status ->
            assertThat(users.unlockExpiredPasswordLocks(List.of(stored.getId()), 1, 0)).isZero());
        jdbc.update("UPDATE m_user SET password_locked_until = CURRENT_TIMESTAMP - INTERVAL 1 SECOND WHERE id = ?",
            stored.getId());
        assertThat(users.findExpiredPasswordLockIds(1, 100)).contains(stored.getId());
        transaction.executeWithoutResult(status -> {
            assertThat(users.unlockExpiredPasswordLocks(List.of(stored.getId()), 1, 0)).isEqualTo(1);
            assertThat(users.unlockExpiredPasswordLocks(List.of(stored.getId()), 1, 0)).isZero();
        });
        UserEntity manual = users.save(user("manual-lock", NOW));
        jdbc.update("UPDATE m_user SET status = 1 WHERE id = ?", manual.getId());
        transaction.executeWithoutResult(status ->
            assertThat(users.unlockExpiredPasswordLocks(List.of(manual.getId()), 1, 0)).isZero());
    }

    @Test
    void renameConflictsWithASecondWriterUsingTheSamePreparedCode() {
        var role = roles.save(role("case-sensitive-rename"));
        var changes = new AuthCacheEvictionOutbox(new OutboxServiceImpl(outboxStore, event -> "{}"));
        var writer = new RoleWrapper(roles, roleMenus, userRoles, dataPermissions, changes);
        var prepared = UserPersistenceConvertor.toDomain(role);
        var first = new wiki.chiu.micro.user.domain.Role(prepared.id(), prepared.name(),
            "CASE-SENSITIVE-RENAME", null, prepared.created(), prepared.updated(), prepared.status());
        var second = new wiki.chiu.micro.user.domain.Role(prepared.id(), prepared.name(),
            "second-rename", null, prepared.created(), prepared.updated(), prepared.status());
        long before = outbox.count();
        transaction.executeWithoutResult(tx ->
            writer.saveOrUpdate(first, prepared.code(), List.of(prepared.code(), first.code())));
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx ->
            writer.saveOrUpdate(second, prepared.code(), List.of(prepared.code(), second.code()))))
            .isInstanceOf(BaseException.class);
        assertThat(roles.findById(role.getId()).orElseThrow().getCode()).isEqualTo(first.code());
        assertThat(outbox.count()).isEqualTo(before + 1);
    }

    @Test
    void foreignKeysRejectAStaleChildInsertAndProtectANewlyCreatedChild() {
        var parent = menus.save(menu(null, "concurrent-parent"));
        menus.deleteById(parent.getId());
        assertThatThrownBy(() -> menus.saveAndFlush(menu(parent.getId(), "orphan-menu")))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        var remaining = menus.save(menu(null, "remaining-parent"));
        menus.saveAndFlush(menu(remaining.getId(), "new-child"));
        assertThatThrownBy(() -> menus.deleteAllByIdInBatch(List.of(remaining.getId())))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        var role = roles.save(role("deleted-permission-role"));
        roles.deleteById(role.getId());
        assertThatThrownBy(() -> dataPermissions.saveAndFlush(dataPermission(role.getId())))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void outboxCountsUseOneStatementForBothStates() {
        var paused = outbox.save(event("counts-resume", OutboxProducer.BLOG, "counts", "PAUSED"));
        var before = outboxStore.status(OutboxProducer.BLOG);
        assertThat(outbox.resume(paused.getEventId(), OutboxProducer.BLOG, LocalDateTime.now())).isEqualTo(1);
        SQL.clear();
        var after = outboxStore.status(OutboxProducer.BLOG);
        assertThat(SQL.statements()).hasSize(1);
        assertThat(after.ready()).isEqualTo(before.ready() + 1);
        assertThat(after.paused()).isEqualTo(before.paused() - 1);
    }

    @Test
    void lockCountersReflectOnlyCommittedTransitions() {
        var user = users.save(user("lock-rollback", NOW));
        var metrics = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var writer = new UserIdentityWrapper(users, mock(AuthCacheEvictionOutbox.class),
            java.time.Duration.ofMinutes(15), metrics);
        var locked = metrics.get("megalith.user.password.locked").counter();
        var unlocked = metrics.get("megalith.user.password.unlocked").counter();
        transaction.executeWithoutResult(tx -> {
            writer.lockAfterPasswordFailures(user.getId());
            assertThat(locked.count()).isZero();
            tx.setRollbackOnly();
        });
        assertThat(locked.count()).isZero();
        transaction.executeWithoutResult(tx -> writer.lockAfterPasswordFailures(user.getId()));
        assertThat(locked.count()).isOne();
        jdbc.update("UPDATE m_user SET password_locked_until = CURRENT_TIMESTAMP - INTERVAL 1 SECOND WHERE id = ?",
            user.getId());
        transaction.executeWithoutResult(tx -> {
            writer.unlockExpired(List.of(user.getId()));
            tx.setRollbackOnly();
        });
        assertThat(unlocked.count()).isZero();
        transaction.executeWithoutResult(tx -> writer.unlockExpired(List.of(user.getId())));
        assertThat(unlocked.count()).isOne();
    }

    @Test
    void paginationBreaksCreationTimeTiesByIdAndKeepsMenuAssignments() {
        var created = LocalDateTime.of(1900, 1, 1, 0, 0);
        List<Long> ids = new java.util.ArrayList<>();
        List<Long> roleIds = new java.util.ArrayList<>();
        for (int index = 0; index < 4; index++) {
            ids.add(users.save(user("page-" + index, created)).getId());
            roleIds.add(roles.save(new RoleEntity(null, "page-" + index, "page-" + index,
                "remark", created, created, 0)).getId());
        }
        var views = new JdbcAccountViewReader(context.getBean(DataSource.class));
        userRoles.save(userRole(ids.getFirst(), roleIds.getFirst()));
        userRoles.save(userRole(ids.getFirst(), roleIds.getLast()));
        dataPermissions.save(dataPermission(roleIds.getFirst()));
        roles.save(role("page-disabled"));
        var combined = oneSelect(context, () -> views.usersWithRoles(1, 2));
        assertThat(combined.roles()).extracting(option -> option.code())
            .contains("page-0", "page-1", "page-2", "page-3").doesNotContain("page-disabled");
        assertThat(combined.roles()).filteredOn(option -> option.code().equals("page-1"))
            .extracting(option -> option.name()).containsExactly("page-1");
        var empty = oneSelect(context, () -> views.usersWithRoles(999, 2));
        assertThat(empty.users().content()).isEmpty();
        assertThat(empty.roles()).containsExactlyInAnyOrderElementsOf(combined.roles());
        var firstUsers = oneSelect(context, () -> views.users(1, 2));
        assertThat(combined.users()).isEqualTo(firstUsers);
        assertThat(firstUsers.content()).extracting(v -> v.user().id()).containsExactlyElementsOf(ids.subList(0, 2));
        assertThat(views.users(2, 2).content()).extracting(v -> v.user().id()).containsExactlyElementsOf(ids.subList(2, 4));
        assertThat(views.user(ids.getFirst()).orElseThrow().roles()).containsExactly("page-0", "page-3");
        assertThat(views.users(999, 2).totalElements()).isEqualTo(users.count());
        var firstRoles = oneSelect(context, () -> views.roles(1, 2));
        assertThat(firstRoles.content()).extracting(v -> v.role().id()).containsExactlyElementsOf(roleIds.subList(0, 2));
        assertThat(views.roles(2, 2).content()).extracting(v -> v.role().id()).containsExactlyElementsOf(roleIds.subList(2, 4));
        assertThat(views.role(roleIds.getFirst()).orElseThrow().dataPermissions()).containsExactly(DataPermissionEnum.BLOG_VIEW_ALL);
        assertThat(views.roles(999, 2).totalElements()).isEqualTo(roles.count());
        roleMenus.save(roleMenu(roleIds.getFirst(), 99L));
        var latest = LocalDateTime.of(2035, 10, 26, 12, 0);
        jdbc.update("UPDATE m_role_menu SET updated = ? WHERE role_id = ?", latest, roleIds.getFirst());
        roleMenus.save(new RoleMenuEntity(null, roleIds.getFirst(), 98L, null, null));
        assertThat(views.roles(1, 2).content().getFirst().role().updated()).isEqualTo(latest);
        var menuReader = new JpaMenuReader(menus, context.getBean(DataSource.class));
        var assignments = oneSelect(context, () -> menuReader.assignments(roleIds.getFirst()));
        assertThat(assignments.roleMenus()).extracting(RoleMenu::menuId).containsExactlyInAnyOrder(98L, 99L);
        assertThat(menuReader.export().roleMenus()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(new JpaRoleReader(roles, context.getBean(DataSource.class)).export().roles()).hasSize((int) roles.count());
    }

    private UserEntity user(String username, LocalDateTime created) {
        return new UserEntity(null, username, "nickname", "avatar", username + "@example.com", null,
            "hashed-password", 0, null, created, created, created);
    }

    private void seedBacklog() {
        Integer existing =
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM m_outbox_event WHERE event_id = ?",
                Integer.class,
                "seed-1");
        if (existing != null && existing > 0) {
            return;
        }
        jdbc.execute(
            """
                INSERT INTO m_outbox_event
                    (event_id, producer, aggregate_type, aggregate_id, event_type, payload,
                     state, attempts, available_at, created_at)
                SELECT CONCAT('seed-', seq), 'BLOG', 'BLOG', CONCAT('agg-', seq DIV 4),
                       'BlogChangedMessage', '{}', IF(seq % 97 = 0, 'PAUSED', 'READY'), 0,
                       NOW(6), NOW(6)
                FROM seq_1_to_20000
                """);
        jdbc.execute("ANALYZE TABLE m_outbox_event");
    }

    private List<PlanRow> explain(String sql, Object... parameters) {
        return jdbc.query(
            "EXPLAIN " + sql,
            statement -> {
                for (int index = 0; index < parameters.length; index++) {
                    statement.setObject(index + 1, parameters[index]);
                }
            },
            (rs, rowNum) ->
                new PlanRow(
                    rs.getString("select_type"),
                    rs.getString("table"),
                    rs.getString("type"),
                    rs.getString("key")));
    }

    private int count(String sql, Object... parameters) {
        Integer value = jdbc.queryForObject(sql, Integer.class, parameters);
        return value == null ? 0 : value;
    }

    private static OutboxEventEntity event(
        String eventId, OutboxProducer producer, String aggregateId, String state) {
        var entity = new OutboxEventEntity();
        entity.setEventId(eventId);
        entity.setProducer(producer);
        entity.setAggregateType("BLOG");
        entity.setAggregateId(aggregateId);
        entity.setEventType("BlogChangedMessage");
        entity.setPayload("{}");
        entity.setState(state);
        entity.setAttempts(0);
        entity.setAvailableAt(NOW);
        entity.setCreatedAt(NOW);
        return entity;
    }

    private static RoleEntity role(String code) {
        return new RoleEntity(null, "role-" + code, code, "remark", NOW, NOW, 1);
    }

    private static UserRoleEntity userRole(Long userId, Long roleId) {
        return new UserRoleEntity(null, userId, roleId, NOW, NOW);
    }

    private static RoleMenuEntity roleMenu(Long roleId, Long menuId) {
        return new RoleMenuEntity(null, roleId, menuId, NOW, NOW);
    }

    private static RoleDataPermissionEntity dataPermission(Long roleId) {
        return new RoleDataPermissionEntity(roleId, DataPermissionEnum.BLOG_VIEW_ALL);
    }

    private static MenuEntity menu(Long parentId, String name) {
        return new MenuEntity(
            null, parentId, "title-" + name, name, "/url", "comp", 1, "icon", 1, 1, NOW, NOW);
    }

    private record PlanRow(String selectType, String table, String type, String key) {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({JdbcSessionReader.class, JpaAuthorityReader.class})
    @EnableJpaRepositories(
        basePackages = {
            "wiki.chiu.micro.user.adapter.out.persistence.repository",
            "wiki.chiu.micro.common.outbox.adapter.out.persistence.repository"
        })
    static class PersistenceConfiguration {

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(
                "jdbc:mariadb://"
                    + DATABASE.getHost()
                    + ":"
                    + DATABASE.getMappedPort(3306)
                    + "/user_test",
                "root",
                "test-password");
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(
                "wiki.chiu.micro.user.adapter.out.persistence.entity",
                "wiki.chiu.micro.common.outbox.adapter.out.persistence.entity");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(
                Map.of(
                    "hibernate.hbm2ddl.auto",
                    "create-drop",
                    "hibernate.session_factory.statement_inspector",
                    SQL));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
            return new JpaTransactionManager(entityManagerFactory);
        }
    }
}
