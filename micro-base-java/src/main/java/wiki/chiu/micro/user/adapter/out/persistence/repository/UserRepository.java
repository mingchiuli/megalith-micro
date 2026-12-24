package wiki.chiu.micro.user.adapter.out.persistence.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import wiki.chiu.micro.user.adapter.out.persistence.entity.UserEntity;
import wiki.chiu.micro.user.application.model.UserPreparation;

/**
 * @author mingchiuli
 * @create 2022-11-27 11:53 am
 */
public interface UserRepository extends JpaRepository<UserEntity, Long> {

    @Modifying
    @Query(
        """
        UPDATE UserEntity entity
        SET entity.username = :username,
            entity.nickname = :nickname,
            entity.avatar = :avatar,
            entity.email = :email,
            entity.phone = :phone,
            entity.password = COALESCE(:password, entity.password),
            entity.passwordLockedUntil = CASE WHEN :status = :oldStatus THEN entity.passwordLockedUntil ELSE NULL END,
            entity.status = :status,
            entity.updated = :updated
        WHERE entity.id = :id
          AND entity.status IS NOT DISTINCT FROM :oldStatus
          AND entity.passwordLockedUntil IS NOT DISTINCT FROM :oldLockedUntil
          AND entity.updated IS NOT DISTINCT FROM :oldUpdated
        """)
    int updateDetails(
        @Param("id") Long id,
        @Param("username") String username,
        @Param("nickname") String nickname,
        @Param("avatar") String avatar,
        @Param("email") String email,
        @Param("phone") String phone,
        @Param("password") String password,
        @Param("status") Integer status,
        @Param("oldStatus") Integer oldStatus,
        @Param("oldLockedUntil") LocalDateTime oldLockedUntil,
        @Param("oldUpdated") LocalDateTime oldUpdated,
        @Param("updated") LocalDateTime updated);

    default int updateDetails(UserEntity entity, UserPreparation expected, LocalDateTime updated) {
        return updateDetails(
            entity.getId(),
            entity.getUsername(),
            entity.getNickname(),
            entity.getAvatar(),
            entity.getEmail(),
            entity.getPhone(),
            entity.getPassword(),
            entity.getStatus(),
            expected.status(),
            expected.lockedUntil(),
            expected.updated(),
            updated);
    }

    Optional<UserEntity> findByEmail(String email);

    @Modifying
    @Query("""
        UPDATE UserEntity u SET u.lastLogin = ?2
        WHERE u.id = ?1 AND (u.lastLogin IS NULL OR u.lastLogin < ?2)
        """)
    void recordLoginTime(Long userId, LocalDateTime time);

    // MariaDB's local_datetime rendering loses microseconds; cast the dialect's current timestamp instead.
    @Query(
        """
        UPDATE UserEntity user
        SET user.status = :lockedStatus,
            user.passwordLockedUntil = timestampadd(second, :lockSeconds, cast(CURRENT_TIMESTAMP as LocalDateTime))
        WHERE user.id = :userId
          AND user.status = :normalStatus
          AND user.passwordLockedUntil IS NULL
        """)
    @Modifying
    int lockAfterPasswordFailures(Long userId, int normalStatus, int lockedStatus, long lockSeconds);

    @Query(
        """
            SELECT user.id
            FROM UserEntity user
            WHERE user.status = :lockedStatus
              AND user.passwordLockedUntil <= CURRENT_TIMESTAMP
            ORDER BY user.passwordLockedUntil, user.id
            """)
    List<Long> findExpiredPasswordLockIds(Integer lockedStatus, Pageable pageable);

    @Query(
        """
            UPDATE UserEntity user
            SET user.status = :normalStatus,
                user.passwordLockedUntil = NULL
            WHERE user.id IN :userIds
              AND user.status = :lockedStatus
              AND user.passwordLockedUntil IS NOT NULL
              AND user.passwordLockedUntil <= CURRENT_TIMESTAMP
            """)
    @Modifying
    int unlockExpiredPasswordLocks(List<Long> userIds, Integer lockedStatus, Integer normalStatus);

    Optional<UserEntity> findByPhone(String loginSMS);

    default List<Long> findExpiredPasswordLockIds(Integer lockedStatus, int batchSize) {
        return findExpiredPasswordLockIds(lockedStatus, PageRequest.of(0, batchSize));
    }
}
