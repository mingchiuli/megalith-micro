package wiki.chiu.micro.blog.application.port.out;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.blog.application.model.DeletedBlogEntry;
import wiki.chiu.micro.blog.application.model.DeletedBlogPage;
import wiki.chiu.micro.blog.domain.Blog;

public interface BlogRuntimeStore {

    DeletedBlogPage deletedBlogs(
        Long userId, Integer currentPage, Integer size, LocalDateTime expirationCutoff);

    Optional<DeletedBlogEntry> deletedBlog(Long userId, String recoveryId, LocalDateTime expirationCutoff);

    void saveDeletedBlog(
        Long userId, String eventId, Blog blog);

    void removeDeletedBlog(Long userId, String receipt);

    void markReadCountsChanged(List<Long> blogIds);

    List<Long> takeChangedReadCounts(int limit);

    void saveReadToken(Long blogId, String token);
}
