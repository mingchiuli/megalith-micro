package wiki.chiu.micro.blog.application.model;

import wiki.chiu.micro.blog.domain.Blog;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;
import wiki.chiu.micro.common.enums.BlogRenderMode;

public record BlogDeletionTarget(
    Blog blog, BlogIdentity identity, BlogRenderMode renderMode, BlogWorkingDraft workingDraft) {

    public BlogDeletionTarget(Blog blog, BlogIdentity identity) {
        this(blog, identity, BlogRenderMode.of(blog.status()), null);
    }
}
