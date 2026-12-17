package wiki.chiu.micro.user.application.port.out;

import java.util.Optional;

import wiki.chiu.micro.user.application.model.Page;
import wiki.chiu.micro.user.application.model.RoleView;
import wiki.chiu.micro.user.application.model.UserView;

public interface AccountViewReader {
    Page<UserView> users(int page, int size);

    Optional<UserView> user(Long id);

    Page<RoleView> roles(int page, int size);

    Optional<RoleView> role(Long id);
}
