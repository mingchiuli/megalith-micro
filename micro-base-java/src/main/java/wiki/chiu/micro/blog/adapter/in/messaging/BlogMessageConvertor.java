package wiki.chiu.micro.blog.adapter.in.messaging;

import wiki.chiu.micro.blog.application.model.RecycleBlogCommand;
import wiki.chiu.micro.blog.domain.Blog;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.enums.BlogOperateEnum;
import wiki.chiu.micro.common.message.BlogChangedMessage;

public final class BlogMessageConvertor {

    private BlogMessageConvertor() {
    }

    public static RecycleBlogCommand toCommand(BlogChangedMessage event) {
        BlogOperateEnum operation = BlogOperateEnum.of(event.operation());
        var snapshot = event.blogSnapshot();
        var draft = event.workingDraft();
        var recovery = operation != BlogOperateEnum.REMOVE || snapshot == null ? null : new Blog.Recovery(
            event.deletedAt(), snapshot.publishedAt(), snapshot.offlineAt(), snapshot.accessMode(), snapshot.renderMode(),
            draft == null ? null : new BlogWorkingDraft(null, snapshot.id(), draft.draftRevision(),
                draft.basePublishedRevisionId(), draft.title(), draft.description(), draft.content(),
                draft.link(), draft.renderMode(), draft.updatedBy(), draft.updatedAt(), draft.sensitiveContent()));
        Blog blog = snapshot == null ? null : new Blog(
            snapshot.id(), snapshot.userId(), snapshot.title(), snapshot.description(), snapshot.content(),
            snapshot.created(), snapshot.updated(), snapshot.status(), snapshot.link(), snapshot.readCount(),
            snapshot.revision(), event.adminRevision(), snapshot.sensitiveContent(), recovery);
        return new RecycleBlogCommand(event.eventId(), operation, event.operatorUserId(), blog);
    }
}
