package wiki.chiu.micro.common.message;

import java.time.LocalDateTime;

import wiki.chiu.micro.common.model.BlogDraftSnapshot;
import wiki.chiu.micro.common.model.BlogSnapshot;

public record BlogChangedMessage(
    String eventId,
    Integer operation,
    Long revision,
    Long operatorUserId,
    BlogSnapshot blogSnapshot,
    Long adminRevision,
    Long previousPublishedRevisionId,
    LocalDateTime deletedAt,
    BlogDraftSnapshot workingDraft) {

    public BlogChangedMessage(
        String eventId, Integer operation, Long revision, Long operatorUserId,
        BlogSnapshot blogSnapshot, Long adminRevision, Long previousPublishedRevisionId) {
        this(eventId, operation, revision, operatorUserId, blogSnapshot, adminRevision,
            previousPublishedRevisionId, null, null);
    }

    public BlogChangedMessage(
        String eventId, Integer operation, Long revision, Long operatorUserId,
        BlogSnapshot blogSnapshot, Long adminRevision) {
        this(eventId, operation, revision, operatorUserId, blogSnapshot, adminRevision, null);
    }

    public BlogChangedMessage(
        String eventId,
        Integer operation,
        Long revision,
        Long operatorUserId,
        BlogSnapshot blogSnapshot) {
        this(eventId, operation, revision, operatorUserId, blogSnapshot, null);
    }
}
