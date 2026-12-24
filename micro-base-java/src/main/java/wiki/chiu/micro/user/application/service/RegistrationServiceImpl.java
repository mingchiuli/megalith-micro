package wiki.chiu.micro.user.application.service;

import static wiki.chiu.micro.common.constant.Const.USER;
import static wiki.chiu.micro.common.enums.StatusEnum.NORMAL;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.common.exception.ValidationException;
import wiki.chiu.micro.user.application.model.RegistrationDraft;
import wiki.chiu.micro.user.application.port.in.RegistrationService;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.RegistrationTokenStore;
import wiki.chiu.micro.user.domain.PhonePlaceholderGenerator;

public class RegistrationServiceImpl implements RegistrationService {

    private final RegistrationTokenStore tokens;

    private final AccountViewReader views;

    private final UserDraftPersister userDrafts;

    private final String registerPagePrefix;

    public RegistrationServiceImpl(
        RegistrationTokenStore tokens,
        AccountViewReader views,
        UserDraftPersister userDrafts,
        String registerPagePrefix) {
        this.tokens = tokens;
        this.views = views;
        this.userDrafts = userDrafts;
        this.registerPagePrefix = registerPagePrefix;
    }

    @Override
    public String issuePage(String username) {
        String token = tokens.issue(username);
        return hasLength(username)
            ? registerPagePrefix
                + token
                + "?username="
                + URLEncoder.encode(username, StandardCharsets.UTF_8)
            : registerPagePrefix + token;
    }

    @Override
    public boolean isPageValid(String token) {
        return tokens.exists(token);
    }

    @Override
    public void register(RegistrationDraft request) {
        var roles = List.of(USER);
        var expected = views.prepareUser(null, request.username(), roles);
        if (StatusEnum.HIDE.getCode().equals(expected.status()) || expected.roleIds().size() != 1) {
            throw new ValidationException("registration arguments are invalid");
        }
        RegistrationDraft normalized =
            hasLength(request.phone())
                ? request
                : request.withPhone(PhonePlaceholderGenerator.generate());
        var user = UserModelConvertor.toUserDraft(normalized, expected.id(), NORMAL.getCode(), roles);
        var onRollback = tokens.consumeForUsername(request.token(), request.username());
        userDrafts.persist(user, expected, onRollback);
    }

    private static boolean hasLength(String value) {
        return value != null && !value.isEmpty();
    }
}
