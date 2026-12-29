package wiki.chiu.micro.blog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.ConnectionFactory;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import tools.jackson.databind.json.JsonMapper;
import wiki.chiu.micro.base.MicroBaseApplication;
import wiki.chiu.micro.common.auth.web.AuthPrincipalCodec;
import wiki.chiu.micro.common.constant.Const;
import wiki.chiu.micro.common.message.UserLoggedInMessage;
import wiki.chiu.micro.common.outbox.adapter.out.messaging.OutboxEventPublisher;
import wiki.chiu.micro.common.scheduling.RedisTaskLock;
import wiki.chiu.micro.common.security.AuthPrincipal;
import wiki.chiu.micro.common.security.InternalHttpHeaders;

@Testcontainers(disabledWithoutDocker = true)
class BlogApplicationStartupIntegrationTest {

    @Container
    private static final GenericContainer<?> DATABASE = databaseContainer();

    @Container
    private static final GenericContainer<?> REDIS = redisContainer();

    @Container
    private static final GenericContainer<?> RABBIT = rabbitContainer();

    private static GenericContainer<?> databaseContainer() {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("mariadb:12.3.2"));
        container.addEnv("MARIADB_DATABASE", "blog_startup");
        container.addEnv("MARIADB_ROOT_PASSWORD", "test-password");
        container.addExposedPorts(3306);
        container.waitingFor(Wait.forLogMessage(".*ready for connections.*\\n", 2));
        return container;
    }

    private static GenericContainer<?> redisContainer() {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("redis:8-alpine"));
        container.addExposedPorts(6379);
        return container;
    }

    private static GenericContainer<?> rabbitContainer() {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("rabbitmq:4.3.4"));
        container.addEnv("RABBITMQ_DEFAULT_USER", "test");
        container.addEnv("RABBITMQ_DEFAULT_PASS", "test-password");
        container.addExposedPorts(5672);
        container.waitingFor(Wait.forLogMessage(".*Server startup complete.*\\n", 1));
        return container;
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void startsTheActualApplicationAndInitializesCollaborationThroughTheConfiguredClient() throws Exception {
        try (var downstream = new Downstream()) {
            try (var context = new SpringApplicationBuilder(MicroBaseApplication.class)
                .run(arguments(downstream.port()))) {
                assertThat(context.getBeansOfType(RestClient.Builder.class)).isNotEmpty();
                assertThat(context.getBeansOfType(OutboxEventPublisher.class))
                    .containsOnlyKeys("userOutboxPublisher", "blogOutboxPublisher");
                assertThat(context.getBean(RedisTaskLock.class).run("startup-test", () -> true)).isTrue();
                int port = ((WebServerApplicationContext) context).getWebServer().getPort();
                verifyEndpoints(port, downstream);
                var metrics = context.getBean(io.micrometer.core.instrument.MeterRegistry.class);
                for (var projection : List.of("article", "editor", "renewal", "write_snapshot")) {
                    var timer = metrics.get("megalith.sql.read.duration").tag("projection", projection).timer();
                    assertThat(timer.count()).isPositive();
                    assertThat(timer.totalTime(TimeUnit.NANOSECONDS)).isPositive();
                }
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MICRO_BASE_CONTRACT_PROBE", matches = ".+")
    void servesTheRustBaseClientContract() throws Exception {
        try (var downstream = new Downstream()) {
            var args = new ArrayList<>(List.of(arguments(downstream.port())));
            args.add("--megalith.blog.maintenance.read-only=true");
            try (var context = new SpringApplicationBuilder(MicroBaseApplication.class).run(args.toArray(String[]::new))) {
                new ResourceDatabasePopulator(new ClassPathResource("contracts/base-reader.sql"))
                    .execute(context.getBean(DataSource.class));
                int port = ((WebServerApplicationContext) context).getWebServer().getPort();
                var command = new ProcessBuilder(System.getenv("MICRO_BASE_CONTRACT_PROBE"),
                    "--include-ignored").inheritIO();
                command.environment().put("MICRO_BASE_TEST_URL", "http://127.0.0.1:" + port + "/inner");
                command.environment().put("MICRO_BASE_TEST_AMQP_URL",
                    "amqp://test:test-password@" + RABBIT.getHost() + ":" + RABBIT.getMappedPort(5672) + "/%2f");
                var probe = command.start();
                try {
                    assertThat(probe.waitFor(60, TimeUnit.SECONDS)).isTrue();
                    assertThat(probe.exitValue()).isZero();
                    awaitLoginTime(new JdbcTemplate(context.getBean(DataSource.class)), 101L);
                } finally {
                    if (probe.isAlive()) {
                        probe.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                    }
                }
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MICRO_BASE_NATIVE_EXECUTABLE", matches = ".+")
    void startsTheNativeExecutableAndInitializesCollaboration() throws Exception {
        try (var downstream = new Downstream()) {
            Path output = Files.createTempFile("micro-blog-native-startup-", ".log");
            var command = new ArrayList<String>();
            command.add(System.getenv("MICRO_BASE_NATIVE_EXECUTABLE"));
            command.addAll(List.of(arguments(downstream.port())));
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
            try {
                int port = awaitNativePort(process, output);
                verifyEndpoints(port, downstream);
            } finally {
                process.destroy();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                }
            }
        }
    }

    private static void awaitLoginTime(JdbcTemplate jdbc, long userId) {
        var expected = LocalDateTime.ofInstant(Instant.ofEpochMilli(1_800_000_000_000L), ZoneId.systemDefault());
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(jdbc.queryForObject("SELECT last_login FROM m_user WHERE id = ?", LocalDateTime.class, userId))
                .isEqualTo(expected));
    }

    private int awaitNativePort(Process process, Path output) throws Exception {
        var pattern = Pattern.compile("Tomcat started on port ([0-9]+)");
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (process.isAlive() && System.nanoTime() < deadline) {
            var match = pattern.matcher(Files.readString(output));
            if (match.find()) {
                int port = Integer.parseInt(match.group(1));
                try {
                    if (client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health"))
                        .timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                        return port;
                    }
                } catch (IOException ignored) {
                    // Tomcat binds before the application has finished starting.
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Native application failed to become healthy:\n" + Files.readString(output));
    }

    private void verifyEndpoints(int port, Downstream downstream) throws Exception {
        String base = "http://127.0.0.1:" + port;
        var health = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/health"))
            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(health.statusCode()).isEqualTo(200);
        String principal = AuthPrincipalCodec.encode(new AuthPrincipal(42L, List.of("user"), List.of()));
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(databaseUrl(), "root", "test-password"));
        jdbc.update("""
            INSERT INTO m_user (id, username, nickname, avatar) VALUES (42, 'author', 'writer', 'image')
            ON DUPLICATE KEY UPDATE nickname = 'writer', avatar = 'image', last_login = NULL
            """);
        verifyMenuHierarchy(base, principal);
        var legacy = postJson(base + "/sys/blog/draft/new", principal, Map.of());
        assertThat(legacy.statusCode()).as(legacy.body()).isEqualTo(200);
        var legacyIdentity = json.readTree(legacy.body()).get("data");
        assertThat(legacyIdentity.get("id").asLong()).isPositive();
        assertThat(legacyIdentity.get("collaborationEpoch").asString()).isNotBlank();
        assertThat(legacyIdentity.has("collaboration")).isFalse();

        long deadline = System.currentTimeMillis() + 45_000;
        var editorGrant = new AuthPrincipal(42L, List.of("user"), List.of(), "/sys/blog/edit/pull/echo");
        var created = client.send(HttpRequest.newBuilder(URI.create(base + "/sys/blog/draft/new?bootstrap=true"))
            .header(InternalHttpHeaders.PRINCIPAL, AuthPrincipalCodec.encode(editorGrant))
            .header(InternalHttpHeaders.AUTHORIZATION_EXPIRES_AT, Long.toString(deadline))
            .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        var initial = json.readTree(created.body()).get("data");
        var identity = initial.get("editor");
        long blogId = identity.get("id").asLong();
        String epoch = identity.get("collaborationEpoch").asString();
        assertThat(downstream.room.get()).isEqualTo("/inner/rooms/blog:" + blogId + ":" + epoch + "/initialize");
        assertThat(initial.get("collaboration").get("ticket").asString()).isEqualTo("Bearer integration-ticket");
        var response = client.send(HttpRequest.newBuilder(URI.create(base + "/sys/blog/edit/ticket?blogId=" + blogId))
            .header(InternalHttpHeaders.PRINCIPAL, principal)
            .header(InternalHttpHeaders.AUTHORIZATION_EXPIRES_AT, Long.toString(deadline))
            .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var ticket = json.readTree(response.body()).get("data");
        assertThat(ticket.get("ticket").asString()).isEqualTo("Bearer integration-ticket");
        assertThat(ticket.get("roomId").asString()).isEqualTo("blog:" + blogId + ":" + epoch);
        assertThat(ticket.get("expiresAt").asLong()).isLessThanOrEqualTo(deadline);
        assertThat(downstream.room.get()).isEqualTo("/inner/rooms/blog:" + blogId + ":" + epoch + "/initialize");
        assertThat(json.readTree(downstream.content.get()).get("content").asString()).isEmpty();
        assertThat(downstream.traceparent.get()).isNotBlank();
        assertThat(json.readTree(downstream.ticket.get()).get("roomId").asString()).isEqualTo(ticket.get("roomId").asString());
        for (String extra : List.of("/sys/service/list", "/sys/blog/edit/pull/echo")) {
            var granted = AuthPrincipalCodec.encode(new AuthPrincipal(42L, List.of("user"), List.of(), extra));
            var bootstrap = client.send(HttpRequest.newBuilder(URI.create(
                base + "/sys/blog/edit/ticket?blogId=" + blogId + "&bootstrap=true"))
                .header(InternalHttpHeaders.PRINCIPAL, granted)
                .header(InternalHttpHeaders.AUTHORIZATION_EXPIRES_AT, Long.toString(deadline))
                .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(bootstrap.statusCode()).as(bootstrap.body()).isEqualTo(200);
            var opened = json.readTree(bootstrap.body()).get("data");
            if (extra.equals("/sys/blog/edit/pull/echo")) {
                assertThat(opened).isEqualTo(initial);
                assertThat(opened.get("editor").get("id").asLong()).isEqualTo(blogId);
                assertThat(opened.get("editor").get("collaborationEpoch").asString()).isEqualTo(epoch);
                assertThat(opened.get("collaboration")).isEqualTo(ticket);
            } else {
                assertThat(opened).isEqualTo(ticket);
            }
        }
        for (int roomStatus : List.of(204, 404, 405)) {
            downstream.roomStatus = roomStatus;
            downstream.content.set(null);
            var renewed = client.send(HttpRequest.newBuilder(URI.create(base + "/sys/blog/edit/ticket?blogId=" + blogId + "&renew=true"))
                .header(InternalHttpHeaders.PRINCIPAL, principal)
                .header(InternalHttpHeaders.AUTHORIZATION_EXPIRES_AT, Long.toString(deadline))
                .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(renewed.statusCode()).as(renewed.body()).isEqualTo(200);
            assertThat(json.readTree(renewed.body()).get("data").get("expiresAt").asLong()).isEqualTo(ticket.get("expiresAt").asLong());
            assertThat(downstream.probe.getAndSet(null)).isEqualTo(downstream.room.get());
            if (roomStatus == 204) {
                assertThat(downstream.content.get()).isNull();
            } else {
                assertThat(json.readTree(downstream.content.get()).get("content").asString()).isEmpty();
            }
        }
        assertThat(get(base + "/inner/blog/" + blogId + "/detail").statusCode()).isEqualTo(404);
        verifyDraftRoundTrip(base, principal, blogId, epoch);
        verifySearchAndDownload(base, principal, downstream);
        verifyRecycleRoundTrip(base, principal, blogId);
        verifyUserEvents(base, principal, blogId, jdbc);
    }

    private void verifyUserEvents(String base, String principal, long blogId, JdbcTemplate jdbc) throws Exception {
        var factory = new ConnectionFactory();
        factory.setHost(RABBIT.getHost());
        factory.setPort(RABBIT.getMappedPort(5672));
        factory.setUsername("test");
        factory.setPassword("test-password");
        try (var connection = factory.newConnection(); var channel = connection.createChannel()) {
            var login = new UserLoggedInMessage(UUID.randomUUID().toString(), 42L, "PASSWORD", 1_800_000_000_000L);
            var properties = new AMQP.BasicProperties.Builder().contentType("application/json").build();
            channel.basicPublish(Const.USER_LOGGED_IN_FANOUT_EXCHANGE, "", properties, json.writeValueAsBytes(login));
            awaitLoginTime(jdbc, login.userId());
        }

        // User deletion serializes through the outbox; only the blog listener removes the restored article.
        var deletion = postJson(base + "/sys/user/delete", principal, List.of(42L));
        assertThat(deletion.statusCode()).as(deletion.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_blog WHERE id = ?", Long.class, blogId)).isZero());
    }

    private void verifyMenuHierarchy(String base, String principal) throws Exception {
        String parentName = "parent-" + UUID.randomUUID();
        var parent = postJson(base + "/sys/menu/save", principal,
            Map.of("parentId", 0, "title", parentName, "name", parentName, "type", 0, "orderNum", 1, "status", 0));
        assertThat(parent.statusCode()).as(parent.body()).isEqualTo(200);
        var root = menuByName(base, parentName);
        long parentId = root.get("id").asLong();
        assertThat(root.get("parentId").asLong()).isZero();
        String childName = "child-" + UUID.randomUUID();
        var child = postJson(base + "/sys/menu/save", principal,
            Map.of("parentId", parentId, "title", childName, "name", childName, "type", 1, "orderNum", 1, "status", 0));
        assertThat(child.statusCode()).as(child.body()).isEqualTo(200);
        var children = menuByName(base, parentName).get("children");
        assertThat(children.size()).isOne();
        assertThat(children.get(0).get("parentId").asLong()).isEqualTo(parentId);
        assertThat(children.get(0).get("name").asString()).isEqualTo(childName);
    }

    private tools.jackson.databind.JsonNode menuByName(String base, String name) throws Exception {
        var tree = get(base + "/sys/menu/list");
        assertThat(tree.statusCode()).as(tree.body()).isEqualTo(200);
        for (var root : json.readTree(tree.body()).get("data")) {
            if (name.equals(root.get("name").asString())) {
                return root;
            }
        }
        throw new AssertionError("Menu absent from tree: " + name);
    }

    private void verifySearchAndDownload(String base, String principal, Downstream downstream) throws Exception {
        var list = client.send(HttpRequest.newBuilder(
                URI.create(base + "/sys/blog/blogs?currentPage=2&size=10&keywords=reading&status=1&compact=true"))
            .header(InternalHttpHeaders.PRINCIPAL, principal)
            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        assertThat(json.readTree(list.body()).get("data").get("pageNumber").asInt()).isEqualTo(2);
        var search = json.readTree(downstream.search.get());
        assertThat(search.get("pageSize").asInt()).isEqualTo(10);
        assertThat(search.get("compact").asBoolean()).isTrue();
        assertThat(search.get("keywords").asString()).isEqualTo("reading");
        assertThat(search.get("status").asInt()).isEqualTo(1);

        var download = client.send(HttpRequest.newBuilder(
                URI.create(base + "/sys/blog/download?keywords=export&status=2"))
            .header(InternalHttpHeaders.PRINCIPAL, principal)
            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(download.statusCode()).as(download.body()).isEqualTo(200);
        assertThat(download.headers().firstValue("Content-Disposition"))
            .contains("attachment; filename=blogs.sql");
        var export = json.readTree(downstream.search.get());
        assertThat(export.get("keywords").asString()).isEqualTo("export");
        assertThat(export.get("idsOnly").asBoolean()).isTrue();
        assertThat(export.get("status").asInt()).isEqualTo(2);
    }

    private void verifyDraftRoundTrip(String base, String principal, long blogId, String epoch) throws Exception {
        String markdown = """
            > Cover: RFI

            ## Week 3

            ### 10.21

            [EU pushes for stronger Arctic presence amid Russian pressure and US uncertainty](https://www.rfi.fr/en/international/20261020-eu-pushes-for-stronger-arctic-presence-amid-russian-pressure-and-us-uncertainty)

            | 汉   | 英           | 英标            |
            | -- | ----------- | ------------ |
            """;
        var payload = new HashMap<String, Object>(Map.of(
            "id", blogId, "collaborationEpoch", epoch, "title", "", "description", "",
            "content", markdown, "status", 0, "link", "", "sensitiveContentList", List.of()));
        String article = base + "/sys/blog/" + blogId;
        var saved = postJson(article + "/draft", principal, payload);
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        long revision = json.readTree(saved.body()).get("data").get("draftRevision").asLong();
        assertEditorText(base, principal, blogId, "", "", markdown);

        var incompleteVersion = postJson(article + "/versions", principal, payload);
        assertThat(incompleteVersion.statusCode()).as(incompleteVersion.body()).isEqualTo(400);
        assertThat(json.readTree(incompleteVersion.body()).get("msg").asString()).isEqualTo("title must not be blank");

        payload.put("draftRevision", revision);
        payload.put("content", "");
        var cleared = postJson(article + "/draft", principal, payload);
        assertThat(cleared.statusCode()).as(cleared.body()).isEqualTo(200);
        long clearedRevision = json.readTree(cleared.body()).get("data").get("draftRevision").asLong();
        assertThat(clearedRevision).isEqualTo(revision + 1);
        assertEditorText(base, principal, blogId, "", "", "");

        payload.put("draftRevision", clearedRevision);
        payload.put("title", "Week 3");
        payload.put("description", "RFI reading notes");
        payload.put("content", markdown);
        var version = postJson(article + "/versions", principal, payload);
        assertThat(version.statusCode()).as(version.body()).isEqualTo(200);
        var versionData = json.readTree(version.body()).get("data");
        long versionId = versionData.get("version").get("id").asLong();

        payload.put("draftRevision", versionData.get("draftRevision").asLong());
        payload.put("title", "");
        payload.put("description", " \t\n");
        var unfinished = postJson(article + "/draft", principal, payload);
        assertThat(unfinished.statusCode()).as(unfinished.body()).isEqualTo(200);
        assertEditorText(base, principal, blogId, "", " \t\n", markdown);

        var granted = AuthPrincipalCodec.encode(new AuthPrincipal(42L, List.of("user"), List.of(),
            "/sys/blog/" + blogId + "/versions/" + versionId));
        var published = postJson(article + "/publish?bootstrap=true&revisionId=" + versionId,
            granted, Map.of("revisionId", versionId));
        assertThat(published.statusCode()).as(published.body()).isEqualTo(200);
        var committed = json.readTree(published.body()).get("data");
        assertThat(committed.get("id").asLong()).isEqualTo(versionId);
        assertThat(committed.get("content").asString()).isEqualTo(markdown);
        assertThat(committed.get("firstPublishedAt").isNull()).isFalse();
        var token = postJson(base + "/sys/blog/lock/" + blogId, principal, Map.of());
        assertThat(token.statusCode()).as(token.body()).isEqualTo(200);
        String detail = base + "/inner/blog/" + blogId + "/detail";
        var fresh = get(detail);
        assertThat(fresh.statusCode()).as(fresh.body()).isEqualTo(200);
        var snapshot = json.readTree(fresh.body()).get("data");
        assertThat(snapshot.get("publication").get("revisionId").asLong()).isEqualTo(versionId);
        assertThat(snapshot.get("nickname").asString()).isEqualTo("writer");
        assertThat(snapshot.get("avatar").asString()).isEqualTo("image");
        assertThat(snapshot.get("body").get("content").asString()).isEqualTo(markdown);
        var same = json.readTree(get(detail + "?knownRevisionId=" + versionId).body()).get("data");
        assertThat(same.get("publication")).isEqualTo(snapshot.get("publication"));
        assertThat(same.path("body").isNull() || same.path("body").isMissingNode()).isTrue();
        var stale = get(detail + "?knownRevisionId=" + (versionId + 1));
        assertThat(json.readTree(stale.body()).get("data")).isEqualTo(snapshot);

        assertThat(postJson(article + "/offline", principal, Map.of()).statusCode()).isEqualTo(200);
        assertThat(get(detail).statusCode()).isEqualTo(404);
        assertThat(get(detail + "?knownRevisionId=" + versionId).statusCode()).isEqualTo(404);
        assertThat(postJson(article + "/online", principal, Map.of()).statusCode()).isEqualTo(200);
        assertThat(get(detail).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> get(String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String url, String principal, Object body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url))
            .header(InternalHttpHeaders.PRINCIPAL, principal)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private void assertEditorText(String base, String principal, long blogId,
        String title, String description, String content) throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create(base + "/sys/blog/edit/pull/echo?blogId=" + blogId))
            .header(InternalHttpHeaders.PRINCIPAL, principal)
            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var editor = json.readTree(response.body()).get("data");
        assertThat(editor.get("title").asString()).isEqualTo(title);
        assertThat(editor.get("description").asString()).isEqualTo(description);
        assertThat(editor.get("content").asString()).isEqualTo(content);
    }

    private void verifyRecycleRoundTrip(String base, String principal, long blogId) throws Exception {
        var deletion = client.send(HttpRequest.newBuilder(URI.create(base + "/sys/blog/delete"))
            .header(InternalHttpHeaders.PRINCIPAL, principal)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("[" + blogId + "]"))
            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(deletion.statusCode()).as(deletion.body()).isEqualTo(200);
        String detail = base + "/inner/blog/" + blogId + "/detail";
        assertThat(get(detail).statusCode()).isEqualTo(404);
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            var response = client.send(HttpRequest.newBuilder(URI.create(base + "/sys/blog/deleted?currentPage=1&size=100"))
                .header(InternalHttpHeaders.PRINCIPAL, principal)
                .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            var rows = json.readTree(response.body()).get("data").get("content");
            for (int index = 0; index < rows.size(); index++) {
                if (rows.get(index).get("id").asLong() == blogId) {
                    assertThat(rows.get(index).get("userId").asLong()).isEqualTo(42L);
                    String recoveryId = rows.get(index).get("recoveryId").asString();
                    assertThat(postJson(base + "/sys/blog/recover/" + recoveryId, principal, Map.of()).statusCode())
                        .isEqualTo(200);
                    assertThat(get(detail).statusCode()).isEqualTo(200);
                    return;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Deleted blog did not reach the recycle bin through the outbox and RabbitMQ");
    }

    private static String databaseUrl() {
        return "jdbc:mariadb://" + DATABASE.getHost() + ":" + DATABASE.getMappedPort(3306) + "/blog_startup";
    }

    private String[] arguments(int downstreamPort) {
        String downstream = "http://127.0.0.1:" + downstreamPort;
        return new String[] {
            "--server.port=0",
            "--spring.datasource.url=" + databaseUrl(),
            "--spring.datasource.username=root", "--spring.datasource.password=test-password",
            "--spring.data.redis.host=" + REDIS.getHost(), "--spring.data.redis.port=" + REDIS.getMappedPort(6379),
            "--spring.data.redis.password=",
            "--spring.rabbitmq.host=" + RABBIT.getHost(), "--spring.rabbitmq.port=" + RABBIT.getMappedPort(5672),
            "--spring.rabbitmq.username=test", "--spring.rabbitmq.password=test-password",
            "--megalith.blog.sync-url=" + downstream,
            "--megalith.blog.auth-url=" + downstream + "/inner",
            "--megalith.blog.search-url=" + downstream + "/inner",
            "--megalith.blog.statistics-sync.enabled=false",
            "--management.otlp.metrics.export.enabled=false",
            "--management.opentelemetry.tracing.export.otlp.endpoint=" + downstream + "/v1/traces",
            "--management.opentelemetry.logging.export.otlp.endpoint=" + downstream + "/v1/logs"
        };
    }

    private static final class Downstream implements AutoCloseable {
        private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        private volatile int roomStatus = 204;
        private final AtomicReference<String> probe = new AtomicReference<>();
        private final AtomicReference<String> room = new AtomicReference<>();
        private final AtomicReference<String> content = new AtomicReference<>();
        private final AtomicReference<String> traceparent = new AtomicReference<>();
        private final AtomicReference<String> ticket = new AtomicReference<>();
        private final AtomicReference<String> search = new AtomicReference<>();

        private Downstream() throws IOException {
            server.createContext("/inner/rooms/", exchange -> {
                if (exchange.getRequestMethod().equals("HEAD")) {
                    probe.set(exchange.getRequestURI().getPath());
                    exchange.sendResponseHeaders(roomStatus, -1);
                    exchange.close();
                    return;
                }
                room.set(exchange.getRequestURI().getPath());
                traceparent.set(exchange.getRequestHeaders().getFirst("traceparent"));
                content.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            server.createContext("/inner/token/websocket", exchange -> {
                ticket.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] body = "{\"code\":200,\"msg\":\"success\",\"data\":\"Bearer integration-ticket\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.createContext("/v1/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.createContext("/inner/blog/admin/search", exchange -> {
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                search.set(request);
                var query = JsonMapper.builder().build().readTree(request);
                int page = query.get("page").asInt();
                int size = query.get("pageSize").asInt();
                byte[] body = """
                    {"code":200,"msg":"success","data":{"total":0,"currentPage":%d,"size":%d,"content":[]}}
                    """.formatted(page, size).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
        }

        private int port() {
            return server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
