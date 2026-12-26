package wiki.chiu.micro.blog.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import wiki.chiu.micro.blog.application.model.BlogDownloadQuery;
import wiki.chiu.micro.blog.application.model.BlogExportPage;
import wiki.chiu.micro.blog.application.model.BlogExportRow;
import wiki.chiu.micro.blog.application.model.BlogListItem;
import wiki.chiu.micro.blog.application.model.BlogQuery;
import wiki.chiu.micro.blog.application.model.BlogReadCount;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringReader;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringWriter;
import wiki.chiu.micro.blog.application.port.out.BlogQueryStore;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.BlogSearchGateway;
import wiki.chiu.micro.blog.application.port.out.BlogWriter;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.enums.BlogAccessMode;

class BlogSearchReadbackTest {

    private final BlogQueryStore blogs = mock(BlogQueryStore.class);
    private final BlogSearchGateway search = mock(BlogSearchGateway.class);
    private final BlogRuntimeStore runtime = mock(BlogRuntimeStore.class);
    private final BlogAuthoringReader authoring = mock(BlogAuthoringReader.class);
    private final BlogServiceImpl service = new BlogServiceImpl(
        blogs,
        runtime,
        mock(BlogWriter.class),
        search,
        new BlogAccessPolicy(),
        authoring,
        mock(BlogAuthoringWriter.class));

    @Test
    void adminListUsesIndexedCountsWithoutDatabaseOrRedisReads() {
        when(search.searchAdmin(any())).thenReturn(adminPage(3L, 2L, 1L));

        var result = service.findAllBlogs(new BlogQuery(1, 10, "", null, null, null), 42L, List.of());

        assertThat(result.content()).extracting(value -> value.id()).containsExactly(3L, 2L, 1L);
        assertThat(result.content().getFirst().readCount()).isZero();
        assertThat(result.totalElements()).isEqualTo(3);
        verify(search).searchAdmin(any());
        verifyNoInteractions(blogs, runtime);
    }

    @Test
    void fillsOnlyMissingCountsWithoutChangingPageOrderOrReplacingIndexedZero() {
        var page = adminPage(3L, 2L, 1L);
        when(search.searchAdmin(any())).thenReturn(page.withContent(page.content().stream()
            .map(item -> item.id() == 2L ? item : BlogModelConvertor.withReadCount(item, null))
            .toList()));
        when(blogs.findReadCountsByIds(List.of(3L, 1L))).thenReturn(List.of(new BlogReadCount(1L, 9L)));

        var result = service.findAllBlogs(new BlogQuery(1, 10, "", null, null, null), 42L, List.of());

        assertThat(result.content()).extracting(BlogListItem::readCount).containsExactly(null, 0L, 9L);
        verify(blogs).findReadCountsByIds(List.of(3L, 1L));
        verifyNoInteractions(runtime);
    }

    @Test
    void anEsFailureDoesNotStartAnIndependentDatabaseQuery() {
        when(search.searchAdmin(any())).thenThrow(new IllegalStateException("es unavailable"));

        assertThatThrownBy(() -> service.findAllBlogs(
            new BlogQuery(1, 10, null, null, null, null), 42L, List.of())).hasMessage("es unavailable");

        verifyNoInteractions(blogs, runtime);
    }

    @Test
    void exportUsesEsAndDoesNotIncludeRowsOutsideTheCurrentUserScope() {
        when(search.searchAdmin(any())).thenReturn(adminPage(3L, 2L, 1L, 99L));
        when(authoring.exportRows(List.of(3L, 2L, 1L, 99L), 42L, false))
            .thenReturn(List.of(new BlogExportRow(identity(1L, 42L), List.of()),
                new BlogExportRow(identity(2L, 7L), List.of()), new BlogExportRow(identity(3L, 42L), List.of())));

        List<BlogExportPage> pages =
            new BlogExportServiceImpl(search, authoring)
                .pages(new BlogDownloadQuery(null, null, null, null), 42L, List.of())
                .toList();

        assertThat(pages).hasSize(1);
        assertThat(pages.getFirst().blogs())
            .extracting(row -> row.blog().id())
            .containsExactly(3L, 1L);
        assertThat(pages.getFirst().revisions()).isEmpty();
        verify(authoring).exportRows(List.of(3L, 2L, 1L, 99L), 42L, false);
        verify(authoring, never()).findIdentity(any());
    }

    private Page<BlogListItem> adminPage(Long... ids) {
        var date = LocalDateTime.of(2026, 9, 1, 12, 0);
        return new Page<>(
            Arrays.stream(ids)
                .map(
                    id ->
                        new BlogListItem(
                            id,
                            "article-" + id,
                            "description",
                            "content",
                            "",
                            0L,
                            date,
                            date,
                            0, false, false, 8L))
                .toList(),
            (long) ids.length,
            1,
            10,
            true,
            true,
            false,
            ids.length == 0 ? 0 : 1);
    }

    private BlogIdentity identity(long id, long userId) {
        var date = LocalDateTime.of(2026, 9, 1, 12, 0);
        return new BlogIdentity(
            id, userId, date, 0L, null, null, null, BlogAccessMode.PUBLIC, 0L, 0L, "00000000-0000-0000-0000-000000000001");
    }
}
