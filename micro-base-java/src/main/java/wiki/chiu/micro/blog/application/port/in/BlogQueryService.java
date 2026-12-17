package wiki.chiu.micro.blog.application.port.in;

import wiki.chiu.micro.blog.application.model.BlogDetail;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;

public interface BlogQueryService {

    BlogDetail detail(Long blogId, Long knownRevisionId);

    BlogIdentity publication(Long blogId);

    BlogVersion publicationContent(Long blogId, Long revisionId);

    void incrementViews(Long blogId);
}
