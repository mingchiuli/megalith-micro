package wiki.chiu.micro.user.adapter.in.http;

import java.util.List;

public record AuthorityListingVo(List<AuthorityVo> authorities, List<RouteServiceVo> services) {
}
