package wiki.chiu.micro.blog.application.model;

/** Live permission inputs, without the room seed or sensitive ranges. */
public record CollaborationAccess(Long owner, Integer status, String epoch) {
}
