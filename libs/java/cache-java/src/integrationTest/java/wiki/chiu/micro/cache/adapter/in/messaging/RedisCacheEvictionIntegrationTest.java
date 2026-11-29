package wiki.chiu.micro.cache.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Duration;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import tools.jackson.databind.json.JsonMapper;
import wiki.chiu.micro.cache.adapter.out.eviction.RedisCacheEvictor;
import wiki.chiu.micro.cache.adapter.out.metrics.MicrometerCacheMetrics;
import wiki.chiu.micro.cache.application.LocalCache;
import wiki.chiu.micro.cache.application.model.LocalCacheEntry;
import wiki.chiu.micro.cache.config.CacheProperties;

@Testcontainers(disabledWithoutDocker = true)
class RedisCacheEvictionIntegrationTest {

    @Container
    private static final GenericContainer<?> REDIS = redisContainer();

    private static GenericContainer<?> redisContainer() {
        GenericContainer<?> result =
            new GenericContainer<>(DockerImageName.parse("redis:8.10.0"));
        result.addExposedPort(6379);
        return result;
    }

    @Test
    void broadcastsExactEvictionToEveryReplica() {
        RedissonClient firstClient = redissonClient();
        RedissonClient secondClient = redissonClient();
        JsonMapper jsonMapper = JsonMapper.builder().build();
        CacheProperties properties = new CacheProperties();
        properties.getEviction().getRedis().setTopic("cache-integration-redis");
        LocalCache firstLocal = new LocalCache(Caffeine.newBuilder().<String, LocalCacheEntry>build().asMap());
        LocalCache secondLocal = new LocalCache(Caffeine.newBuilder().<String, LocalCacheEntry>build().asMap());
        RedisCacheEvictMessageListener firstListener =
            new RedisCacheEvictMessageListener(
                properties.getEviction().getRedis().getTopic(), firstClient, jsonMapper, firstLocal);
        RedisCacheEvictMessageListener secondListener =
            new RedisCacheEvictMessageListener(
                properties.getEviction().getRedis().getTopic(), secondClient, jsonMapper, secondLocal);
        String key = "integration:v1:key";

        try {
            firstListener.start();
            secondListener.start();
            firstLocal.put(firstLocal.generation(), key, entry());
            secondLocal.put(secondLocal.generation(), key, entry());
            firstClient.getBucket(key, StringCodec.INSTANCE).set("\"remote\"");
            RedisCacheEvictor evictor =
                new RedisCacheEvictor(
                    firstClient,
                    jsonMapper,
                    firstLocal,
                    properties.getSingleFlight().getWaitTimeout(),
                    properties.getEviction().getRedis().getTopic(),
                    new MicrometerCacheMetrics(null));

            evictor.evict(Set.of(key));

            assertThat(firstClient.getBucket(key, StringCodec.INSTANCE).isExists()).isFalse();
            assertThat(firstLocal.getIfPresent(key)).isNull();
            await().atMost(Duration.ofSeconds(5)).until(() -> secondLocal.getIfPresent(key) == null);
        } finally {
            secondListener.stop();
            firstListener.stop();
            secondClient.shutdown();
            firstClient.shutdown();
        }
    }

    private RedissonClient redissonClient() {
        Config config = new Config();
        config
            .useSingleServer()
            .setAddress("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        return Redisson.create(config);
    }

    private LocalCacheEntry entry() {
        return new LocalCacheEntry("local", Duration.ofMinutes(1));
    }
}
