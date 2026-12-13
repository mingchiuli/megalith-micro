package wiki.chiu.micro.user.adapter.in.http;

import java.util.Optional;

public record AuthorityEntityReq(
    Optional<Long> id,
    String code,
    String remark,
    String protocol,
    String methodType,
    String routePattern,
    Long serviceId,
    Integer type,
    Integer status) {
}
