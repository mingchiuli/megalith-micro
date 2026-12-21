package wiki.chiu.micro.user.adapter.in.http;

import java.util.List;

import wiki.chiu.micro.common.page.PageAdapter;
import wiki.chiu.micro.user.application.model.UserListing.RoleOption;

public record UserListingVo(PageAdapter<UserEntityVo> users, List<RoleOption> roles) {
}
