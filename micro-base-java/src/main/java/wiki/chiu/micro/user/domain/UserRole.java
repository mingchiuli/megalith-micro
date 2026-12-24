package wiki.chiu.micro.user.domain;

import java.time.LocalDateTime;

/**
 * The link between an account and a role.
 */
public record UserRole(Long id, Long userId, Long roleId, LocalDateTime created, LocalDateTime updated) {
}
