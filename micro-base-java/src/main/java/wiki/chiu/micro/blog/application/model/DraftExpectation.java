package wiki.chiu.micro.blog.application.model;

/** 编辑器发布携带已保存草稿的并发条件，历史版本恢复不携带。 */
public record DraftExpectation(long draftRevision, String collaborationEpoch) {}
