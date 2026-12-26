package wiki.chiu.micro.user.application.port.out;

import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.user.application.model.RoleView;
import wiki.chiu.micro.user.application.model.UserListing;
import wiki.chiu.micro.user.application.model.UserPreparation;
import wiki.chiu.micro.user.application.model.UserView;

public interface AccountViewReader {
    UserPreparation prepareUser(Long id, String registrationName, List<String> roles);

    UserListing usersWithRoles(int page, int size);

    Page<UserView> users(int page, int size);

    Optional<UserView> user(Long id);

    Page<RoleView> roles(int page, int size);

    Optional<RoleView> role(Long id);
}
