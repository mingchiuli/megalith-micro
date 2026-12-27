package wiki.chiu.micro.blog.config;

import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

import wiki.chiu.micro.blog.adapter.in.http.BlogDeleteVo;
import wiki.chiu.micro.blog.adapter.in.http.BlogEntityReq;
import wiki.chiu.micro.blog.adapter.in.http.BlogEntityVo;
import wiki.chiu.micro.blog.adapter.in.http.BlogIdVo;
import wiki.chiu.micro.blog.adapter.in.http.BlogVersionComparisonVo;
import wiki.chiu.micro.blog.adapter.in.http.BlogVersionSaveVo;
import wiki.chiu.micro.blog.adapter.in.http.BlogVersionSummaryVo;
import wiki.chiu.micro.blog.adapter.in.http.EditorBootstrapVo;
import wiki.chiu.micro.blog.adapter.in.http.OssDeleteReq;
import wiki.chiu.micro.blog.adapter.in.http.PublishBlogReq;
import wiki.chiu.micro.blog.domain.Blog;
import wiki.chiu.micro.common.message.BlogAdminIndexMessage;

public class CustomRuntimeHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        // Functional routes, Redis recycle receipts and outbound-only messages.
        new BindingReflectionHintsRegistrar()
            .registerReflectionHints(
                hints.reflection(),
                BlogEntityReq.class,
                BlogIdVo.class,
                PublishBlogReq.class,
                OssDeleteReq.class,
                BlogEntityVo.class,
                BlogDeleteVo.class,
                EditorBootstrapVo.class,
                BlogVersionSaveVo.class,
                BlogVersionSummaryVo.class,
                BlogVersionComparisonVo.class,
                Blog.class,
                BlogAdminIndexMessage.class);

        hints
            .resources()
            .registerPattern("script/blog-delete-list.lua")
            .registerPattern("script/blog-recycle.lua");
    }
}
