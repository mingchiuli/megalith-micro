package wiki.chiu.micro.blog.application.port.in;

import wiki.chiu.micro.blog.application.model.BlogDetail;

public interface BlogQueryService {

    BlogDetail detail(Long blogId, Long knownRevisionId);

    void incrementViews(Long blogId);
}
