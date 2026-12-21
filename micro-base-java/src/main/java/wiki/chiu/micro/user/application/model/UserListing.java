package wiki.chiu.micro.user.application.model;

import java.util.List;

public record UserListing(Page<UserView> users, List<RoleOption> roles) {
    public record RoleOption(String code, String name) {
    }
}
