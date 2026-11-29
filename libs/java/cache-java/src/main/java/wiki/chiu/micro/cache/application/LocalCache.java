package wiki.chiu.micro.cache.application;

import java.util.concurrent.ConcurrentMap;

import org.jspecify.annotations.Nullable;

import wiki.chiu.micro.cache.application.model.LocalCacheEntry;

public final class LocalCache {

    private final ConcurrentMap<String, LocalCacheEntry> entries;
    private long generation;

    public LocalCache(ConcurrentMap<String, LocalCacheEntry> entries) {
        this.entries = entries;
    }

    public @Nullable LocalCacheEntry getIfPresent(String key) {
        return entries.get(key);
    }

    public synchronized long generation() {
        return generation;
    }

    public synchronized void put(long observed, String key, LocalCacheEntry entry) {
        if (observed == generation) {
            entries.put(key, entry);
        }
    }

    public synchronized void invalidateAll(Iterable<String> keys) {
        generation++;
        keys.forEach(entries::remove);
    }

    public synchronized void invalidateAll() {
        generation++;
        entries.clear();
    }
}
