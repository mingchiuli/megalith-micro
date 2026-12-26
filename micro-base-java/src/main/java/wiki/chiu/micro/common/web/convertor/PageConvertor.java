package wiki.chiu.micro.common.web.convertor;

import java.util.List;

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.page.PageAdapter;

/** Preserve the listing's pagination conventions when rendering the HTTP envelope. */
public final class PageConvertor {
    private PageConvertor() {
    }

    public static <T> PageAdapter<T> of(Page<?> page, List<T> content) {
        return new PageAdapter<>(content, page.totalElements(), page.pageNumber(), page.pageSize(),
            page.first(), page.last(), page.empty(), page.totalPages());
    }
}
