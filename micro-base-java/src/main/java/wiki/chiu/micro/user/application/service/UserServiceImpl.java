package wiki.chiu.micro.user.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.USER_NOT_EXIST;

import java.util.List;

import wiki.chiu.micro.common.application.model.Page;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.model.UserDraft;
import wiki.chiu.micro.user.application.model.UserListing;
import wiki.chiu.micro.user.application.model.UserView;
import wiki.chiu.micro.user.application.port.in.UserService;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.UserWriter;

public class UserServiceImpl implements UserService {
    private final AccountViewReader views;
    private final UserWriter writer;
    private final UserDraftPersister userDrafts;

    public UserServiceImpl(AccountViewReader views, UserWriter writer, UserDraftPersister userDrafts) {
        this.views = views;
        this.writer = writer;
        this.userDrafts = userDrafts;
    }

    @Override
    public UserView findInfo(Long userId) {
        return views.user(userId).orElseThrow(() -> new MissException(USER_NOT_EXIST));
    }

    @Override
    public void saveOrUpdate(UserDraft userDraft) {
        userDrafts.save(userDraft);
    }

    @Override
    public UserListing listWithRoles(int page, int size) {
        return views.usersWithRoles(page, size);
    }

    @Override
    public Page<UserView> listPage(Integer currentPage, Integer size) {
        return views.users(currentPage, size);
    }

    @Override
    public void deleteUsers(List<Long> ids) {
        writer.deleteUsers(ids);
    }
}
