package wiki.chiu.micro.blog.application.service;

import wiki.chiu.micro.blog.application.model.BlogDetail;
import wiki.chiu.micro.blog.application.port.in.BlogQueryService;
import wiki.chiu.micro.blog.application.port.out.BlogDetailReader;
import wiki.chiu.micro.blog.application.port.out.BlogWriter;
import wiki.chiu.micro.common.error.ExceptionMessage;
import wiki.chiu.micro.common.exception.MissException;

public class BlogQueryServiceImpl implements BlogQueryService {

    private final BlogWriter blogWrapper;
    private final BlogDetailReader details;

    public BlogQueryServiceImpl(BlogWriter blogWrapper, BlogDetailReader details) {
        this.details = details;
        this.blogWrapper = blogWrapper;
    }

    @Override
    public BlogDetail detail(Long blogId, Long knownRevisionId) {
        return details.findOnlineDetail(blogId, knownRevisionId)
            .orElseThrow(() -> new MissException(ExceptionMessage.NO_FOUND));
    }

    @Override
    public void incrementViews(Long blogId) {
        blogWrapper.incrementViews(blogId);
    }

}
