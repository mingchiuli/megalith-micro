package wiki.chiu.micro.common.application.model;

import java.util.List;

/** Framework-free query result. The HTTP adapter owns the wire envelope. */
public record Page<T>(
    List<T> content,
    long totalElements,
    int pageNumber,
    int pageSize,
    boolean first,
    boolean last,
    boolean empty,
    int totalPages) {

    public Page {
        content = List.copyOf(content);
    }

    public static <T> Page<T> oneBased(List<T> content, long total, int page, int size) {
        int pages = Math.toIntExact(Math.ceilDiv(total, size));
        return new Page<>(content, total, page, size, page == 1, page >= pages, total == 0, pages);
    }

    /** Account queries take a one-based page but report a zero-based index and page-local emptiness. */
    public static <T> Page<T> zeroBasedResult(List<T> content, long total, int page, int size) {
        int pages = Math.toIntExact(Math.ceilDiv(total, size));
        return new Page<>(content, total, page - 1, size, page == 1, page >= pages, content.isEmpty(), pages);
    }

    public <R> Page<R> withContent(List<R> content) {
        return new Page<>(content, totalElements, pageNumber, pageSize, first, last, empty, totalPages);
    }
}
