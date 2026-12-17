package wiki.chiu.micro.blog.application.port.out;

import java.util.Optional;

import wiki.chiu.micro.blog.application.model.BlogDetail;

public interface BlogDetailReader {

    Optional<BlogDetail> findOnlineDetail(Long blogId, Long knownRevisionId);
}
