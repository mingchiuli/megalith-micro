package wiki.chiu.micro.blog.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static wiki.chiu.micro.ReadBudget.oneSelect;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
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
import tools.jackson.databind.json.JsonMapper;

import wiki.chiu.micro.SqlCapture;
import wiki.chiu.micro.blog.adapter.in.messaging.BlogMessageConvertor;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogDraftEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogDraftSensitiveContentEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogRevisionEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogRevisionSensitiveContentEntity;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogDraftRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogDraftSensitiveContentRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRevisionRepository;
import wiki.chiu.micro.blog.adapter.out.persistence.repository.BlogRevisionSensitiveContentRepository;
import wiki.chiu.micro.blog.application.model.BlogContentCommand;
import wiki.chiu.micro.blog.application.model.BlogDraftDeleteCommand;
import wiki.chiu.micro.blog.application.model.BlogDraftWriteCommand;
import wiki.chiu.micro.blog.application.model.BlogEventContext;
import wiki.chiu.micro.blog.application.model.BlogMaintenanceMode;
import wiki.chiu.micro.blog.application.model.BlogPublishCommand;
import wiki.chiu.micro.blog.application.model.BlogReadCount;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringReader;
import wiki.chiu.micro.blog.domain.Blog;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.common.enums.BlogOperateEnum;
import wiki.chiu.micro.common.enums.BlogRenderMode;
import wiki.chiu.micro.common.enums.BlogRevisionOrigin;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.message.BlogChangedMessage;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.OutboxStoreAdapter;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.repository.OutboxEventRepository;
import wiki.chiu.micro.common.outbox.adapter.out.serialization.JacksonOutboxEventSerializer;
import wiki.chiu.micro.common.outbox.application.model.OutboxStatus;
import wiki.chiu.micro.common.outbox.application.port.in.OutboxAdministration;
import wiki.chiu.micro.common.outbox.application.service.OutboxServiceImpl;
import wiki.chiu.micro.common.outbox.domain.OutboxProducer;

@Testcontainers(disabledWithoutDocker = true)
class BlogIndexQueriesIntegrationTest {
    private static final SqlCapture SQL = new SqlCapture();

    @Container
    private static final GenericContainer<?> DATABASE = databaseContainer();

    private static GenericContainer<?> databaseContainer() {
        GenericContainer<?> result = new GenericContainer<>(DockerImageName.parse("mariadb:12.3.2"));
        result.addEnv("MARIADB_DATABASE", "blog_test");
        result.addEnv("MARIADB_ROOT_PASSWORD", "test-password");
        result.addExposedPort(3306);
        return result;
    }

