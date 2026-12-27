package wiki.chiu.micro.blog.adapter.in.http;

public record PublishBlogReq(Long revisionId, Integer accessMode, Long draftRevision, String collaborationEpoch) {
}
