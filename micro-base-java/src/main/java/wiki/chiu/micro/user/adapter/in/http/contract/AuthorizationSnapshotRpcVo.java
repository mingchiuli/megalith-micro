package wiki.chiu.micro.user.adapter.in.http.contract;

import java.util.List;

public record AuthorizationSnapshotRpcVo(
    UserAccessRpcVo access, List<RoleAuthorizationRpcVo> roles, List<AuthorityRpcVo> routes) {
}
