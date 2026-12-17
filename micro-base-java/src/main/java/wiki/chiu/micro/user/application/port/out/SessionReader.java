package wiki.chiu.micro.user.application.port.out;

import java.util.Optional;

import wiki.chiu.micro.user.application.model.AuthorizationSnapshot;
import wiki.chiu.micro.user.application.model.LoginSnapshot;

public interface SessionReader {
    Optional<LoginSnapshot> login(String login);

    AuthorizationSnapshot authorization(Long userId);
}
