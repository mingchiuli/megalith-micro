package wiki.chiu.micro.blog.application.model;

import java.time.LocalDateTime;

/**
 * A blog as it appears in the administration list.
 */
public record BlogListItem(
    Long id,
    String title,
    String description,
    String content,
    String link,
    Long readCount,
    LocalDateTime created,
    LocalDateTime updated,
    Integer status,
    boolean hasDraft,
    boolean draftNewer,
    Long adminRevision) {}
