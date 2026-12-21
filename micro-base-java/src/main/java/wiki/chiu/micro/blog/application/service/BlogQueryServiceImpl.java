package wiki.chiu.micro.blog.application.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import wiki.chiu.micro.blog.application.model.BlogDetail;
import wiki.chiu.micro.blog.application.port.in.BlogQueryService;
import wiki.chiu.micro.blog.application.port.out.BlogDetailReader;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.BlogWriter;
import wiki.chiu.micro.common.error.ExceptionMessage;
import wiki.chiu.micro.common.exception.MissException;

public class BlogQueryServiceImpl implements BlogQueryService {

    private final BlogWriter blogWrapper;
    private final BlogDetailReader details;
    private final BlogRuntimeStore runtime;
    private final Map<Long, Batch> pending = new HashMap<>();

    private static final class Batch {
        private final CompletableFuture<Void> committed = new CompletableFuture<>();
        private long delta = 1;
        private boolean writing;
    }

    public BlogQueryServiceImpl(BlogWriter blogWrapper, BlogDetailReader details, BlogRuntimeStore runtime) {
        this.runtime = runtime;
        this.details = details;
        this.blogWrapper = blogWrapper;
    }

    @Override
    public BlogDetail detail(Long blogId, Long knownRevisionId) {
        return details.findOnlineDetail(blogId, knownRevisionId)
            .orElseThrow(() -> new MissException(ExceptionMessage.NO_FOUND));
    }

    @Override
    public void incrementViews(Long blogId) {
        // An uncontended visit writes immediately. While that write is in flight, the next
        // caller collects subsequent visits into one delta, without holding a database connection.
        Batch batch;
        Batch previous;
        synchronized (pending) {
            previous = pending.get(blogId);
            if (previous == null || previous.writing) {
                batch = new Batch();
                batch.writing = previous == null;
                pending.put(blogId, batch);
            } else {
                batch = previous;
                batch.delta++;
            }
        }
        if (batch == previous) {
            batch.committed.join();
            return;
        }
        if (previous != null) {
            // The preceding batch may fail; its delta must never be retried with ours.
            previous.committed.handle((value, failure) -> null).join();
            synchronized (pending) {
                batch.writing = true;
            }
        }
        try {
            blogWrapper.incrementViews(blogId, batch.delta);
            batch.committed.complete(null);
        } catch (RuntimeException | Error failure) {
            batch.committed.completeExceptionally(failure);
            throw failure;
        } finally {
            synchronized (pending) {
                pending.remove(blogId, batch);
            }
        }
        runtime.markReadCountsChanged(List.of(blogId));
    }
}
