package wiki.chiu.micro.blog.application.model;

/** The owner and a visibility-scoped summary page from the same database statement. */
public record VersionListing(Long owner, Page<BlogVersionSummary> page) {
}
