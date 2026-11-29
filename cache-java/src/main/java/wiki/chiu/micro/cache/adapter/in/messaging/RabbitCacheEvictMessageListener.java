package wiki.chiu.micro.cache.adapter.in.messaging;

import wiki.chiu.micro.cache.application.LocalCache;
import wiki.chiu.micro.cache.application.model.CacheEvictionMessage;

public record RabbitCacheEvictMessageListener(LocalCache localCache) {

    public void handleMessage(CacheEvictionMessage message) {
        localCache.invalidateAll(message.keys());
    }
}
