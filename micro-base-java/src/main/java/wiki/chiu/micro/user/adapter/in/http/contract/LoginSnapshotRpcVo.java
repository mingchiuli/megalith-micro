package wiki.chiu.micro.user.adapter.in.http.contract;

public record LoginSnapshotRpcVo(Long userId, String password, Integer status, boolean enabledRole) {
}
