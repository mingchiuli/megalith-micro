package wiki.chiu.micro.user.application.model;

import java.util.List;

public record AuthorizationSnapshot(
    UserAccess access, List<RoleAuthorization> roles, List<ResolvedAuthority> routes) {
}
