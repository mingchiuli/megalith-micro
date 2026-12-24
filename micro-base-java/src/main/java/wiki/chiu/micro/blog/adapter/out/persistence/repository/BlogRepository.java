package wiki.chiu.micro.blog.adapter.out.persistence.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.NonNull;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogEntity;
import wiki.chiu.micro.blog.application.model.BlogOwnership;
import wiki.chiu.micro.blog.application.model.BlogReadCount;

public interface BlogRepository extends JpaRepository<@NonNull BlogEntity, @NonNull Long> {

    @Query("""
        SELECT new wiki.chiu.micro.blog.application.model.BlogOwnership(
            (SELECT b.userId FROM BlogEntity b WHERE b.id = :id), r.link)
        FROM BlogRevisionEntity r
        WHERE r.blogId = :id AND r.id = (SELECT b.publishedRevisionId FROM BlogEntity b WHERE b.id = :id)
        """)
    Optional<BlogOwnership> publishedOwner(@Param("id") Long id);

    @Query("""
        SELECT new wiki.chiu.micro.blog.application.model.BlogOwnership(
            b.userId, (SELECT r.link FROM BlogRevisionEntity r
                       WHERE r.blogId = b.id AND r.id = b.publishedRevisionId))
        FROM BlogEntity b WHERE b.id = :id
        """)
    Optional<BlogOwnership> assetOwner(@Param("id") Long id);

    @Query("""
        SELECT new wiki.chiu.micro.blog.application.model.BlogReadCount(b.id, COALESCE(b.readCount, 0L))
        FROM BlogEntity b WHERE b.id IN :ids
        """)
    List<BlogReadCount> findReadCountsByIds(@Param("ids") List<Long> ids);

    @Modifying
    @Query(
        """
        INSERT INTO BlogEntity
            (id, userId, created, readCount, accessMode, publicationRevision, adminRevision, collaborationEpoch,
             historyGeneration, offlineAt)
        VALUES (:id, :userId, :created, :readCount, :accessMode, :publicationRevision, :adminRevision,
                :collaborationEpoch, 0L, :offlineAt)
        """)
    int insertRecovered(
        @Param("id") Long id,
        @Param("userId") Long userId,
        @Param("created") LocalDateTime created,
        @Param("readCount") Long readCount,
        @Param("accessMode") Integer accessMode,
        @Param("publicationRevision") Long publicationRevision,
        @Param("adminRevision") Long adminRevision, @Param("collaborationEpoch") String collaborationEpoch,
        @Param("offlineAt") LocalDateTime offlineAt);

    @Modifying
    @Query("""
        UPDATE BlogEntity b SET b.historyGeneration = :revisionId
        WHERE b.id = :id AND b.publishedRevisionId IS NULL AND b.historyGeneration = 0
        """)
    int attachRecoveredDraft(Long id, Long revisionId);

    @Modifying
    @Query("UPDATE BlogEntity b SET b.collaborationEpoch = :nextEpoch WHERE b.id = :id AND b.collaborationEpoch = :expectedEpoch")
    int rotateEpoch(Long id, String expectedEpoch, String nextEpoch);

    @Modifying
    @Query(
        """
        UPDATE BlogEntity blog
        SET blog.historyGeneration = :revisionId,
            blog.publishedRevisionId = :revisionId,
            blog.publishedAt = :publishedAt,
            blog.publicationRevision = :publicationRevision
        WHERE blog.id = :id AND blog.publishedRevisionId IS NULL
        """)
    int attachRecoveredPublication(
        @Param("id") Long id,
        @Param("revisionId") Long revisionId,
        @Param("publishedAt") LocalDateTime publishedAt,
        @Param("publicationRevision") Long publicationRevision);

    @Query(
        """
        SELECT new wiki.chiu.micro.blog.application.model.BlogReadCount(
            blog.id, COALESCE(blog.readCount, 0L))
        FROM BlogEntity blog
        WHERE blog.publishedRevisionId IS NOT NULL AND blog.id > :afterId
        ORDER BY blog.id ASC
        """)
    List<BlogReadCount> findReadCountsAfter(@Param("afterId") long afterId, Pageable pageable);

    List<BlogEntity> findByPublishedRevisionIdIsNotNullAndIdGreaterThanOrderByIdAsc(
        Long afterId, Pageable pageable);

    List<BlogEntity> findByIdGreaterThanOrderByIdAsc(Long afterId, Pageable pageable);

    @Query(
        value = "UPDATE BlogEntity blog SET blog.readCount = COALESCE(blog.readCount, 0L) + ?2 WHERE blog.id = ?1")
    @Modifying
    void incrementViews(Long id, long delta);

