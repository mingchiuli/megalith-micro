package wiki.chiu.micro.blog.adapter.in.http;

import static wiki.chiu.micro.common.constant.Const.URL_REGEX;
import static wiki.chiu.micro.common.web.FunctionalWeb.nullableParam;
import static wiki.chiu.micro.common.web.FunctionalWeb.requiredParam;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.web.servlet.function.ServerRequest;

import wiki.chiu.micro.blog.application.model.BlogDownloadQuery;
import wiki.chiu.micro.blog.application.model.BlogDraft;
import wiki.chiu.micro.blog.application.model.BlogQuery;
import wiki.chiu.micro.blog.application.model.DraftExpectation;
import wiki.chiu.micro.blog.application.model.SensitiveContentDraft;
import wiki.chiu.micro.common.enums.SensitiveTypeEnum;
import wiki.chiu.micro.common.web.ValidatedRequest;

public final class BlogRequestConvertor {

    private static final ValidatedRequest v = new ValidatedRequest();

    private BlogRequestConvertor() {
    }

    public static BlogQuery toQuery(ServerRequest request) {
        int page = v.positive(requiredParam(request, "currentPage", Integer::valueOf), "currentPage");
        int size = v.positive(requiredParam(request, "size", Integer::valueOf), "size");
        var filters = filters(request);
        boolean compact = request.param("compact").map(Boolean::parseBoolean).orElse(false);
        return new BlogQuery(page, size, filters.keywords(), filters.status(),
            filters.createStart(), filters.createEnd(), compact);
    }

    public static BlogDownloadQuery toDownloadQuery(ServerRequest request) {
        var filters = filters(request);
        return new BlogDownloadQuery(filters.keywords(), filters.status(), filters.createStart(), filters.createEnd());
    }

    private record Filters(String keywords, Integer status, LocalDateTime createStart, LocalDateTime createEnd) {
    }

    private static Filters filters(ServerRequest request) {
        var filters = new Filters(
            v.maxLength(nullableParam(request, "keywords", Function.identity()), 20, "keywords"),
            v.range(nullableParam(request, "status", Integer::valueOf), 0, 3, "status"),
            nullableParam(request, "createStart", LocalDateTime::parse),
            nullableParam(request, "createEnd", LocalDateTime::parse));
        v.dateRange(filters.createStart(), filters.createEnd(), "createStart", "createEnd");
        return filters;
    }

    public static DraftExpectation validatePublish(PublishBlogReq body) {
        v.positive(body.revisionId(), "revisionId");
        if (body.accessMode() != null) {
            v.range(body.accessMode(), 0, 1, "accessMode");
        }
        if (body.draftRevision() == null && body.collaborationEpoch() == null) {
            return null;
        }
        v.positive(body.draftRevision(), "draftRevision");
        UUID.fromString(v.notBlank(body.collaborationEpoch(), "collaborationEpoch"));
        return new DraftExpectation(body.draftRevision(), body.collaborationEpoch());
    }

    public static BlogEntityReq toBlogEntityReq(ServerRequest request) throws Exception {
        return toBlogEntityReq(request, true);
    }

    public static BlogEntityReq toBlogDraftReq(ServerRequest request) throws Exception {
        return toBlogEntityReq(request, false);
    }

    private static BlogEntityReq toBlogEntityReq(ServerRequest request, boolean requireComplete)
        throws Exception {
        BlogEntityReq req = request.body(BlogEntityReq.class);

        v.notNull(req.id(), "id");
        v.notBlank(req.collaborationEpoch(), "collaborationEpoch");
        UUID.fromString(req.collaborationEpoch());
        req.id().ifPresent(id -> v.positive(id, "id"));
        if (requireComplete) {
            v.notBlank(req.title(), "title");
            v.notBlank(req.description(), "description");
            v.notBlank(req.content(), "content");
        } else {
            v.notNull(req.title(), "title");
            v.notNull(req.description(), "description");
            v.notNull(req.content(), "content");
        }
        v.notNull(req.status(), "status");
        v.range(req.status(), 0, 3, "status");
        v.notNull(req.link(), "link");
        if (!req.link().isEmpty() && !req.link().matches(URL_REGEX)) {
            throw new IllegalArgumentException("link is invalid");
        }
        v.notNull(req.sensitiveContentList(), "sensitiveContentList");
        for (SensitiveContentReq item : req.sensitiveContentList()) {
            v.notNull(item, "sensitiveContentList element");
            v.notNull(item.type(), "sensitiveContent type");
            if (!SensitiveTypeEnum.SENSITIVE_TYPE_SET.contains(item.type())) {
                throw new IllegalArgumentException("sensitiveContent type is invalid");
            }
            if ((item.startIndex() == null) != (item.endIndex() == null)) {
                throw new IllegalArgumentException("sensitiveContent start/end indices invalid");
            }
            if (item.startIndex() != null) {
                String source = sensitiveSource(req, item.type());
                if (item.startIndex() < 0
                    || item.startIndex() >= item.endIndex()
                    || item.endIndex() > source.length()) {
                    throw new IllegalArgumentException("sensitiveContent start/end indices invalid");
                }
            }
        }
        return req;
    }

    private static String sensitiveSource(BlogEntityReq req, Integer type) {
        if (SensitiveTypeEnum.TITLE.getCode().equals(type)) {
            return req.title();
        }
        if (SensitiveTypeEnum.DESCRIPTION.getCode().equals(type)) {
            return req.description();
        }
        return req.content();
    }

    public static BlogDraft toDraft(BlogEntityReq req) {
        return new BlogDraft(
            req.id().orElse(null),
            req.draftRevision(),
            req.title(),
            req.description(),
            req.content(),
            req.status(),
            req.link(),
            req.sensitiveContentList().stream()
                .map(item -> new SensitiveContentDraft(item.type(), item.startIndex(), item.endIndex()))
                .toList(), req.collaborationEpoch());
    }
}
