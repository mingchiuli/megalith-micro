package wiki.chiu.micro.user.adapter.in.http.contract;

import java.util.List;
import java.util.Set;

public record LoginSnapshotRpcVo(
    Long userId, String password, Integer status, boolean enabledRole,
    String nickname, String avatar, List<MenuRpcVo> menus, Set<String> authorityCodes) {
}
