package wiki.chiu.micro.user.application.port.out;

import java.util.List;

import wiki.chiu.micro.user.application.model.UserPreparation;
import wiki.chiu.micro.user.domain.User;

public interface UserWriter {

    void saveOrUpdate(User user, UserPreparation expected, Runnable onRollback);

    void deleteUsers(List<Long> ids);
}
