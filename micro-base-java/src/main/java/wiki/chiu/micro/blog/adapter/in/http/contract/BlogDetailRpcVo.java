package wiki.chiu.micro.blog.adapter.in.http.contract;

public record BlogDetailRpcVo(
    BlogPublicationRpcVo publication, String nickname, String avatar, BlogPublicationContentRpcVo body) {
}
