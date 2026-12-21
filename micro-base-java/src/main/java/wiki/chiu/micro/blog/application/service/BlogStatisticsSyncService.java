package wiki.chiu.micro.blog.application.service;

import java.util.List;

import wiki.chiu.micro.blog.application.model.BlogReadCount;
import wiki.chiu.micro.blog.application.port.in.BlogStatisticsSync;
import wiki.chiu.micro.blog.application.port.out.BlogQueryStore;
import wiki.chiu.micro.blog.application.port.out.BlogRuntimeStore;
import wiki.chiu.micro.blog.application.port.out.BlogStatisticsGateway;

public class BlogStatisticsSyncService implements BlogStatisticsSync {

    private final BlogQueryStore blogs;
    private final BlogStatisticsGateway statistics;
    private final BlogRuntimeStore runtime;

    public BlogStatisticsSyncService(BlogQueryStore blogs, BlogStatisticsGateway statistics, BlogRuntimeStore runtime) {
        this.runtime = runtime;
        this.blogs = blogs;
        this.statistics = statistics;
    }

    private static void validate(int batchSize) {
        if (batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("statistics batch size must be between 1 and 1000");
        }
    }

    @Override
    public long synchronizeChanges(int batchSize) {
        validate(batchSize);
        // Pop before reading: another visit during delivery leaves a new hint for the next tick.
        var ids = runtime.takeChangedReadCounts(batchSize);
        if (ids.isEmpty()) {
            return 0;
        }
        try {
            var counts = blogs.findReadCountsByIds(ids);
            if (!counts.isEmpty()) {
                statistics.updateReadCounts(counts);
            }
            return counts.size();
        } catch (RuntimeException failure) {
            runtime.markReadCountsChanged(ids);
            throw failure;
        }
    }

    @Override
    public long synchronize(int batchSize) {
        validate(batchSize);
        long afterId = 0;
        long processed = 0;
        while (true) {
            List<BlogReadCount> batch = blogs.findReadCountsAfter(afterId, batchSize);
            if (batch.isEmpty()) {
                return processed;
            }
            statistics.updateReadCounts(batch);
            processed += batch.size();
            afterId = batch.getLast().blogId();
            if (batch.size() < batchSize) {
                return processed;
            }
        }
    }
}
