package wiki.chiu.micro.user.application.service;

import wiki.chiu.micro.common.exception.ValidationException;
import wiki.chiu.micro.user.application.model.UserDraft;
import wiki.chiu.micro.user.application.model.UserPreparation;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.PasswordHasher;
import wiki.chiu.micro.user.application.port.out.UserWriter;

/**
 * Persists a user draft together with its roles. Shared by the admin user use case and
 * self-registration, so it is an application collaborator rather than an input port.
 */
public class UserDraftPersister {

    private final AccountViewReader views;

    private final UserWriter writer;

    private final PasswordHasher passwordHasher;

    public UserDraftPersister(AccountViewReader views, UserWriter writer, PasswordHasher passwordHasher) {
        this.views = views;
        this.writer = writer;
        this.passwordHasher = passwordHasher;
    }

    public void save(UserDraft userDraft) {
        var expected = views.prepareUser(userDraft.id(), null, userDraft.roles());
        persist(userDraft, expected, null);
    }

    void persist(UserDraft draft, UserPreparation expected, Runnable onRollback) {
        if (expected.roleIds().size() != draft.roles().stream().distinct().count()) {
            throw new ValidationException("unknown role");
        }
        boolean keep = draft.id() != null && (draft.password() == null || draft.password().isEmpty());
        var hashed = draft.withPassword(keep ? null : passwordHasher.hash(draft.password()));
        writer.saveOrUpdate(UserModelConvertor.toUser(hashed), expected, onRollback);
    }
}
