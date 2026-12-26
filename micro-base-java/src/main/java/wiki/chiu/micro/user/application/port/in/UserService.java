package wiki.chiu.micro.user.application.port.in;

import java.util.List;

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.user.application.model.UserDraft;
import wiki.chiu.micro.user.application.model.UserListing;
import wiki.chiu.micro.user.application.model.UserView;

public interface UserService {

    void saveOrUpdate(UserDraft userEntityReq);

    UserListing listWithRoles(int page, int size);

    Page<UserView> listPage(Integer currentPage, Integer size);

    UserView findInfo(Long id);

    void deleteUsers(List<Long> ids);
}
