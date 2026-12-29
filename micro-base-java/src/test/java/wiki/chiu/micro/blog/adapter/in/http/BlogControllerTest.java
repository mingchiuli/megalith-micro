package wiki.chiu.micro.blog.adapter.in.http;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import tools.jackson.databind.json.JsonMapper;
import wiki.chiu.micro.blog.application.model.BlogDraft;
import wiki.chiu.micro.blog.application.model.BlogExportPage;
import wiki.chiu.micro.blog.application.model.BlogExportRow;
import wiki.chiu.micro.blog.application.model.BlogListItem;
import wiki.chiu.micro.blog.application.model.BlogVersionSummary;
import wiki.chiu.micro.blog.application.model.DeletedBlogItem;
import wiki.chiu.micro.blog.application.model.DraftExpectation;
import wiki.chiu.micro.blog.application.model.SavedBlogVersion;
import wiki.chiu.micro.blog.application.port.in.BlogAssetService;
import wiki.chiu.micro.blog.application.port.in.BlogCollaborationService;
import wiki.chiu.micro.blog.application.port.in.BlogExportService;
import wiki.chiu.micro.blog.application.port.in.BlogQueryService;
import wiki.chiu.micro.blog.application.port.in.BlogService;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.auth.web.AuthPrincipalCodec;
import wiki.chiu.micro.common.enums.BlogAccessMode;
import wiki.chiu.micro.common.enums.BlogRenderMode;
import wiki.chiu.micro.common.enums.BlogRevisionOrigin;
import wiki.chiu.micro.common.error.CommonErrorCode;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.common.security.AuthPrincipal;
import wiki.chiu.micro.common.security.InternalHttpHeaders;
import wiki.chiu.micro.common.web.ValidatedRequest;

@ExtendWith(MockitoExtension.class)
class BlogControllerTest {

    @Mock
    private BlogService blogService;

    @Mock
    private BlogAssetService assetService;

    @Mock
    private BlogCollaborationService collaborationService;

    @Mock
    private BlogExportService exportService;

    @Mock
    private BlogQueryService queries;

