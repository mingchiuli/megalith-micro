package wiki.chiu.micro.blog.application.model;

/** The only publication fields needed for read-token and asset ownership checks. */
public record BlogOwnership(Long userId, String link) {
}
