package wiki.chiu.micro.blog.application.model;

import wiki.chiu.micro.common.application.model.Page;

/** The owner and a visibility-scoped summary page from the same database statement. */
public record VersionListing(Long owner, Page<BlogVersionSummary> page) {
}
