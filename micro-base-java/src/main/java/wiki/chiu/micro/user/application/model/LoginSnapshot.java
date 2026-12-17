package wiki.chiu.micro.user.application.model;

/** Only the fields needed to authenticate a login. Never cache this projection. */
public record LoginSnapshot(Long userId, String password, Integer status, boolean enabledRole) {
}
