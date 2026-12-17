package wiki.chiu.micro.blog.adapter.out.persistence.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.jspecify.annotations.NonNull;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import wiki.chiu.micro.blog.adapter.out.persistence.entity.BlogRevisionEntity;

public interface BlogRevisionRepository
    extends JpaRepository<@NonNull BlogRevisionEntity, @NonNull Long> {

    List<BlogRevisionEntity> findByIdGreaterThanOrderByIdAsc(Long id, Pageable pageable);

    @Modifying
    @Query("DELETE FROM BlogRevisionEntity entity WHERE entity.blogId = :blogId")
    int deleteByBlogId(@Param("blogId") Long blogId);

    @Modifying
    @Query(
        """
        UPDATE BlogRevisionEntity revision
        SET revision.firstPublishedAt = :publishedAt
        WHERE revision.id = :id
          AND revision.blogId = :blogId
          AND revision.firstPublishedAt IS NULL
        """)
    int markFirstPublished(
        @Param("id") Long id,
        @Param("blogId") Long blogId,
        @Param("publishedAt") LocalDateTime publishedAt);
}
