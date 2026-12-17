package wiki.chiu.micro.blog.application.model;

import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.blog.domain.BlogVersion;
import wiki.chiu.micro.blog.domain.BlogWorkingDraft;

/** 写入前的快照。发布时读取指定版本，其余操作读取当前发布版本。 */
public record BlogWriteState(
    BlogIdentity identity, BlogWorkingDraft draft, BlogVersion revision, long latestVersionNo) {
}
