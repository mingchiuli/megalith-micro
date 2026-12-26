package wiki.chiu.micro.common.page;

import java.util.List;

/** HTTP page envelope. Page numbering is defined by the endpoint. */
public record PageAdapter<T>(
    List<T> content,
    long totalElements,
    int pageNumber,
    int pageSize,
    boolean first,
    boolean last,
    boolean empty,
    int totalPages) {}
