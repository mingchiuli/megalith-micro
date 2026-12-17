package wiki.chiu.micro.blog.application.model;

import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;

public record BlogVersionState(BlogIdentity identity, BlogVersion selected, BlogVersion previous) {
}
