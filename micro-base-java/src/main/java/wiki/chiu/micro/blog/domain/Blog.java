package wiki.chiu.micro.blog.domain;

import java.time.LocalDateTime;
import java.util.List;

import wiki.chiu.micro.common.enums.BlogAccessMode;
import wiki.chiu.micro.common.enums.BlogRenderMode;
import wiki.chiu.micro.common.enums.BlogStatusEnum;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;

/**
 * A blog as the application knows it: the persisted state without any persistence, delivery, or
 * messaging dependency.
 */
public record Blog(
    Long id,
    Long userId,
    String title,
    String description,
    String content,
    LocalDateTime created,
    LocalDateTime updated,
    Integer status,
    String link,
    Long readCount,
    Long eventRevision,
    Long adminRevision,
    List<BlogSensitiveSpan> sensitiveContent,
    Recovery recovery) {

    /** Absent on ordinary articles and legacy recycle receipts. */
    public record Recovery(
        LocalDateTime deletedAt, LocalDateTime publishedAt, LocalDateTime offlineAt, Integer accessMode,
        Integer renderMode, BlogWorkingDraft workingDraft) {
    }

    public Blog(
        Long id, Long userId, String title, String description, String content,
        LocalDateTime created, LocalDateTime updated, Integer status, String link, Long readCount,
        Long eventRevision, Long adminRevision, List<BlogSensitiveSpan> sensitiveContent) {
        this(id, userId, title, description, content, created, updated, status, link,
            readCount, eventRevision, adminRevision, sensitiveContent, null);
    }

    public Blog(
        Long id,
        Long userId,
        String title,
        String description,
        String content,
        LocalDateTime created,
        LocalDateTime updated,
        Integer status,
        String link,
        Long readCount,
        Long eventRevision) {
        this(id, userId, title, description, content, created, updated, status, link, readCount,
            eventRevision, null, List.of());
    }

    public Blog(
        Long id,
        Long userId,
        String title,
        String description,
        String content,
        LocalDateTime created,
        LocalDateTime updated,
        Integer status,
        String link,
        Long readCount,
        Long eventRevision,
        List<BlogSensitiveSpan> sensitiveContent) {
        this(
            id,
            userId,
            title,
            description,
            content,
            created,
            updated,
            status,
            link,
            readCount,
            eventRevision,
            null,
            sensitiveContent);
    }

    public Blog {
        sensitiveContent = sensitiveContent == null ? List.of() : List.copyOf(sensitiveContent);
    }

    public boolean draftOnly() {
        return BlogStatusEnum.DRAFT.getCode().equals(status);
    }

    public BlogAccessMode restoredAccess() {
        if (recovery != null && recovery.accessMode() != null) {
            return BlogAccessMode.of(recovery.accessMode());
        }
        return BlogStatusEnum.HIDE.getCode().equals(status) || status == null
            ? BlogAccessMode.RESTRICTED : BlogAccessMode.PUBLIC;
    }

    public LocalDateTime restoredPublicationTime(LocalDateTime now) {
        return recovery == null || recovery.publishedAt() == null ? now : recovery.publishedAt();
    }

    public BlogRenderMode restoredMode() {
        if (recovery != null && recovery.renderMode() != null) {
            return BlogRenderMode.of(recovery.renderMode());
        }
        return sensitiveContent.isEmpty() ? BlogRenderMode.of(status) : BlogRenderMode.SENSITIVE_FILTER;
    }

    public Blog withAdminRevision(Long revision) {
        return new Blog(
            id,
            userId,
            title,
            description,
            content,
            created,
            updated,
            status,
            link,
            readCount,
            eventRevision,
            revision,
            sensitiveContent,
            recovery);
    }

    /** A blank blog that belongs to the given author and has never been written. */
    public static Blog blankFor(Long userId) {
        return new Blog(null, userId, "", "", "", null, null, BlogStatusEnum.NORMAL.getCode(), "", 0L, null);
    }

    public Blog withEventRevision(Long revision) {
        return new Blog(
            id,
            userId,
            title,
            description,
            content,
            created,
            updated,
            status,
            link,
            readCount,
            revision,
            adminRevision,
            sensitiveContent,
            recovery);
    }

}
