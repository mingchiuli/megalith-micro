package wiki.chiu.micro.user.application.model;

import java.time.LocalDateTime;
import java.util.List;

/** Account guard and requested memberships from one statement. Never carries a password. */
public record UserPreparation(
    Long id, Integer status, LocalDateTime lockedUntil, LocalDateTime updated, List<Long> roleIds) {
}
