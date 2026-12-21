package wiki.chiu.micro.user.adapter.in.messaging;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import wiki.chiu.micro.common.message.UserLoggedInMessage;

final class UserMessageConvertor {
    private UserMessageConvertor() {
    }

    static LocalDateTime loginTime(UserLoggedInMessage event) {
        if (event.userId() <= 0 || event.occurredAt() <= 0) {
            throw new IllegalArgumentException("Invalid login event");
        }
        // Match the existing last_login column's local time, not the delivery time.
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(event.occurredAt()), ZoneId.systemDefault());
    }
}
