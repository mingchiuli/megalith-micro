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
import wiki.chiu.micro.common.model.BlogSensitiveSpan;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.OutboxStoreAdapter;
import wiki.chiu.micro.common.outbox.adapter.out.persistence.repository.OutboxEventRepository;
import wiki.chiu.micro.common.outbox.application.model.OutboxStatus;
import wiki.chiu.micro.common.outbox.application.port.in.OutboxAdministration;
import wiki.chiu.micro.common.outbox.application.service.OutboxServiceImpl;
import wiki.chiu.micro.common.outbox.domain.OutboxProducer;

@Testcontainers(disabledWithoutDocker = true)
class BlogIndexQueriesIntegrationTest {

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

            SqlCapture.clear();
            assertThat(adapter.findReadCountsByIds(ids)).containsExactlyInAnyOrder(
                new BlogReadCount(ids.getFirst(), 7), new BlogReadCount(ids.getLast(), 0));
            assertThat(SqlCapture.statements()).hasSize(1);
            assertThat(SqlCapture.statements().getFirst().split(" from ")[0])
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
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(context.getBean(OutboxEventRepository.class)), event -> "{}");
            var writer = new JpaBlogAuthoringAdapter(blogs, revisions, context.getBean(BlogDraftRepository.class),
                context.getBean(BlogRevisionSensitiveContentRepository.class),
                context.getBean(BlogDraftSensitiveContentRepository.class), events, new BlogMaintenanceMode(false));
            SqlCapture.clear();
            transaction.executeWithoutResult(status -> writer.publish(
                new BlogPublishCommand(
                    original, selected, null, null, 2L, 0, 42L, LocalDateTime.now())));
            assertThat(SqlCapture.statements().getFirst()).startsWith("update m_blog ");
            assertThat(SqlCapture.statements()).anyMatch(sql -> sql.startsWith("update m_blog_revision "));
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
            SqlCapture.clear();

            var targets = oneSelect(context, () -> queries.findDeletionTargetsByIds(ids));

            assertThat(targets).hasSize(20);
            assertThat(targets.getFirst().blog().title()).isEqualTo("title-0");
            assertThat(targets.getFirst().blog().sensitiveContent())
                .containsExactly(new BlogSensitiveSpan(1, 3, 3));
            assertThat(targets.get(1).blog().title()).isEqualTo("draft");
            assertThat(targets.getLast().blog().title()).isEmpty();
            SqlCapture.clear();
            assertThat(oneSelect(context, () -> queries.findDeletionTargetsByUserIds(List.of(42L)))).hasSize(20);

            var reader = context.getBean(BlogAuthoringReader.class);
            SqlCapture.clear();
            var export = oneSelect(context, () -> reader.exportRows(ids, 42L, false));
            assertThat(export).hasSize(20);
            assertThat(export.stream().flatMap(row -> row.versions().stream()).toList()).hasSize(10)
                .allSatisfy(version -> assertThat(version.sensitiveContent()).hasSize(1));
            assertThat(reader.exportRows(ids, 7L, false)).isEmpty();
            assertThat(reader.exportRows(ids, 7L, true)).hasSize(20);
            SqlCapture.clear();
            assertThat(queries.findDeletionTargetsByIds(List.of())).isEmpty();
            assertThat(queries.findDeletionTargetsByUserIds(List.of())).isEmpty();
            assertThat(reader.exportRows(List.of(), 42L, false)).isEmpty();
            assertThat(SqlCapture.statements()).isEmpty();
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
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(outbox), event -> "{}");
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
            var authoring = new JpaBlogAuthoringAdapter(blogs, revisions, drafts, revisionSpans, draftSpans, events, new BlogMaintenanceMode(false));
            var state = reader.findWriteState(ids.getFirst(), null).orElseThrow();
            var identity = state.identity();
            var draft = state.draft();
            SqlCapture.clear();
            transaction.executeWithoutResult(status -> authoring.saveDraft(new BlogDraftWriteCommand(
                identity, draft, new BlogContentCommand("new draft", "description", "content", "",
                    BlogRenderMode.NORMAL, List.of(new BlogSensitiveSpan(2, 4, 3))),
                null, 42L, LocalDateTime.now())));
            assertThat(SqlCapture.statements()).noneMatch(sql -> sql.startsWith("select"));
            assertThat(reader.findEditorState(ids.getFirst()).orElseThrow().draft().sensitiveContent())
                .containsExactly(new BlogSensitiveSpan(2, 4, 3));

            var targets = queryAdapter(context).findDeletionTargetsByIds(ids);
            transaction.executeWithoutResult(status -> blogs.bumpAdminRevision(ids.getLast(), 0L, reader.findIdentity(ids.getLast()).orElseThrow().collaborationEpoch()));
            long eventCount = outbox.count();
            var writer = new BlogWrapper(blogs, revisions, drafts, draftSpans, revisionSpans, events,
                new BlogMaintenanceMode(false));
            var event = new BlogEventContext(BlogOperateEnum.REMOVE, 42L);
            SqlCapture.clear();
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> writer.deleteByIds(targets, event)))
                .isInstanceOf(BaseException.class);
            assertThat(SqlCapture.statements()).noneMatch(sql -> sql.startsWith("select"));
            assertThat(blogs.count()).isEqualTo(2);
            assertThat(revisions.count()).isEqualTo(2);
            assertThat(drafts.count()).isEqualTo(2);
            assertThat(revisionSpans.count()).isEqualTo(2);
            assertThat(draftSpans.count()).isEqualTo(2);
            assertThat(outbox.count()).isEqualTo(eventCount);

            var current = queryAdapter(context).findDeletionTargetsByIds(ids);
            SqlCapture.clear();
            transaction.executeWithoutResult(status -> writer.deleteByIds(current, event));
            assertThat(SqlCapture.statements()).noneMatch(sql -> sql.startsWith("select"));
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
            var revisionSpans = context.getBean(BlogRevisionSensitiveContentRepository.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var events = new OutboxServiceImpl(new OutboxStoreAdapter(outbox), event -> "{}");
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
                revisionSpans, draftSpans, events, new BlogMaintenanceMode(false));
            var writer = new BlogWrapper(blogs, revisions, drafts, draftSpans, revisionSpans,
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
            var spans = context.getBean(BlogRevisionSensitiveContentRepository.class);
            var outbox = context.getBean(OutboxEventRepository.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var writer = new BlogWrapper(blogs, revisions, context.getBean(BlogDraftRepository.class),
                context.getBean(BlogDraftSensitiveContentRepository.class), spans,
                new OutboxServiceImpl(new OutboxStoreAdapter(outbox), event -> "{}"),
                new BlogMaintenanceMode(false));
            var date = LocalDateTime.of(2026, 8, 1, 12, 0);
            Blog deleted = new Blog(700L, 42L, "recovered", "description", "content", date, date,
                1, "link", 9L, 3L, 8L, List.of(new BlogSensitiveSpan(1, 3, 3)));
            var event = new BlogEventContext(BlogOperateEnum.CREATE, 42L);
            SqlCapture.clear();

            transaction.executeWithoutResult(status -> writer.recoverDeletedBlog(deleted, event));

            assertThat(SqlCapture.statements()).noneMatch(sql -> sql.startsWith("select"));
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
            assertThat(spans.count()).isEqualTo(1);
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
    @Import({JpaBlogAuthoringReader.class, BlogSnapshotQuery.class})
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
                "hibernate.session_factory.statement_inspector", SqlCapture.class.getName()));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
            return new JpaTransactionManager(entityManagerFactory);
        }
    }
}