    private final ValidatedRequest validation = new ValidatedRequest();

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        AuthPrincipal authInfo = new AuthPrincipal(1L, List.of("ROLE_USER"));
        BlogHttpHandler handler =
            new BlogHttpHandler(
                blogService, assetService, collaborationService, exportService, validation);
        mockMvc =
            MockMvcBuilders.routerFunctions(
                    new BlogRoutes().blogRouter(handler, new BlogInternalHttpHandler(queries, validation)))
                .defaultRequest(
                    get("/")
                        .header(AuthPrincipalCodec.HEADER_NAME, AuthPrincipalCodec.encode(authInfo)))
                .build();
    }

    @Test
    void failedRoomInitializationStillReturnsTheCommittedDraft() throws Exception {
        var created = new BlogIdentity(7L, 1L, LocalDateTime.now(), 0L, null, null, null,
            BlogAccessMode.PUBLIC, 0L, 0L, "epoch");
        var principal = new AuthPrincipal(1L, List.of("ROLE_USER"), List.of(), "/sys/blog/edit/pull/echo");
        long deadline = System.currentTimeMillis() + 45_000;
        when(blogService.createDraftBlog(1L)).thenReturn(created);
        when(collaborationService.openCreatedDraft(created, 1L, List.of(), deadline))
            .thenThrow(new IllegalStateException("sync unavailable"));
        mockMvc.perform(post("/sys/blog/draft/new?bootstrap=true")
                .header(AuthPrincipalCodec.HEADER_NAME, AuthPrincipalCodec.encode(principal))
                .header(InternalHttpHeaders.AUTHORIZATION_EXPIRES_AT, Long.toString(deadline)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(7))
            .andExpect(jsonPath("$.data.collaborationEpoch").value("epoch"))
            .andExpect(jsonPath("$.data.collaboration").doesNotExist());
        verify(blogService).createDraftBlog(1L);
        verify(collaborationService).openCreatedDraft(created, 1L, List.of(), deadline);
    }

    @ParameterizedTest
    @CsvSource({"false,/sys/blog/edit/pull/echo", "true,/sys/service/list"})
    void draftCreationRequiresBothOptInAndGrantForBootstrap(boolean bootstrap, String read) throws Exception {
        var principal = new AuthPrincipal(1L, List.of("ROLE_USER"), List.of(), read);
        when(blogService.createDraftBlog(1L)).thenReturn(new BlogIdentity(7L, 1L, LocalDateTime.now(), 0L,
            null, null, null, BlogAccessMode.PUBLIC, 0L, 0L, "epoch"));
        mockMvc.perform(post("/sys/blog/draft/new?bootstrap=" + bootstrap)
                .header(AuthPrincipalCodec.HEADER_NAME, AuthPrincipalCodec.encode(principal))
                .header(InternalHttpHeaders.AUTHORIZATION_EXPIRES_AT, Long.toString(System.currentTimeMillis() + 45_000)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(7));
        verify(collaborationService, never()).openCreatedDraft(any(), anyLong(), anyList(), anyLong());
    }

    @Test
    void draftSaveReturnsSuccess() throws Exception {
        when(blogService.saveDraft(anyLong(), any(), anyLong(), anyList()))
            .thenReturn(null);

        String body =
            "{\"id\":null,\"title\":\"t\",\"description\":\"d\",\"content\":\"c\","
                + "\"status\":0,\"link\":\"\",\"collaborationEpoch\":\"00000000-0000-0000-0000-000000000001\",\"sensitiveContentList\":[]}";
        mockMvc
            .perform(
                post("/sys/blog/7/draft")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));

        verify(blogService).saveDraft(anyLong(), any(), anyLong(), anyList());
    }

    @ParameterizedTest
    @MethodSource("incompleteBlogText")
    void draftSavePreservesIncompleteText(String field, String title, String description, String content)
        throws Exception {
        mockMvc
            .perform(post("/sys/blog/7/draft")
                .contentType(MediaType.APPLICATION_JSON)
                .content(blogBody(title, description, content)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));

        var draft = ArgumentCaptor.forClass(BlogDraft.class);
        verify(blogService).saveDraft(eq(7L), draft.capture(), eq(1L), eq(List.of()));
        assertEquals(title, draft.getValue().title());
        assertEquals(description, draft.getValue().description());
        assertEquals(content, draft.getValue().content());
        assertEquals(2L, draft.getValue().draftRevision());
    }

    @ParameterizedTest
    @ValueSource(strings = {"title", "description", "content"})
    void draftSaveRejectsNullText(String field) throws Exception {
        mockMvc
            .perform(post("/sys/blog/7/draft")
                .contentType(MediaType.APPLICATION_JSON)
                .content(blogBody(
                    field.equals("title") ? null : "title",
                    field.equals("description") ? null : "description",
                    field.equals("content") ? null : "content")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value(field + " must not be null"));

        verify(blogService, never()).saveDraft(anyLong(), any(), anyLong(), anyList());
    }

    @ParameterizedTest
    @MethodSource("incompleteBlogText")
    void versionSaveRejectsIncompleteText(String field, String title, String description, String content)
        throws Exception {
        mockMvc
            .perform(post("/sys/blog/7/versions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(blogBody(title, description, content)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value(field + " must not be blank"));

        verify(blogService, never()).saveDraftVersion(anyLong(), any(), anyLong(), anyList());
    }

    private static Stream<Arguments> incompleteBlogText() {
        return Stream.concat(
            Stream.of("title", "description", "content")
                .flatMap(field -> Stream.of("", " \t\n")
                    .map(value -> Arguments.of(field,
                        field.equals("title") ? value : "title",
                        field.equals("description") ? value : "description",
                        field.equals("content") ? value : "content"))),
            Stream.of(Arguments.of("title", "", "", "")));
    }

    private static String blogBody(String title, String description, String content) {
        return JsonMapper.builder().build().writeValueAsString(new BlogEntityReq(
            Optional.of(7L), title, description, content, 0, "", List.of(), 2L,
            "00000000-0000-0000-0000-000000000001"));
    }

    @Test
    void savingAVersionReturnsTheUpdatedDraftRevision() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 11, 1, 10, 0);
        BlogVersion version =
            new BlogVersion(
                9L,
                7L,
                2L,
                BlogRevisionOrigin.DRAFT,
                8L,
                "title",
                "description",
                "content",
                "",
                BlogRenderMode.NORMAL,
                null,
                1L,
                now,
                List.of());
        BlogWorkingDraft draft =
            new BlogWorkingDraft(
                4L,
                7L,
                3L,
                8L,
                "title",
                "description",
                "content",
                "",
                BlogRenderMode.NORMAL,
                1L,
                now,
                List.of());
        when(blogService.saveDraftVersion(anyLong(), any(), anyLong(), anyList()))
            .thenReturn(new SavedBlogVersion(draft, version));

        mockMvc
            .perform(
                post("/sys/blog/7/versions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"id\":7,\"draftRevision\":2,\"title\":\"title\","
                            + "\"description\":\"description\",\"content\":\"content\","
                            + "\"status\":0,\"link\":\"\",\"collaborationEpoch\":\"00000000-0000-0000-0000-000000000001\",\"sensitiveContentList\":[]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.draftRevision").value(3))
            .andExpect(jsonPath("$.data.version.id").value(9));
    }

    @Test
    void concurrentUpdateReturnsConflict() throws Exception {
        doThrow(new BaseException(CommonErrorCode.CONFLICT, "blog revision conflict: 7"))
            .when(blogService)
            .saveDraft(anyLong(), any(), anyLong(), anyList());

        String body =
            "{\"id\":7,\"title\":\"t\",\"description\":\"d\",\"content\":\"c\","
                + "\"status\":0,\"link\":\"\",\"collaborationEpoch\":\"00000000-0000-0000-0000-000000000001\",\"sensitiveContentList\":[]}";
        mockMvc
            .perform(
                post("/sys/blog/7/draft")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(CommonErrorCode.CONFLICT.code()));
    }

    @Test
    void publishWithoutAccessModePreservesTheCurrentRestriction() throws Exception {
        mockMvc
            .perform(
                post("/sys/blog/7/publish")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"revisionId\":9}"))
            .andExpect(status().isOk());

        verify(blogService)
            .publish(
                eq(7L),
                eq(9L),
                isNull(),
                isNull(),
                anyLong(),
                anyList());
    }

    @Test
    void aGrantForADifferentRevisionDoesNotIncludeThePublishedBody() throws Exception {
        var principal = new AuthPrincipal(1L, List.of("ROLE_USER"), List.of(), "/sys/blog/7/versions/11");
        mockMvc.perform(post("/sys/blog/7/publish?bootstrap=true&revisionId=11")
                .header(AuthPrincipalCodec.HEADER_NAME, AuthPrincipalCodec.encode(principal))
                .contentType(MediaType.APPLICATION_JSON).content("{\"revisionId\":9}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").doesNotExist());
        verify(blogService).publish(7L, 9L, null, null, 1L, List.of());
    }

    @Test
    void editorPublishRequiresBothPartsOfTheDraftExpectation() throws Exception {
        String epoch = "00000000-0000-0000-0000-000000000001";
        for (String part : List.of("\"draftRevision\":3", "\"collaborationEpoch\":\"" + epoch + "\"")) {
            mockMvc.perform(post("/sys/blog/7/publish").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"revisionId\":9," + part + "}"))
                .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/sys/blog/7/publish").contentType(MediaType.APPLICATION_JSON)
                .content("{\"revisionId\":9,\"draftRevision\":3,\"collaborationEpoch\":\"" + epoch + "\"}"))
            .andExpect(status().isOk());
        verify(blogService).publish(eq(7L), eq(9L), isNull(),
            eq(new DraftExpectation(3L, epoch)), anyLong(), anyList());
    }

    @Test
    void oldIndexedArticlesCanLoadTheirBodyWithoutExpandingTheList() throws Exception {
        var item = new BlogListItem(7L, "old document", "", null, "", 0L, null, null, 0, false, false, 1L);
        when(blogService.findAllBlogs(any(), anyLong(), anyList()))
            .thenReturn(new Page<>(List.of(item), 1, 1, 10, true, true, false, 1));
        mockMvc.perform(get("/sys/blog/blogs?currentPage=1&size=10&compact=true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].content").value("…"))
            .andExpect(jsonPath("$.data.content[0].bodyRef.draft").value(false));
        when(blogService.previewBody(7L, 1L, false, 1L, List.of())).thenReturn("full body");
        mockMvc.perform(get("/sys/blog/blogs?previewId=7&adminRevision=1&draft=false"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("full body"));
        mockMvc.perform(get("/sys/blog/blogs?previewId=7")).andExpect(status().isBadRequest());
    }

    @Test
    void versionListOmitsFullArticleContent() throws Exception {
        LocalDateTime createdAt = LocalDateTime.of(2026, 10, 21, 11, 58, 33);
        BlogVersionSummary summary =
            new BlogVersionSummary(
                9L,
                7L,
                2L,
                BlogRevisionOrigin.DRAFT,
                8L,
                "title",
                null,
                1L,
                createdAt,
                false);
        when(blogService.findVersions(7L, 1, 10, null, 1L, List.of()))
            .thenReturn(new Page<>(List.of(summary), 1, 1, 10, true, true, false, 1));

        mockMvc
            .perform(
                get("/sys/blog/7/versions")
                    .param("currentPage", "1")
                    .param("size", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content[0].title").value("title"))
            .andExpect(jsonPath("$.data.content[0].createdAt").value("2026-10-21 11:58:33"))
            .andExpect(jsonPath("$.data.content[0].content").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].description").doesNotExist());
    }

    @Test
    void deleteBlogsReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                post("/sys/blog/delete").contentType(MediaType.APPLICATION_JSON).content("[1,2,3]"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));
        verify(blogService).deleteBatch(List.of(1L, 2L, 3L), 1L, List.of());
    }

    @Test
    void downloadStreamsTheBlogExportAsAnAttachment() throws Exception {
        LocalDateTime created = LocalDateTime.of(2026, 9, 1, 12, 0);
        BlogIdentity identity =
            new BlogIdentity(
                1L, 1L, created, 0L, 2L, created, null, BlogAccessMode.PUBLIC, 1L, 1L, "00000000-0000-0000-0000-000000000001");
        BlogVersion version =
            new BlogVersion(
                2L,
                1L,
                1L,
                BlogRevisionOrigin.PUBLICATION,
                null,
                "t",
                "d",
                "c",
                "",
                BlogRenderMode.NORMAL,
                created,
                1L,
                created,
                List.of());
        when(exportService.pages(any(), anyLong(), any()))
            .thenReturn(
                Stream.of(
                    new BlogExportPage(
                        List.of(new BlogExportRow(identity, List.of(version))))));

        mockMvc
            .perform(get("/sys/blog/download"))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Disposition", "attachment; filename=blogs.sql"))
            .andExpect(content().string(containsString("INSERT INTO m_blog")))
            .andExpect(content().string(containsString("'t'")));
    }

    @Test
    void setBlogTokenReturnsToken() throws Exception {
        when(collaborationService.issueReadToken(7L, 1L, List.of())).thenReturn("xyz-token");

        mockMvc
            .perform(post("/sys/blog/lock/7").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").value("xyz-token"));
    }

    @Test
    void getAllBlogsReturnsPage() throws Exception {
        BlogListItem item =
            new BlogListItem(1L, "t", null, "蓝".repeat(121), null, null, null, null, null, false, false, 8L);
        Page<BlogListItem> page =
            new Page<>(List.of(item), 1, 1, 10, true, true, false, 1);
        when(blogService.findAllBlogs(any(), anyLong(), anyList())).thenReturn(page);

        mockMvc
            .perform(get("/sys/blog/blogs").param("currentPage", "1").param("size", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content[0].id").value(1))
            .andExpect(jsonPath("$.data.content[0].content").value("蓝".repeat(121)))
            .andExpect(jsonPath("$.data.content[0].bodyRef").doesNotExist());
        mockMvc.perform(get("/sys/blog/blogs?currentPage=1&size=10&compact=true&status=3"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content[0].content").value("蓝".repeat(120)))
            .andExpect(jsonPath("$.data.content[0].bodyRef.adminRevision").value(8))
            .andExpect(jsonPath("$.data.content[0].bodyRef.draft").value(true));
    }

    @Test
    void getDeletedBlogsReturnsPage() throws Exception {
        DeletedBlogItem deleted =
            new DeletedBlogItem(
                7L,
                1L,
                "deleted",
                null,
                "content",
                null,
                null,
                1,
                "a".repeat(64),
                "link",
                5L);
        Page<DeletedBlogItem> page =
            new Page<>(List.of(deleted), 1, 1, 10, true, true, false, 1);
        when(blogService.findDeletedBlogs(1, 10, 1L)).thenReturn(page);

        mockMvc
            .perform(get("/sys/blog/deleted").param("currentPage", "1").param("size", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content[0].id").value(7))
            .andExpect(jsonPath("$.data.content[0].recoveryId").value("a".repeat(64)))
            .andExpect(jsonPath("$.data.empty").value(false));
    }

    @Test
    void recoverDeletedBlogReturnsSuccess() throws Exception {
        mockMvc
            .perform(post("/sys/blog/recover/" + "a".repeat(64)).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));
        verify(blogService).recoverDeletedBlog("a".repeat(64), 1L);
    }

    @Test
    void uploadOssReturnsUrl() throws Exception {
        when(assetService.upload(any(), any(), anyLong(), anyList())).thenReturn("https://oss/x.png");
        MockMultipartFile file =
            new MockMultipartFile("image", "x.png", "image/png", new byte[]{1, 2, 3});

        mockMvc
            .perform(multipart("/sys/blog/oss/upload").file(file))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").value("https://oss/x.png"));
    }

    @Test
    void deleteOssReturnsSuccess() throws Exception {
        mockMvc
            .perform(
                delete("/sys/blog/oss/delete")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"url\":\"https://oss/x.png\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200));
        verify(assetService).delete("https://oss/x.png", null, 1L, List.of());
    }

    @Test
    void getEchoDetailWhenMissingReturns404() throws Exception {
        when(blogService.findEdit(any(), anyLong(), anyList()))
            .thenThrow(new MissException("not found"));

        mockMvc
            .perform(get("/sys/blog/edit/pull/echo").param("blogId", "9"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(1))
            .andExpect(jsonPath("$.msg").value("not found"));
    }

    @Test
    void unknownPathReturns404() throws Exception {
        mockMvc.perform(get("/sys/blog/unknown")).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[0]"})
    void deleteBlogsRejectsEmptyOrInvalidIds(String ids) throws Exception {
        mockMvc
            .perform(post("/sys/blog/delete").contentType(MediaType.APPLICATION_JSON).content(ids))
            .andExpect(status().isBadRequest());

        verify(blogService, never()).deleteBatch(anyList(), anyLong(), anyList());
    }

    @Test
    void invalidBlogBodyIsRejectedBeforeHandler() throws Exception {
        mockMvc
            .perform(
                post("/sys/blog/7/draft")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("collaborationEpoch must not be blank"));

        verify(blogService, never()).saveDraft(anyLong(), any(), anyLong(), anyList());
    }

    @ParameterizedTest
    @CsvSource({
        "0,1,9,sensitiveContent type is invalid",
        "1,4,1,sensitiveContent start/end indices invalid"
    })
    void invalidSensitiveContentIsRejectedBeforeHandler(int start, int end, int type, String message)
        throws Exception {
        String body = """
            {"title":"t","description":"d","content":"abc","status":0,"link":"",
             "collaborationEpoch":"00000000-0000-0000-0000-000000000001",
             "sensitiveContentList":[{"startIndex":%d,"endIndex":%d,"type":%d}]}
            """.formatted(start, end, type);

        mockMvc
            .perform(
                post("/sys/blog/7/draft")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value(message));

        verify(blogService, never()).saveDraft(anyLong(), any(), anyLong(), anyList());
    }

    @Test
    void nonPositivePageIsRejectedBeforeHandler() throws Exception {
        mockMvc
            .perform(get("/sys/blog/blogs").param("currentPage", "0").param("size", "10"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("currentPage must be positive"));

        verify(blogService, never()).findAllBlogs(any(), anyLong(), anyList());
    }

    @Test
    void invalidDateRangeIsRejectedBeforeHandler() throws Exception {
        mockMvc
            .perform(
                get("/sys/blog/blogs")
                    .param("currentPage", "1")
                    .param("size", "10")
                    .param("createStart", "2026-08-02T12:00:00")
                    .param("createEnd", "2026-08-02T11:00:00"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.msg").value("createStart must not be after createEnd"));

        verify(blogService, never()).findAllBlogs(any(), anyLong(), anyList());
    }

    @Test
    void internalViewMutationUsesExplicitViewsPath() throws Exception {
        mockMvc.perform(post("/inner/blog/7/views")).andExpect(status().isOk());
        verify(queries).incrementViews(7L);
    }
}