    @Test
    void spanWritesAreBoundedSkipUnchangedSetsAndRollBackWithTheDraft() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            var blogs = context.getBean(BlogRepository.class);
            var reader = context.getBean(BlogAuthoringReader.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var writer = new JpaBlogAuthoringAdapter(blogs, context.getBean(BlogRevisionRepository.class),
                context.getBean(BlogDraftRepository.class), context.getBean(BlogSpanWriter.class),
                new OutboxServiceImpl(new OutboxStoreAdapter(outbox, ignored -> {}), event -> "{}"),
                new BlogMaintenanceMode(false));
            var id = blogs.save(blog(0, 0)).getId();
            var all = java.util.stream.IntStream.range(0, 257)
                .mapToObj(i -> new BlogSensitiveSpan(i, i + 1, 3)).toList();
            var hundred = all.subList(0, 100);
            var reordered = new ArrayList<>(hundred.reversed());
            reordered.add(hundred.getFirst());
            record Step(List<BlogSensitiveSpan> spans, boolean version, int writes) {}
            for (var step : List.of(
                    new Step(List.of(), false, 3), new Step(hundred, false, 4),
                    new Step(reordered, false, 3), new Step(hundred, true, 5),
                    new Step(all.subList(1, 101), false, 5), new Step(hundred, true, 7),
                    new Step(all, true, 9),
                    new Step(List.of(), false, 4))) {
                var state = oneSelect(context, () -> reader.findWriteState(id, null)).orElseThrow();
                var command = new BlogDraftWriteCommand(state.identity(), state.draft(),
                    new BlogContentCommand("title", "desc", "x".repeat(300), "", BlogRenderMode.SENSITIVE_FILTER,
                        step.spans()), null, 42L, LocalDateTime.now());
                var versionId = tx.execute(status -> {
                    long before = writes(jdbc);
                    Long version = null;
                    if (step.version()) {
                        version = writer.saveDraftVersion(command, state.latestVersionNo() + 1).version().id();
                    } else {
                        writer.saveDraft(command);
                    }
                    assertThat(writes(jdbc) - before).as("spans=%s version=%s", step.spans().size(), step.version())
                        .isEqualTo(step.writes());
                    return version;
                });
                var stored = reader.findWriteState(id, versionId).orElseThrow();
                var expected = step.spans().stream().distinct().toList();
                assertThat(stored.draft().sensitiveContent()).containsExactlyInAnyOrderElementsOf(expected);
                if (step.version()) {
                    assertThat(stored.revision().sensitiveContent()).containsExactlyInAnyOrderElementsOf(expected);
                }
            }
            var before = reader.findWriteState(id, null).orElseThrow();
            long events = outbox.count();
            tx.executeWithoutResult(status -> {
                writer.saveDraftVersion(new BlogDraftWriteCommand(before.identity(), before.draft(),
                    new BlogContentCommand("dirty", "desc", "x".repeat(300), "", BlogRenderMode.SENSITIVE_FILTER, all),
                    null, 42L, LocalDateTime.now()), before.latestVersionNo() + 1);
                status.setRollbackOnly();
            });
            assertThat(reader.findWriteState(id, null)).contains(before);
            assertThat(outbox.count()).isEqualTo(events);
        }
    }

    // Hibernate's statement inspector cannot see JDBC inserts. Count both on the same connection.
    private static long writes(JdbcTemplate jdbc) {
        return jdbc.query("SHOW SESSION STATUS WHERE Variable_name IN "
                + "('Com_insert','Com_update','Com_update_multi','Com_delete','Com_delete_multi')",
            (row, index) -> row.getLong(2)).stream().mapToLong(Long::longValue).sum();
    }

    @Test
    void longDraftSurvivesVersionSaveDeletionAndRecoveryWithoutPublication() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var drafts = context.getBean(BlogDraftRepository.class);
            var spanWriter = context.getBean(BlogSpanWriter.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var json = JsonMapper.builder().build();
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(outbox, ignored -> {}),
                new JacksonOutboxEventSerializer(json));
            var mode = new BlogMaintenanceMode(false);
            var authoring = new JpaBlogAuthoringAdapter(blogs, revisions, drafts, spanWriter, events, mode);
            var writer = new BlogWrapper(blogs, revisions, drafts, spanWriter, events, mode);
            var reader = context.getBean(BlogAuthoringReader.class);
            var queries = queryAdapter(context);
            var id = blogs.save(blog(0, 0)).getId();
            assertThat(oneSelect(context, () -> queries.assetOwner(id)).orElseThrow().userId()).isEqualTo(42L);
            assertThat(queries.publishedOwner(id)).isEmpty();
            var state = reader.findIdentity(id).orElseThrow();
            var spans = List.of(new BlogSensitiveSpan(0, 3, 3));
            var content = new BlogContentCommand("test", "long", "文".repeat(12000), "",
                BlogRenderMode.SENSITIVE_FILTER, spans);
            tx.executeWithoutResult(t -> authoring.saveDraftVersion(new BlogDraftWriteCommand(
                state, null, content, null, 42L, LocalDateTime.now().minusDays(10)), 1));
            SQL.clear();
            var adminPage = queries.findAdminSnapshotsAfter(0, 10);
            assertThat(adminPage).hasSize(1);
            assertThat(adminPage.getFirst().publishedRevision()).isNull();
            assertThat(adminPage.getFirst().draft().sensitiveContent()).isEqualTo(spans);
            assertThat(SQL.statements()).hasSize(3).noneMatch(sql -> sql.contains("m_blog_revision"));
            var targets = oneSelect(context, () -> queries.findDeletionTargetsByIds(List.of(id)));
            tx.executeWithoutResult(t -> writer.deleteByIds(targets, new BlogEventContext(BlogOperateEnum.REMOVE, 42L)));
            var payload = outbox.findAll().stream().filter(e -> e.getEventType().equals("BlogChangedMessage"))
                .findFirst().orElseThrow().getPayload();
            var deleted = BlogMessageConvertor.toCommand(json.readValue(payload, BlogChangedMessage.class)).blog();
            assertThat(deleted.recovery().deletedAt()).isAfter(deleted.updated());
            var receipt = json.readValue(json.writeValueAsString(deleted), Blog.class);
            tx.executeWithoutResult(t -> writer.recoverDeletedBlog(receipt.withEventRevision(2L),
                new BlogEventContext(BlogOperateEnum.CREATE, 42L)));
            var restored = reader.findEditorState(id).orElseThrow();
            assertThat(restored.identity().historyGeneration()).isPositive();
            assertThat(restored.identity().collaborationEpoch()).isNotEqualTo(state.collaborationEpoch());
            assertThat(restored.published()).isNull();
            assertThat(restored.draft().content()).isEqualTo(content.content());
            assertThat(restored.draft().renderMode()).isEqualTo(BlogRenderMode.SENSITIVE_FILTER);
            assertThat(restored.draft().sensitiveContent()).isEqualTo(spans);
            assertThat(queries.publishedOwner(id)).isEmpty();
            assertThat(outbox.findAll().stream().filter(e -> e.getEventType().equals("BlogChangedMessage")))
                .hasSize(1);
        }
    }

    @Test
    void recoveryPreservesOfflinePublicationAndIndependentWorkingDraft() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var drafts = context.getBean(BlogDraftRepository.class);
            var draftSpans = context.getBean(BlogDraftSensitiveContentRepository.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var json = JsonMapper.builder().build();
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(outbox, ignored -> {}),
                new JacksonOutboxEventSerializer(json));
            var writer = new BlogWrapper(blogs, revisions, drafts, context.getBean(BlogSpanWriter.class),
                events, new BlogMaintenanceMode(false));
            var publishedAt = LocalDateTime.of(2026, 9, 1, 12, 0);
            var offlineAt = publishedAt.plusDays(1);
            var id = tx.execute(t -> {
                var article = blogs.save(new BlogEntity(null, 42L, publishedAt, 0L, null, publishedAt,
                    offlineAt, 0, 1L, 1L));
                article.setPublishedRevisionId(revisions.save(revision(article, 1)).getId());
                drafts.save(BlogDraftEntity.create(article.getId(), article.getPublishedRevisionId(),
                    "draft", "summary", "private", "", BlogRenderMode.SENSITIVE_FILTER, 42L, offlineAt));
                draftSpans.save(new BlogDraftSensitiveContentEntity(null, article.getId(), 0, 3, 3));
                return article.getId();
            });
            var targets = queryAdapter(context).findDeletionTargetsByIds(List.of(id));
            tx.executeWithoutResult(t -> writer.deleteByIds(targets, new BlogEventContext(BlogOperateEnum.REMOVE, 42L)));
            var payload = outbox.findAll().stream().filter(e -> e.getEventType().equals("BlogChangedMessage"))
                .findFirst().orElseThrow().getPayload();
            var receipt = BlogMessageConvertor.toCommand(json.readValue(payload, BlogChangedMessage.class)).blog();
            tx.executeWithoutResult(t -> writer.recoverDeletedBlog(receipt.withEventRevision(3L),
                new BlogEventContext(BlogOperateEnum.CREATE, 42L)));
            var restored = context.getBean(BlogAuthoringReader.class).findEditorState(id).orElseThrow();
            assertThat(restored.published().content()).isEqualTo("content");
            assertThat(restored.identity().offlineAt()).isEqualTo(offlineAt);
            assertThat(restored.identity().publishedAt()).isEqualTo(publishedAt);
            assertThat(restored.draft().newerThan(restored.identity())).isTrue();
            assertThat(restored.draft().content()).isEqualTo("private");
            assertThat(restored.draft().sensitiveContent()).containsExactly(new BlogSensitiveSpan(0, 3, 3));
        }
    }

    @Test
    void editorKeepsDraftTextAndSpansFromTheSameCommit() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var reader = context.getBean(BlogAuthoringReader.class);
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            Long id = context.getBean(BlogRepository.class).save(blog(0, 0)).getId();
            context.getBean(BlogDraftRepository.class).save(BlogDraftEntity.create(
                id, null, "draft", "description", "old text", "", BlogRenderMode.NORMAL, 42L, LocalDateTime.now()));
            context.getBean(BlogDraftSensitiveContentRepository.class)
                .save(new BlogDraftSensitiveContentEntity(null, id, 0, 2, 3));

            tx.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
            var state = tx.execute(ignored -> {
                var before = reader.findEditorState(id).orElseThrow();
                CompletableFuture.runAsync(() -> transactionallyReplaceDraft(context, jdbc, id))
                    .orTimeout(10, TimeUnit.SECONDS).join();
                assertThat(reader.findEditorState(id)).contains(before);
                return before;
            });

            assertThat(state.draft().content()).isEqualTo("old text");
            assertThat(state.draft().sensitiveContent()).containsExactly(new BlogSensitiveSpan(0, 2, 3));
            var updated = oneSelect(context, () -> reader.findEditorState(id)).orElseThrow().draft();
            assertThat(updated.content()).isEqualTo("new text");
            assertThat(updated.sensitiveContent()).containsExactly(new BlogSensitiveSpan(0, 6, 3));
        }
    }

    private void transactionallyReplaceDraft(AnnotationConfigApplicationContext context, JdbcTemplate jdbc, Long id) {
        new TransactionTemplate(context.getBean(PlatformTransactionManager.class)).executeWithoutResult(status -> {
            jdbc.update("UPDATE m_blog_draft SET content = 'new text' WHERE blog_id = ?", id);
            jdbc.update("UPDATE m_blog_draft_sensitive_content SET end_index = 6 WHERE blog_id = ?", id);
        });
    }

    @Test
    void cursorQueriesUseOnlyTheCurrentPublishedRevision() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var transaction =
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

            var ids =
                transaction.execute(
                    status -> {
                        BlogEntity first = blogs.save(blog(7L, 10L));
                        BlogEntity second = blogs.save(blog(0L, 11L));
                        BlogRevisionEntity firstRevision = revisions.save(revision(first, 10L));
                        BlogRevisionEntity secondRevision = revisions.save(revision(second, 11L));
                        first.setPublishedRevisionId(firstRevision.getId());
                        second.setPublishedRevisionId(secondRevision.getId());
                        blogs.saveAll(List.of(first, second));
                        return List.of(first.getId(), second.getId());
                    });

            var adapter = queryAdapter(context);

            SQL.clear();
            assertThat(adapter.findReadCountsByIds(ids)).containsExactlyInAnyOrder(
                new BlogReadCount(ids.getFirst(), 7), new BlogReadCount(ids.getLast(), 0));
            assertThat(SQL.statements()).hasSize(1);
            assertThat(SQL.statements().getFirst().split(" from ")[0])
                .contains(".id", "read_count").doesNotContain("user_id");
            assertThat(adapter.findReadCountsAfter(0, 1))
                .containsExactly(new BlogReadCount(ids.get(0), 7));
            assertThat(adapter.findReadCountsAfter(ids.get(0), 500))
                .containsExactly(new BlogReadCount(ids.get(1), 0));
            var snapshot =
                adapter.findPublishedSnapshotsAfter(ids.get(0), 1).getFirst();
            assertThat(snapshot.id()).isEqualTo(ids.get(1));
            assertThat(snapshot.revision()).isEqualTo(11L);
            assertThat(snapshot.title()).isEqualTo("title-11");
            assertThat(adapter.findAdminSnapshotsAfter(0, 10))
                .hasSize(2)
                .allSatisfy(admin -> assertThat(admin.publishedRevision()).isNotNull());
            assertThat(adapter.findRevisionSnapshotsAfter(0, 10)).hasSize(2);
        }
    }

    @Test
    void deletionTargetsIncludeDraftOnlyBlogs() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var drafts = context.getBean(BlogDraftRepository.class);
            var transaction =
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            long blogId =
                transaction.execute(
                    status -> {
                        BlogEntity blog = blogs.save(blog(0L, 0L));
                        drafts.save(
                            new BlogDraftEntity(
                                null,
                                blog.getId(),
                                1L,
                                null,
                                "draft",
                                "description",
                                "content",
                                "",
                                BlogRenderMode.NORMAL,
                                42L,
                                LocalDateTime.now()));
                        return blog.getId();
                    });
            var adapter = queryAdapter(context);

            var target = adapter.findDeletionTargetsByIds(List.of(blogId)).getFirst();

            assertThat(target.blog().title()).isEqualTo("draft");
            assertThat(target.identity().adminRevision()).isZero();
        }
    }

    @Test
    void conditionalWritesRejectStaleRevisionsAndPublishWithoutReadingBack() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var transaction =
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

            transaction.executeWithoutResult(
                status -> {
                    BlogEntity blog = blogs.save(blog(0L, 0L));
                    BlogRevisionEntity revision = revisions.save(revision(blog, 1L));

                    assertThat(blogs.bumpAdminRevision(blog.getId(), 0L, blog.getCollaborationEpoch())).isEqualTo(1);
                    assertThat(blogs.bumpAdminRevision(blog.getId(), 0L, blog.getCollaborationEpoch())).isZero();
                    assertThat(
                            blogs.publish(
                                blog.getId(),
                                revision.getId(),
                                UUID.randomUUID().toString(),
                                LocalDateTime.now(),
                                0,
                                0L,
                                1L, blog.getCollaborationEpoch()))
                        .isEqualTo(1);
                    assertThat(
                            blogs.publish(
                                blog.getId(),
                                revision.getId(),
                                UUID.randomUUID().toString(),
                                LocalDateTime.now(),
                                0,
                                0L,
                                1L, blog.getCollaborationEpoch()))
                        .isZero();
                });
        }
    }

    @Test
    void versionReadsStayWithinTheArticleAndKeepTheRightSpansAcrossGaps() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var spans = context.getBean(BlogRevisionSensitiveContentRepository.class);
            var reader = context.getBean(BlogAuthoringReader.class);
            var blog = blogs.save(blog(0, 0));
            var other = blogs.save(blog(0, 0));
            var previous = revisions.save(revision(blog, 1));
            var foreign = revisions.save(revision(other, 1));
            var current = revisions.save(new BlogRevisionEntity(null, blog.getId(), 4L, BlogRevisionOrigin.DRAFT,
                null, "four", "summary", "body", "", BlogRenderMode.SENSITIVE_FILTER, null, 42L, LocalDateTime.now()));
            spans.save(new BlogRevisionSensitiveContentEntity(null, current.getId(), 1, 3, 3));
            blog.setPublishedRevisionId(previous.getId());
            blogs.save(blog);
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            long original = blog.getReadCount();
            tx.executeWithoutResult(ignored -> blogs.incrementViews(blog.getId(), 11L));
            assertThat(blogs.findById(blog.getId()).orElseThrow().getReadCount()).isEqualTo(original + 11);
            var access = oneSelect(context, () -> reader.findCollaborationAccess(blog.getId())).orElseThrow();
            assertThat(access.owner()).isEqualTo(42L);
            assertThat(access.epoch()).isEqualTo(blog.getCollaborationEpoch());
            assertThat(access.status()).isEqualTo(reader.findEditorState(blog.getId()).orElseThrow().published().status());
            assertThat(reader.findCollaborationAccess(-1L)).isEmpty();
            var first = oneSelect(context, () -> reader.listVersions(blog.getId(), 42L, false, 1, 1)).orElseThrow();
            assertThat(first.owner()).isEqualTo(42L);
            assertThat(first.page().totalElements()).isEqualTo(2);
            assertThat(first.page().content().getFirst().id()).isEqualTo(current.getId());
            var second = reader.listVersions(blog.getId(), 7L, true, 2, 1).orElseThrow().page();
            assertThat(second.content().getFirst().currentPublished()).isTrue();
            assertThat(second.last()).isTrue();
            var beyond = reader.listVersions(blog.getId(), 42L, false, 3, 1).orElseThrow().page();
            assertThat(beyond.totalElements()).isEqualTo(2);
            assertThat(beyond.content()).isEmpty();
            assertThat(reader.listVersions(blog.getId(), 7L, false, 1, 5).orElseThrow().page().totalElements()).isZero();
            assertThat(reader.listVersions(-1L, 42L, true, 1, 5)).isEmpty();
            var pair = oneSelect(context, () -> reader.findVersionState(blog.getId(), current.getId(), true)).orElseThrow();
            assertThat(pair.previous().id()).isEqualTo(previous.getId());
            assertThat(pair.previous().sensitiveContent()).isEmpty();
            assertThat(pair.selected().sensitiveContent()).containsExactly(new BlogSensitiveSpan(1, 3, 3));
            assertThat(reader.findVersionState(blog.getId(), current.getId(), false).orElseThrow().previous()).isNull();
            assertThat(reader.findVersionState(blog.getId(), foreign.getId(), true).orElseThrow().selected()).isNull();
            var write = oneSelect(context, () -> reader.findWriteState(blog.getId(), previous.getId())).orElseThrow();
            assertThat(write.latestVersionNo()).isEqualTo(4);
            assertThat(write.revision().id()).isEqualTo(previous.getId());
        }
    }

    @Test
    void publicSourceCountExcludesUnpublishedDraftIdentities() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transaction.executeWithoutResult(status -> {
                for (int index = 0; index < 3; index++) {
                    var identity = blogs.save(blog(0L, 0L));
                    if (index < 2) {
                        identity.setPublishedRevisionId(revisions.save(revision(identity, index + 1)).getId());
                    }
                }
            });
            var administration = Mockito.mock(OutboxAdministration.class);
            Mockito.when(administration.status(OutboxProducer.BLOG)).thenReturn(
                new OutboxStatus(
                    OutboxProducer.BLOG, 0, 0, 0));
            var status = new BlogIndexSourceStateAdapter(new BlogMaintenanceMode(true), blogs, revisions, administration).status();
            assertThat(status.revisionTotal()).isEqualTo(2);
            assertThat(status.total()).isEqualTo(3);
            assertThat(status.publishedTotal()).isEqualTo(2);
            assertThat(queryAdapter(context).findPublishedSnapshotsAfter(0, 10)).hasSize(2);
            assertThat(queryAdapter(context).findAdminSnapshotsAfter(0, 10)).hasSize(3);
        }
    }

    @Test
    void publicationAndDraftDeletionRotateEpochAndRejectOldEpochAtTheWriteBoundary() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var ids = transaction.execute(status -> {
                var blog = blogs.save(blog(0, 0));
                var unpublished = revision(blog, 1);
                unpublished.setFirstPublishedAt(null);
                return List.of(blog.getId(), revisions.save(unpublished).getId());
            });
            var reader = context.getBean(BlogAuthoringReader.class);
            var state = reader.findWriteState(ids.getFirst(), ids.getLast()).orElseThrow();
            var original = state.identity();
            var selected = state.revision();
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(context.getBean(OutboxEventRepository.class), ignored -> {}), event -> "{}");
            var writer = new JpaBlogAuthoringAdapter(blogs, revisions, context.getBean(BlogDraftRepository.class),
                context.getBean(BlogSpanWriter.class), events, new BlogMaintenanceMode(false));
            SQL.clear();
            transaction.executeWithoutResult(status -> writer.publish(
                new BlogPublishCommand(
                    original, selected, null, null, 2L, 0, 42L, LocalDateTime.now())));
            assertThat(SQL.statements().getFirst()).startsWith("update m_blog ");
            assertThat(SQL.statements()).anyMatch(sql -> sql.startsWith("update m_blog_revision "));
            var published = reader.findIdentity(original.id()).orElseThrow();
            assertThat(published.collaborationEpoch()).isNotEqualTo(original.collaborationEpoch());
            var stale = new BlogIdentity(published.id(), published.userId(), published.created(),
                published.readCount(), published.publishedRevisionId(), published.publishedAt(), published.offlineAt(),
                published.accessMode(), published.publicationRevision(), published.adminRevision(), original.collaborationEpoch());
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> writer.saveDraft(
                new BlogDraftWriteCommand(stale, null, new BlogContentCommand("title", "description", "old content", "",
                    BlogRenderMode.NORMAL, List.of()), selected, 42L, LocalDateTime.now()))))
                .isInstanceOf(BaseException.class);
            assertThat(reader.findEditorState(original.id()).orElseThrow().draft()).isNull();
            transaction.executeWithoutResult(status -> writer.deleteDraft(
                new BlogDraftDeleteCommand(published, null, selected)));
            assertThat(reader.findIdentity(original.id()).orElseThrow().collaborationEpoch())
                .isNotEqualTo(published.collaborationEpoch());
        }
    }

    private BlogEntity blog(long readCount, long revision) {
        var date = LocalDateTime.of(2026, 9, 1, 12, 0);
        return new BlogEntity(
            null, 42L, date, readCount, null, null, null, 0, revision, revision);
    }

    @Test
    void deletionAndExportReadInBatchesIncludingMissingPublishedVersions() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var drafts = context.getBean(BlogDraftRepository.class);
            var sensitive = context.getBean(BlogRevisionSensitiveContentRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            List<Long> ids = transaction.execute(status -> {
                List<Long> result = new ArrayList<>();
                for (int index = 0; index < 20; index++) {
                    BlogEntity blog = blogs.save(blog(0, 0));
                    result.add(blog.getId());
                    if (index % 2 == 0) {
                        BlogRevisionEntity revision = revisions.save(revision(blog, index));
                        blog.setPublishedRevisionId(revision.getId());
                        sensitive.save(new BlogRevisionSensitiveContentEntity(
                            null, revision.getId(), 1, 3, 3));
                    } else if (index == 1) {
                        blog.setPublishedRevisionId(-1L);
                    }
                    if (index != 19) {
                        drafts.save(new BlogDraftEntity(null, blog.getId(), 1L, null, "draft",
                            "description", "content", "", BlogRenderMode.NORMAL, 42L, LocalDateTime.now()));
                    }
                }
                return result;
            });
            var queries = queryAdapter(context);
            Long first = ids.getFirst();
            var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.update("UPDATE m_blog_draft SET content = 'new draft' WHERE blog_id = ?", first);
            assertThat(oneSelect(context, () -> queries.previewBody(first, 0, false, 42L, false))).contains("content");
            assertThat(oneSelect(context, () -> queries.previewBody(first, 0, true, 42L, false))).contains("new draft");
            assertThat(queries.previewBody(first, 0, true, 7L, false)).isEmpty();
            assertThat(queries.previewBody(first, 0, true, 7L, true)).contains("new draft");
            assertThat(queries.previewBody(ids.getLast(), 0, false, 42L, false)).isEmpty();
            jdbc.update("UPDATE m_blog SET admin_revision = 1 WHERE id = ?", first);
            assertThat(queries.previewBody(first, 0, true, 42L, false)).isEmpty();
            var targets = oneSelect(context, () -> queries.findDeletionTargetsByIds(ids));

            assertThat(targets).hasSize(20);
            assertThat(targets.getFirst().blog().title()).isEqualTo("title-0");
            assertThat(targets.getFirst().blog().sensitiveContent())
                .containsExactly(new BlogSensitiveSpan(1, 3, 3));
            assertThat(targets.get(1).blog().title()).isEqualTo("draft");
            assertThat(targets.getLast().blog().title()).isEmpty();
            assertThat(oneSelect(context, () -> queries.findDeletionTargetsByUserIds(List.of(42L)))).hasSize(20);

            var reader = context.getBean(BlogAuthoringReader.class);
            var export = oneSelect(context, () -> reader.exportRows(ids, 42L, false));
            assertThat(export).hasSize(20);
            assertThat(export.stream().flatMap(row -> row.versions().stream()).toList()).hasSize(10)
                .allSatisfy(version -> assertThat(version.sensitiveContent()).hasSize(1));
            assertThat(reader.exportRows(ids, 7L, false)).isEmpty();
            assertThat(reader.exportRows(ids, 7L, true)).hasSize(20);
            SQL.clear();
            assertThat(queries.findDeletionTargetsByIds(List.of())).isEmpty();
            assertThat(queries.findDeletionTargetsByUserIds(List.of())).isEmpty();
            assertThat(reader.exportRows(List.of(), 42L, false)).isEmpty();
            assertThat(SQL.statements()).isEmpty();
        }
    }

    @Test
    void fiveArticleDeletionKeepsPerArticleGuardsAndEventsButOnlyFourChildDeletes() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var blogs = context.getBean(BlogRepository.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var writer = new BlogWrapper(blogs, context.getBean(BlogRevisionRepository.class),
                context.getBean(BlogDraftRepository.class), context.getBean(BlogSpanWriter.class),
                new OutboxServiceImpl(new OutboxStoreAdapter(outbox, ignored -> {}), event -> "{}"),
                new BlogMaintenanceMode(false));
            List<Long> ids = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                ids.add(blogs.save(blog(0, 0)).getId());
            }
            var queries = queryAdapter(context);
            var targets = oneSelect(context, () -> queries.findDeletionTargetsByIds(ids));
            SQL.clear();
            tx.executeWithoutResult(t -> writer.deleteByIds(targets, new BlogEventContext(BlogOperateEnum.REMOVE, 42L)));
            assertThat(SQL.statements()).hasSize(24).noneMatch(sql -> sql.startsWith("select"));
            assertThat(blogs.count()).isZero();
            assertThat(outbox.count()).isEqualTo(10);
        }
    }

    @Test
    void deletionAndDraftReplacementDoNotSelectAndStaleDeletionRollsBackOutbox() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var drafts = context.getBean(BlogDraftRepository.class);
            var draftSpans = context.getBean(BlogDraftSensitiveContentRepository.class);
            var revisionSpans = context.getBean(BlogRevisionSensitiveContentRepository.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(outbox, ignored -> {}), event -> "{}");
            List<Long> ids = transaction.execute(status -> {
                List<Long> result = new ArrayList<>();
                for (int index = 0; index < 2; index++) {
                    BlogEntity blog = blogs.save(blog(0, 0));
                    result.add(blog.getId());
                    BlogRevisionEntity revision = revisions.save(revision(blog, index));
                    blog.setPublishedRevisionId(revision.getId());
                    revisionSpans.save(new BlogRevisionSensitiveContentEntity(null, revision.getId(), 1, 3, 3));
                    drafts.save(new BlogDraftEntity(null, blog.getId(), 1L, null, "draft", "description",
                        "content", "", BlogRenderMode.NORMAL, 42L, LocalDateTime.now()));
                    draftSpans.save(new BlogDraftSensitiveContentEntity(null, blog.getId(), 1, 3, 3));
                }
                return result;
            });
            var reader = context.getBean(BlogAuthoringReader.class);
            var authoring = new JpaBlogAuthoringAdapter(blogs, revisions, drafts, context.getBean(BlogSpanWriter.class),
                events, new BlogMaintenanceMode(false));
            var state = reader.findWriteState(ids.getFirst(), null).orElseThrow();
            var identity = state.identity();
            var draft = state.draft();
            SQL.clear();
            transaction.executeWithoutResult(status -> authoring.saveDraft(new BlogDraftWriteCommand(
                identity, draft, new BlogContentCommand("new draft", "description", "content", "",
                    BlogRenderMode.NORMAL, List.of(new BlogSensitiveSpan(2, 4, 3))),
                null, 42L, LocalDateTime.now())));
            assertThat(SQL.statements()).noneMatch(sql -> sql.startsWith("select"));
            assertThat(reader.findEditorState(ids.getFirst()).orElseThrow().draft().sensitiveContent())
                .containsExactly(new BlogSensitiveSpan(2, 4, 3));

            var targets = queryAdapter(context).findDeletionTargetsByIds(ids);
            transaction.executeWithoutResult(status -> blogs.bumpAdminRevision(ids.getLast(), 0L, reader.findIdentity(ids.getLast()).orElseThrow().collaborationEpoch()));
            long eventCount = outbox.count();
            var writer = new BlogWrapper(blogs, revisions, drafts, context.getBean(BlogSpanWriter.class), events,
                new BlogMaintenanceMode(false));
            var event = new BlogEventContext(BlogOperateEnum.REMOVE, 42L);
            SQL.clear();
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> writer.deleteByIds(targets, event)))
                .isInstanceOf(BaseException.class);
            assertThat(SQL.statements()).noneMatch(sql -> sql.startsWith("select"));
            assertThat(blogs.count()).isEqualTo(2);
            assertThat(revisions.count()).isEqualTo(2);
            assertThat(drafts.count()).isEqualTo(2);
            assertThat(revisionSpans.count()).isEqualTo(2);
            assertThat(draftSpans.count()).isEqualTo(2);
            assertThat(outbox.count()).isEqualTo(eventCount);

            var current = queryAdapter(context).findDeletionTargetsByIds(ids);
            SQL.clear();
            transaction.executeWithoutResult(status -> writer.deleteByIds(current, event));
            assertThat(SQL.statements()).noneMatch(sql -> sql.startsWith("select"));
            assertThat(blogs.count()).isZero();
            assertThat(revisions.count()).isZero();
            assertThat(drafts.count()).isZero();
            assertThat(revisionSpans.count()).isZero();
            assertThat(draftSpans.count()).isZero();
            assertThat(outbox.count()).isEqualTo(eventCount + 4);
        }
    }

    @Test
    void concurrentDraftSaveAndDeletionContendOnTheRootBeforeTouchingChildren() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var drafts = context.getBean(BlogDraftRepository.class);
            var draftSpans = context.getBean(BlogDraftSensitiveContentRepository.class);
            var spanWriter = context.getBean(BlogSpanWriter.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(outbox, ignored -> {}), event -> "{}");
            Long id = transaction.execute(status -> {
                BlogEntity blog = blogs.save(blog(0, 0));
                drafts.save(new BlogDraftEntity(null, blog.getId(), 1L, null, "draft", "description",
                    "content", "", BlogRenderMode.NORMAL, 42L, LocalDateTime.now()));
                draftSpans.save(new BlogDraftSensitiveContentEntity(null, blog.getId(), 1, 3, 3));
                return blog.getId();
            });
            var reader = context.getBean(BlogAuthoringReader.class);
            var state = reader.findWriteState(id, null).orElseThrow();
            var identity = state.identity();
            var draft = state.draft();
            var targets = queryAdapter(context).findDeletionTargetsByIds(List.of(id));
            var draftLocked = new CountDownLatch(1);
            var resumeSave = new CountDownLatch(1);
            var pausingDrafts = Mockito.mock(BlogDraftRepository.class, invocation -> {
                Object result = org.mockito.AdditionalAnswers.delegatesTo(drafts).answer(invocation);
                if (invocation.getMethod().getName().equals("updateContent")) {
                    draftLocked.countDown();
                    assertThat(resumeSave.await(15, TimeUnit.SECONDS)).isTrue();
                }
                return result;
            });
            var authoring = new JpaBlogAuthoringAdapter(blogs, revisions, pausingDrafts,
                spanWriter, events, new BlogMaintenanceMode(false));
            var writer = new BlogWrapper(blogs, revisions, drafts, spanWriter,
                events, new BlogMaintenanceMode(false));
            var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                try {
                    var save = executor.submit(() -> transaction.executeWithoutResult(status ->
                        authoring.saveDraft(new BlogDraftWriteCommand(identity, draft,
                            new BlogContentCommand("saved", "description", "content", "",
                                BlogRenderMode.NORMAL, List.of(new BlogSensitiveSpan(2, 4, 3))),
                            null, 42L, LocalDateTime.now()))));
                    assertThat(draftLocked.await(10, TimeUnit.SECONDS)).isTrue();
                    var delete = executor.submit(() -> assertThatThrownBy(() ->
                        transaction.executeWithoutResult(status -> writer.deleteByIds(targets,
                            new BlogEventContext(BlogOperateEnum.REMOVE, 42L))))
                        .isInstanceOf(BaseException.class));
                    // Wait for a real database lock conflict before letting the save proceed.
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.INNODB_LOCK_WAITS",
                            Long.class) == 0 && System.nanoTime() < deadline) {
                        // InnoDB refreshes this snapshot only after over 100 ms without reads.
                        Thread.sleep(200);
                    }
                    assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.INNODB_LOCK_WAITS", Long.class))
                        .isPositive();
                    resumeSave.countDown();
                    save.get(10, TimeUnit.SECONDS);
                    delete.get(10, TimeUnit.SECONDS);
                } finally {
                    resumeSave.countDown();
                }
            }
            assertThat(blogs.count()).isEqualTo(1);
            var saved = reader.findEditorState(id).orElseThrow().draft();
            assertThat(saved.title()).isEqualTo("saved");
            assertThat(saved.sensitiveContent())
                .containsExactly(new BlogSensitiveSpan(2, 4, 3));
            assertThat(outbox.count()).isEqualTo(1);
        }
    }

    @Test
    void recoveryInsertsOriginalIdWithoutSelectingAndDuplicateRecoveryRollsBack() {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var blogs = context.getBean(BlogRepository.class);
            var revisions = context.getBean(BlogRevisionRepository.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var writer = new BlogWrapper(blogs, revisions, context.getBean(BlogDraftRepository.class),
                context.getBean(BlogSpanWriter.class),
                new OutboxServiceImpl(new OutboxStoreAdapter(outbox, ignored -> {}), event -> "{}"),
                new BlogMaintenanceMode(false));
            var date = LocalDateTime.of(2026, 8, 1, 12, 0);
            Blog deleted = new Blog(700L, 42L, "recovered", "description", "content", date, date,
                1, "link", 9L, 3L, 8L, List.of(new BlogSensitiveSpan(1, 3, 3)));
            var event = new BlogEventContext(BlogOperateEnum.CREATE, 42L);
            SQL.clear();

            transaction.executeWithoutResult(status -> writer.recoverDeletedBlog(deleted, event));

            assertThat(SQL.statements()).noneMatch(sql -> sql.startsWith("select"));
            BlogEntity recovered = blogs.findById(700L).orElseThrow();
            assertThat(recovered.getCreated()).isEqualTo(date);
            assertThat(recovered.getReadCount()).isEqualTo(9L);
            assertThat(recovered.getPublicationRevision()).isEqualTo(3L);
            assertThat(recovered.getAdminRevision()).isEqualTo(8L);
            assertThat(recovered.getHistoryGeneration()).isEqualTo(recovered.getPublishedRevisionId());
            var source = queryAdapter(context);
            assertThat(source.findRevisionSnapshotsAfter(0, 10).getFirst().historyGeneration())
                .isEqualTo(recovered.getHistoryGeneration());
            assertThat(source.findAdminSnapshotsAfter(0, 10).getFirst().blog().historyGeneration())
                .isEqualTo(recovered.getHistoryGeneration());
            assertThat(recovered.getAccessMode()).isEqualTo(1);
            var reader = context.getBean(BlogAuthoringReader.class);
            assertThat(reader.findEditorState(700L).orElseThrow().published().sensitiveContent())
                .containsExactly(new BlogSensitiveSpan(1, 3, 3));
            assertThat(outbox.count()).isEqualTo(2);
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> writer.recoverDeletedBlog(deleted, event)))
                .isInstanceOf(wiki.chiu.micro.common.exception.BaseException.class)
                .hasMessage("blog already restored: 700");
            assertThat(revisions.count()).isEqualTo(1);
            assertThat(context.getBean(BlogRevisionSensitiveContentRepository.class).count()).isEqualTo(1);
            assertThat(outbox.count()).isEqualTo(2);
        }
    }

    private JpaBlogQueryAdapter queryAdapter(AnnotationConfigApplicationContext context) {
        return new JpaBlogQueryAdapter(context.getBean(BlogRepository.class),
            context.getBean(BlogRevisionRepository.class), context.getBean(BlogDraftRepository.class),
            context.getBean(BlogDraftSensitiveContentRepository.class),
            context.getBean(BlogRevisionSensitiveContentRepository.class), context.getBean(BlogSnapshotQuery.class));
    }

    @Test
    void indexCleanupIsRepeatableRequiresUniqueIndexesAndRetainsIndexedLookups() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfiguration.class)) {
            var dataSource = context.getBean(DataSource.class);
            var jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE INDEX idx_blog_draft_blog ON m_blog_draft (blog_id)");
            jdbc.execute("CREATE INDEX idx_blog_revision_blog ON m_blog_revision (blog_id, version_no)");
            var script = new ClassPathResource("drop-redundant-blog-indexes.sql");
            try (var connection = dataSource.getConnection()) {
                ScriptUtils.executeSqlScript(connection, script);
                ScriptUtils.executeSqlScript(connection, script);
            }
            assertThat(jdbc.queryForList("SHOW INDEX FROM m_blog_draft")).extracting(row -> row.get("Key_name"))
                .contains("uk_blog_draft_blog").doesNotContain("idx_blog_draft_blog");
            assertThat(jdbc.queryForList("SHOW INDEX FROM m_blog_revision")).extracting(row -> row.get("Key_name"))
                .contains("uk_blog_revision_version").doesNotContain("idx_blog_revision_blog");
            jdbc.execute("""
                INSERT INTO m_blog_revision
                    (blog_id, version_no, origin, title, description, content, render_mode, created_by, created_at)
                SELECT seq DIV 4, seq % 4, 'DRAFT', 'title', 'description', 'content', 'NORMAL', 42, NOW(6)
                FROM seq_1_to_20000
                """);
            jdbc.execute("""
                INSERT INTO m_blog_draft
                    (blog_id, draft_revision, title, description, content, render_mode, updated_by, updated_at)
                SELECT seq, 1, 'title', 'description', 'content', 'NORMAL', 42, NOW(6)
                FROM seq_1_to_20000
                """);
            jdbc.execute("ANALYZE TABLE m_blog_revision, m_blog_draft");
            var revisionPlan = jdbc.queryForList(
                "EXPLAIN SELECT id FROM m_blog_revision WHERE blog_id = 42 ORDER BY version_no DESC LIMIT 1");
            assertThat(revisionPlan).allSatisfy(row -> {
                assertThat(row.get("key")).isEqualTo("uk_blog_revision_version");
                assertThat(String.valueOf(row.get("Extra"))).doesNotContain("filesort");
            });
            assertThat(jdbc.queryForList("EXPLAIN SELECT id FROM m_blog_draft WHERE blog_id = 42"))
                .allSatisfy(row -> assertThat(row.get("key")).isEqualTo("uk_blog_draft_blog"));

            jdbc.execute("CREATE INDEX idx_blog_draft_blog ON m_blog_draft (blog_id)");
            jdbc.execute("CREATE INDEX idx_blog_revision_blog ON m_blog_revision (blog_id, version_no)");
            jdbc.execute("ALTER TABLE m_blog_draft DROP INDEX uk_blog_draft_blog");
            jdbc.execute("ALTER TABLE m_blog_revision DROP INDEX uk_blog_revision_version");
            try (var connection = dataSource.getConnection()) {
                ScriptUtils.executeSqlScript(connection, script);
            }
            assertThat(jdbc.queryForList("SHOW INDEX FROM m_blog_draft")).extracting(row -> row.get("Key_name"))
                .contains("idx_blog_draft_blog");
            assertThat(jdbc.queryForList("SHOW INDEX FROM m_blog_revision")).extracting(row -> row.get("Key_name"))
                .contains("idx_blog_revision_blog");
        }
    }

    private BlogRevisionEntity revision(BlogEntity blog, long revision) {
        var date = LocalDateTime.of(2026, 9, 1, 12, 0);
        return new BlogRevisionEntity(
            null,
            blog.getId(),
            1L,
            BlogRevisionOrigin.PUBLICATION,
            null,
            "title-" + revision,
            "description",
            "content",
            "",
            BlogRenderMode.NORMAL,
            date,
            42L,
            date);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({JpaBlogAuthoringReader.class, BlogSnapshotQuery.class, BlogSpanWriter.class})
    @EnableJpaRepositories(basePackageClasses = {BlogRepository.class, OutboxEventRepository.class})
    static class PersistenceConfiguration {

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(
                "jdbc:mariadb://"
                    + DATABASE.getHost()
                    + ":"
                    + DATABASE.getMappedPort(3306)
                    + "/blog_test",
                "root",
                "test-password");
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("wiki.chiu.micro.blog.adapter.out.persistence.entity",
                "wiki.chiu.micro.common.outbox.adapter.out.persistence.entity");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop",
                "hibernate.session_factory.statement_inspector", SQL));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
            return new JpaTransactionManager(entityManagerFactory);
        }
    }
}
