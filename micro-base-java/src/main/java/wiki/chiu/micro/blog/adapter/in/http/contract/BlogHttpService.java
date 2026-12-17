package wiki.chiu.micro.blog.adapter.in.http.contract;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

import wiki.chiu.micro.common.result.Result;

public interface BlogHttpService {

    @GetExchange("/blog/{blogId}/detail")
    Result<BlogDetailRpcVo> detail(@PathVariable Long blogId, @RequestParam(required = false) Long knownRevisionId);

    @GetExchange("/blog/{blogId}/publication")
    Result<BlogPublicationRpcVo> publication(@PathVariable Long blogId);

    @GetExchange("/blog/{blogId}/publication/{revisionId}/content")
    Result<BlogPublicationContentRpcVo> publicationContent(
        @PathVariable Long blogId, @PathVariable Long revisionId);

    @PostExchange("/blog/{blogId}/views")
    Result<Void> setReadCount(@PathVariable Long blogId);
}
