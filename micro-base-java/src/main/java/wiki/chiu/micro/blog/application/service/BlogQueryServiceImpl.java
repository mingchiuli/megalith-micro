package wiki.chiu.micro.blog.application.service;

import wiki.chiu.micro.blog.application.model.BlogDetail;
import wiki.chiu.micro.blog.application.port.in.BlogQueryService;
import wiki.chiu.micro.blog.application.port.out.BlogAuthoringReader;
import wiki.chiu.micro.blog.application.port.out.BlogDetailReader;
import wiki.chiu.micro.blog.application.port.out.BlogWriter;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;
import wiki.chiu.micro.common.error.CommonErrorCode;
import wiki.chiu.micro.common.error.ExceptionMessage;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.exception.MissException;

public class BlogQueryServiceImpl implements BlogQueryService {

    private final BlogWriter blogWrapper;
    private final BlogAuthoringReader authoring;
    private final BlogDetailReader details;

    public BlogQueryServiceImpl(BlogWriter blogWrapper, BlogAuthoringReader authoring, BlogDetailReader details) {
        this.details = details;
        this.authoring = authoring;
        this.blogWrapper = blogWrapper;
    }

    @Override
    public BlogDetail detail(Long blogId, Long knownRevisionId) {
        return details.findOnlineDetail(blogId, knownRevisionId)
            .orElseThrow(() -> new MissException(ExceptionMessage.NO_FOUND));
    }

    @Override
    public BlogIdentity publication(Long blogId) {
        return authoring.findIdentity(blogId).filter(BlogIdentity::online)
            .orElseThrow(() -> new MissException(ExceptionMessage.NO_FOUND));
    }

    @Override
    public BlogVersion publicationContent(Long blogId, Long revisionId) {
        BlogVersion current = authoring.findOnlineVersion(blogId)
            .orElseThrow(() -> new MissException(ExceptionMessage.NO_FOUND));
        if (!current.id().equals(revisionId)) {
            throw new BaseException(CommonErrorCode.CONFLICT, "published version changed");
        }
        return current;
    }

    @Override
    public void incrementViews(Long blogId) {
        blogWrapper.incrementViews(blogId);
    }

}
