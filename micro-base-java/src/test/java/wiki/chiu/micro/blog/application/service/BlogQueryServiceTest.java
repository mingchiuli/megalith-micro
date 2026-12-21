package wiki.chiu.micro.blog.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import wiki.chiu.micro.blog.application.port.out.BlogDetailReader;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.BlogWriter;

class BlogQueryServiceTest {
    @Test
    void visitsDuringAFailedWriteShareOnlyTheirOwnDeltaAndDoNotBlockOtherArticles() throws Exception {
        var writer = mock(BlogWriter.class);
        var runtime = mock(BlogRuntimeStore.class);
        var service = new BlogQueryServiceImpl(writer, mock(BlogDetailReader.class), runtime);
        var started = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var deltas = new CopyOnWriteArrayList<Long>();
        doAnswer(call -> {
            deltas.add(call.getArgument(1));
            if (deltas.size() == 1) {
                started.complete(null);
                release.get(5, TimeUnit.SECONDS);
                throw new IllegalStateException("commit failed");
            }
            return null;
        }).when(writer).incrementViews(eq(7L), anyLong());
        var failure = new AtomicReference<Throwable>();
        var first = Thread.startVirtualThread(() -> {
            try {
                service.incrementViews(7L);
            } catch (RuntimeException error) {
                failure.set(error);
            }
        });
        started.get(5, TimeUnit.SECONDS);
        var queued = Thread.startVirtualThread(() -> service.incrementViews(7L));
        var joined = Thread.startVirtualThread(() -> service.incrementViews(7L));
        try {
            service.incrementViews(8L);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while ((queued.getState() != Thread.State.WAITING || joined.getState() != Thread.State.WAITING)
                && System.nanoTime() < until) {
                Thread.sleep(1);
            }
            assertThat(deltas).containsExactly(1L);
        } finally {
            release.complete(null);
        }
        for (var thread : List.of(first, queued, joined)) {
            assertThat(thread.join(java.time.Duration.ofSeconds(5))).isTrue();
        }
        assertThat(failure.get()).hasMessage("commit failed");
        assertThat(deltas).containsExactly(1L, 2L);
        verify(runtime).markReadCountsChanged(List.of(7L));
        verify(runtime).markReadCountsChanged(List.of(8L));
    }
}
