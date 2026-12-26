package wiki.chiu.micro.blog.application.port.out;

import wiki.chiu.micro.blog.application.model.BlogListItem;
import wiki.chiu.micro.blog.application.model.BlogSearchQuery;
import wiki.chiu.micro.blog.application.model.BlogVersionSummary;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.common.application.model.Page;

public interface BlogSearchGateway {

    Page<BlogListItem> searchAdmin(BlogSearchQuery query);

    Page<BlogVersionSummary> searchVersions(
        BlogIdentity article, int page, int pageSize, String keywords, long userId, boolean allData);

}