    @Modifying
    @Query(
        """
        UPDATE BlogEntity blog
        SET blog.adminRevision = COALESCE(blog.adminRevision, 0) + 1
        WHERE blog.id = :id
          AND COALESCE(blog.publicationRevision, 0) = :publicationRevision
          AND COALESCE(blog.adminRevision, 0) = :adminRevision
          AND blog.collaborationEpoch = :collaborationEpoch
        """)
    int reserveDeletion(
        @Param("id") Long id,
        @Param("publicationRevision") Long publicationRevision,
        @Param("adminRevision") Long adminRevision,
        @Param("collaborationEpoch") String collaborationEpoch);

    @Modifying
    @Query(
        """
        DELETE FROM BlogEntity blog
        WHERE blog.id = :id
          AND COALESCE(blog.publicationRevision, 0) = :publicationRevision
          AND COALESCE(blog.adminRevision, 0) = :adminRevision
          AND blog.collaborationEpoch = :collaborationEpoch
        """)
    int deleteByIdAndRevisions(
        @Param("id") Long id,
        @Param("publicationRevision") Long publicationRevision,
        @Param("adminRevision") Long adminRevision, @Param("collaborationEpoch") String collaborationEpoch);

    long countByPublishedRevisionIdIsNotNull();

    @Modifying
    @Query(
        """
        UPDATE BlogEntity blog
        SET blog.adminRevision = COALESCE(blog.adminRevision, 0) + 1
        WHERE blog.id = :id
          AND COALESCE(blog.adminRevision, 0) = :expectedAdminRevision
          AND blog.collaborationEpoch = :collaborationEpoch
        """)
    int bumpAdminRevision(
        @Param("id") Long id,
        @Param("expectedAdminRevision") Long expectedAdminRevision, @Param("collaborationEpoch") String collaborationEpoch);

    @Modifying
    @Query(
        """
        UPDATE BlogEntity blog
        SET blog.publishedRevisionId = :revisionId,
            blog.publishedAt = :publishedAt,
            blog.offlineAt = NULL,
            blog.collaborationEpoch = :nextEpoch,
            blog.accessMode = CASE
                WHEN :accessMode IS NULL THEN blog.accessMode
                ELSE :accessMode
            END,
            blog.publicationRevision = COALESCE(blog.publicationRevision, 0) + 1,
            blog.adminRevision = COALESCE(blog.adminRevision, 0) + 1
        WHERE blog.id = :id
          AND COALESCE(blog.publicationRevision, 0) = :expectedPublicationRevision
          AND COALESCE(blog.adminRevision, 0) = :expectedAdminRevision
          AND blog.collaborationEpoch = :collaborationEpoch
        """)
    int publish(
        @Param("id") Long id,
        @Param("revisionId") Long revisionId,
        @Param("nextEpoch") String nextEpoch,
        @Param("publishedAt") LocalDateTime publishedAt,
        @Param("accessMode") Integer accessMode,
        @Param("expectedPublicationRevision") Long expectedPublicationRevision,
        @Param("expectedAdminRevision") Long expectedAdminRevision, @Param("collaborationEpoch") String collaborationEpoch);

    @Modifying
    @Query(
        """
        UPDATE BlogEntity blog
        SET blog.offlineAt = :changedAt,
            blog.publicationRevision = COALESCE(blog.publicationRevision, 0) + 1,
            blog.adminRevision = COALESCE(blog.adminRevision, 0) + 1
        WHERE blog.id = :id
          AND blog.publishedRevisionId IS NOT NULL
          AND COALESCE(blog.publicationRevision, 0) = :expectedPublicationRevision
          AND COALESCE(blog.adminRevision, 0) = :expectedAdminRevision
          AND blog.collaborationEpoch = :collaborationEpoch
        """)
    int setOfflineAt(
        @Param("id") Long id,
        @Param("changedAt") LocalDateTime changedAt,
        @Param("expectedPublicationRevision") Long expectedPublicationRevision,
        @Param("expectedAdminRevision") Long expectedAdminRevision, @Param("collaborationEpoch") String collaborationEpoch);

    @Modifying
    @Query(
        """
        UPDATE BlogEntity blog
        SET blog.offlineAt = NULL,
            blog.publishedAt = :publishedAt,
            blog.publicationRevision = COALESCE(blog.publicationRevision, 0) + 1,
            blog.adminRevision = COALESCE(blog.adminRevision, 0) + 1
        WHERE blog.id = :id
          AND blog.publishedRevisionId IS NOT NULL
          AND COALESCE(blog.publicationRevision, 0) = :expectedPublicationRevision
          AND COALESCE(blog.adminRevision, 0) = :expectedAdminRevision
          AND blog.collaborationEpoch = :collaborationEpoch
        """)
    int setOnlineAt(
        @Param("id") Long id,
        @Param("publishedAt") LocalDateTime publishedAt,
        @Param("expectedPublicationRevision") Long expectedPublicationRevision,
        @Param("expectedAdminRevision") Long expectedAdminRevision, @Param("collaborationEpoch") String collaborationEpoch);
}
