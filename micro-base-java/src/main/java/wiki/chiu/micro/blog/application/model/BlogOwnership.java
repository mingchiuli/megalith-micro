package wiki.chiu.micro.blog.application.model;

/** Owner and optional published cover. Draft assets do not require a publication. */
public record BlogOwnership(Long userId, String link) {
}
