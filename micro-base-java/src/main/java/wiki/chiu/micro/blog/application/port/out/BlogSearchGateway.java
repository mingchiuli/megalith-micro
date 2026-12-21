package wiki.chiu.micro.blog.application.port.out;

import wiki.chiu.micro.blog.application.model.BlogListItem;
import wiki.chiu.micro.blog.application.model.BlogSearchQuery;
import wiki.chiu.micro.blog.application.model.BlogVersionSummary;
import wiki.chiu.micro.blog.application.model.Page;
import wiki.chiu.micro.blog.domain.BlogIdentity;

public interface BlogSearchGateway {

    Page<BlogListItem> searchAdmin(BlogSearchQuery query);

    Page<BlogVersionSummary> searchVersions(
        BlogIdentity article, int page, int pageSize, String keywords, long userId, boolean allData);

}
