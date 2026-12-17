package wiki.chiu.micro.user.adapter.out.persistence.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import wiki.chiu.micro.user.adapter.out.persistence.entity.RoleEntity;

/**
 * @author mingchiuli
 * @create 2022-11-27 11:52 am
 */
public interface RoleRepository extends JpaRepository<RoleEntity, Long> {

    @Modifying
    @Query(value =
        """
        UPDATE m_role
        SET name = :name,
            code = :code,
            remark = :remark,
            status = :status,
            updated = :updated
        WHERE id = :id AND BINARY code <=> BINARY :previousCode
        """, nativeQuery = true)
    int updateDetails(
        @Param("id") Long id,
        @Param("previousCode") String previousCode,
        @Param("name") String name,
        @Param("code") String code,
        @Param("remark") String remark,
        @Param("status") Integer status,
        @Param("updated") LocalDateTime updated);

    default int updateDetails(RoleEntity entity, String previousCode, LocalDateTime updated) {
        return updateDetails(
            entity.getId(),
            previousCode,
            entity.getName(),
            entity.getCode(),
            entity.getRemark(),
            entity.getStatus(),
            updated);
    }

    List<RoleEntity> findByCodeIn(List<String> roles);

    List<RoleEntity> findByStatus(Integer status);
}
