package wiki.chiu.micro.blog.application.model;

import java.time.LocalDateTime;
import java.util.List;

import wiki.chiu.micro.common.enums.BlogAccessMode;
import wiki.chiu.micro.common.enums.BlogRenderMode;
import wiki.chiu.micro.common.model.BlogSensitiveSpan;

/** 当前发布快照。仅当调用方持有相同版本时省略正文。 */
public record BlogDetail(
    Long revisionId, Long userId, BlogAccessMode accessMode, LocalDateTime created,
    LocalDateTime publishedAt, Long readCount, String nickname, String avatar, Body body) {

    public record Body(String title, String description, String content, BlogRenderMode renderMode,
        List<BlogSensitiveSpan> sensitiveContent) {
    }
}
