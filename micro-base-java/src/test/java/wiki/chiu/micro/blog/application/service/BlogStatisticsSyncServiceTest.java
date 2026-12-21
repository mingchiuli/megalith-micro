package wiki.chiu.micro.blog.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import wiki.chiu.micro.blog.application.model.BlogReadCount;
import wiki.chiu.micro.blog.application.port.out.BlogQueryStore;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.BlogStatisticsGateway;

class BlogStatisticsSyncServiceTest {

    @Test
    void skipsIdleTicksAndRequeuesFailedBatchesWithAbsoluteCounts() {
        var blogs = mock(BlogQueryStore.class);
        var gateway = mock(BlogStatisticsGateway.class);
        var runtime = mock(BlogRuntimeStore.class);
        var service = new BlogStatisticsSyncService(blogs, gateway, runtime);
        var ids = List.of(2L, 9L);
        var counts = List.of(new BlogReadCount(2, 17));
        when(runtime.takeChangedReadCounts(500)).thenReturn(List.of()).thenReturn(ids);
        when(blogs.findReadCountsByIds(ids)).thenReturn(counts);
        doThrow(new IllegalStateException("timeout")).doNothing().when(gateway).updateReadCounts(counts);
        assertThat(service.synchronizeChanges(500)).isZero();
        verifyNoInteractions(blogs, gateway);
        assertThatThrownBy(() -> service.synchronizeChanges(500)).hasMessage("timeout");
        verify(runtime).markReadCountsChanged(ids);
        assertThat(service.synchronizeChanges(500)).isOne();
        verify(gateway, times(2)).updateReadCounts(counts);
    }

    @Test
    void aFailedCycleRestartsFromTheBeginningWithAbsoluteCounts() {
        BlogQueryStore blogs = mock(BlogQueryStore.class);
        BlogStatisticsGateway gateway = mock(BlogStatisticsGateway.class);
        var first = List.of(new BlogReadCount(2, 17), new BlogReadCount(9, 120));
        var second = List.of(new BlogReadCount(20, 31));
        when(blogs.findReadCountsAfter(0, 2)).thenReturn(first);
        when(blogs.findReadCountsAfter(9, 2)).thenReturn(second);
        doThrow(new IllegalStateException("timeout")).doNothing().when(gateway).updateReadCounts(second);
        var service = new BlogStatisticsSyncService(blogs, gateway, mock(BlogRuntimeStore.class));

        assertThatThrownBy(() -> service.synchronize(2)).hasMessage("timeout");
        assertThat(service.synchronize(2)).isEqualTo(3);

        verify(gateway, times(2)).updateReadCounts(first);
        verify(gateway, times(2)).updateReadCounts(second);
    }
}
