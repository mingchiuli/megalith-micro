package wiki.chiu.micro.user.application.port.out;

import static wiki.chiu.micro.common.error.ExceptionMessage.NO_AUTH;

import wiki.chiu.micro.common.exception.MissException;

public interface RegistrationTokenStore {

    String issue(String username);

    boolean exists(String token);

    default void requireValid(String token) {
        if (!exists(token)) {
            throw new MissException(NO_AUTH);
        }
    }

    /** Restore only after a confirmed rollback, never on an ambiguous commit. */
    Runnable consumeForUsername(String token, String username);
}
