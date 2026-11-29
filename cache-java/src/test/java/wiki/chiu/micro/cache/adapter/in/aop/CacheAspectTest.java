package wiki.chiu.micro.cache.adapter.in.aop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import wiki.chiu.micro.cache.application.LocalCache;
import wiki.chiu.micro.cache.handler.CacheKeyLease;

import tools.jackson.databind.json.JsonMapper;

import wiki.chiu.micro.cache.adapter.out.metrics.MicrometerCacheMetrics;
import wiki.chiu.micro.cache.adapter.out.redis.RedisCacheKeyRegistry;
import wiki.chiu.micro.cache.annotation.Cache;
import wiki.chiu.micro.cache.application.model.LocalCacheEntry;
import wiki.chiu.micro.cache.config.CacheProperties;
import wiki.chiu.micro.cache.key.CacheDescriptor;
import wiki.chiu.micro.cache.key.CacheKeyFactory;

class CacheAspectTest {

    private static final String KEY = "fixture:v1:digest";

    private final RedissonClient redisson = mock(RedissonClient.class);
    private final CacheKeyFactory keys = (_, _) -> KEY;
    private final LocalCache local =
        new LocalCache(Caffeine.newBuilder().<String, LocalCacheEntry>build().asMap());
    private final com.github.benmanes.caffeine.cache.Cache<String, ReentrantLock> locks =
        Caffeine.newBuilder().build();
    private final CacheProperties properties = properties();
    private final RedisCacheKeyRegistry registry = mock(RedisCacheKeyRegistry.class);
    private final CacheAspect aspect =
        new CacheAspect(
            redisson,
            JsonMapper.builder().build(),
            keys,
            local,
            locks,
            properties.getSingleFlight().getWaitTimeout(),
            properties.getLocal().getTtlJitter(),
            new MicrometerCacheMetrics(null),
            registry);

    @BeforeEach
    void leases() {
        var lease = new CacheKeyLease(false, System.currentTimeMillis() + 240_000, 240_000);
        when(registry.registerLease(any(), anyString(), any())).thenReturn(lease);
        when(registry.renewLease(any(), anyString(), any())).thenReturn(lease);
        RScript script = mock(RScript.class, invocation ->
            invocation.getMethod().getName().equals("eval") ? Boolean.TRUE
                : org.mockito.Mockito.RETURNS_DEFAULTS.answer(invocation));
        when(redisson.getScript(StringCodec.INSTANCE)).thenReturn(script);
    }

    @Test
    void registersBeforeReadingTheSourceAndRetainsTheKeyAfterFilling() throws Throwable {
        ProceedingJoinPoint point = joinPoint("tracked");
        RBucket<String> bucket = bucket();
        remoteLock(true);
        when(registry.registerLease(new CacheDescriptor("fixture", 1), KEY, Duration.ofMinutes(2))).thenReturn(new CacheKeyLease(true, System.currentTimeMillis() + 240_000, 240_000));
        when(point.proceed()).thenReturn("loaded");

        assertThat(aspect.around(point)).isEqualTo("loaded");

        var order = inOrder(registry, point, bucket);
        order.verify(registry).registerLease(new CacheDescriptor("fixture", 1), KEY, Duration.ofMinutes(2));
        order.verify(point).proceed();
        assertThat(local.getIfPresent(KEY).value()).isEqualTo("loaded");
        verify(registry, never()).unregisterFailedLoad(any(), anyString());
    }

    @Test
    void registryFailureReturnsSourceWithoutCreatingUntrackedCacheEntries() throws Throwable {
        ProceedingJoinPoint point = joinPoint("tracked");
        RBucket<String> bucket = bucket();
        remoteLock(true);
        when(registry.registerLease(new CacheDescriptor("fixture", 1), KEY, Duration.ofMinutes(2))).thenThrow(new RedisException("offline"));
        when(point.proceed()).thenReturn("source");

        assertThat(aspect.around(point)).isEqualTo("source");
        assertThat(local.getIfPresent(KEY)).isNull();
        verify(bucket, never()).set(anyString(), any());
    }

    @Test
    void trackedCacheDoesNotPopulateL1WhenRedisIsUnavailable() throws Throwable {
        ProceedingJoinPoint point = joinPoint("tracked");
        remoteLock(true);
        when(bucket().get()).thenThrow(new RedisException("offline"));
        when(point.proceed()).thenReturn("source");

        assertThat(aspect.around(point)).isEqualTo("source");
        assertThat(local.getIfPresent(KEY)).isNull();
    }

    @Test
    void trackedL2HitsRegisterBeforePromotingTheValueToL1() throws Throwable {
        ProceedingJoinPoint point = joinPoint("tracked");
        RBucket<String> bucket = bucket();
        remoteLock(true);
        when(bucket.get()).thenReturn("\"remote\"");
        when(registry.registerLease(new CacheDescriptor("fixture", 1), KEY, Duration.ofMinutes(2))).thenReturn(new CacheKeyLease(true, System.currentTimeMillis() + 240_000, 240_000));

        assertThat(aspect.around(point)).isEqualTo("remote");

        var order = inOrder(registry, bucket);
        order.verify(registry).registerLease(new CacheDescriptor("fixture", 1), KEY, Duration.ofMinutes(2));
        order.verify(bucket).get();
        assertThat(local.getIfPresent(KEY).value()).isEqualTo("remote");
        verify(point, never()).proceed();
    }

    @Test
    void failedFirstLoadRemovesItsNewRegistration() throws Throwable {
        ProceedingJoinPoint point = joinPoint("tracked");
        bucket();
        remoteLock(true);
        when(registry.registerLease(new CacheDescriptor("fixture", 1), KEY, Duration.ofMinutes(2))).thenReturn(new CacheKeyLease(true, System.currentTimeMillis() + 240_000, 240_000));
        when(point.proceed()).thenThrow(new IllegalArgumentException("missing page"));

        assertThatThrownBy(() -> aspect.around(point)).hasMessage("missing page");
        verify(registry).unregisterFailedLoad(new CacheDescriptor("fixture", 1), KEY);
        assertThat(local.getIfPresent(KEY)).isNull();
    }

    @Test
    void failedReloadKeepsEarlierRegistrationForOtherReplicas() throws Throwable {
        ProceedingJoinPoint point = joinPoint("tracked");
        bucket();
        remoteLock(true);
        when(point.proceed()).thenThrow(new IllegalArgumentException("deleted page"));

        assertThatThrownBy(() -> aspect.around(point)).hasMessage("deleted page");
        verify(registry, never()).unregisterFailedLoad(any(), anyString());
    }

    @Test
    void expiredLeaseDoesNotAllowALongLoadToRefill() throws Throwable {
        ProceedingJoinPoint point = joinPoint("tracked");
        RBucket<String> bucket = bucket();
        remoteLock(true);
        when(registry.renewLease(any(), anyString(), any())).thenReturn(null);
        when(point.proceed()).thenReturn("late result");
        assertThat(aspect.around(point)).isEqualTo("late result");
        assertThat(local.getIfPresent(KEY)).isNull();
        verify(bucket, never()).set(anyString(), any());
    }

    @AfterEach
    void clearInterruptedStatus() {
        Thread.interrupted();
    }

    @Test
    void returnsLocalValueWithoutCallingRemoteOrTarget() throws Throwable {
        ProceedingJoinPoint joinPoint = joinPoint();
        local.put(local.generation(), KEY, new LocalCacheEntry("local", Duration.ofMinutes(1)));

        assertThat(aspect.around(joinPoint)).isEqualTo("local");

        verify(redisson, never()).getBucket(anyString(), any());
        verify(joinPoint, never()).proceed();
    }

    @Test
    void readsRemoteValueAndPopulatesLocalCache() throws Throwable {
        ProceedingJoinPoint joinPoint = joinPoint();
        RBucket<String> bucket = bucket();
        when(bucket.get()).thenReturn("\"remote\"");

        assertThat(aspect.around(joinPoint)).isEqualTo("remote");
        assertThat(local.getIfPresent(KEY).value()).isEqualTo("remote");
        verify(joinPoint, never()).proceed();
    }

    @Test
    void exactEvictionDuringL2ReadPreventsLateRefill() throws Throwable {
        assertInvalidationDuringRead(false);
    }

    @Test
    void fullInvalidationDuringFallbackPreventsLateRefill() throws Throwable {
        assertInvalidationDuringRead(true);
    }

    private void assertInvalidationDuringRead(boolean fallback) throws Throwable {
        var reading = new CountDownLatch(1);
        var invalidated = new CountDownLatch(1);
        var other = new LocalCacheEntry("unrelated", Duration.ofMinutes(1));
        local.put(local.generation(), "other", other);
        var point = joinPoint();
        var remote = bucket();
        Answer<String> paused = _ -> {
            reading.countDown();
            assertThat(invalidated.await(5, TimeUnit.SECONDS)).isTrue();
            return fallback ? "old" : "\"old\"";
        };
        if (fallback) {
            when(remote.get()).thenThrow(new RedisException("offline"));
            when(point.proceed()).thenAnswer(paused);
        } else {
            when(remote.get()).thenAnswer(paused);
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var eviction = executor.submit(() -> {
                try {
                    assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();
                    if (fallback) {
                        local.invalidateAll();
                    } else {
                        local.invalidateAll(List.of(KEY));
                    }
                    return null;
                } finally {
                    invalidated.countDown();
                }
            });
            assertThat(aspect.around(point)).isEqualTo("old");
            eviction.get(5, TimeUnit.SECONDS);
        }
        assertThat(local.getIfPresent(KEY)).isNull();
        assertThat(local.getIfPresent("other")).isEqualTo(fallback ? null : other);
    }

    @Test
    void writesTargetResultToRemoteAndLocalCaches() throws Throwable {
        ProceedingJoinPoint joinPoint = joinPoint();
        RBucket<String> bucket = bucket();
        RLock remoteLock = remoteLock(true);
        when(joinPoint.proceed()).thenReturn("loaded");

        assertThat(aspect.around(joinPoint)).isEqualTo("loaded");

        verify(bucket).set("\"loaded\"", Duration.ofMinutes(2));
        assertThat(local.getIfPresent(KEY).value()).isEqualTo("loaded");
        verify(remoteLock).unlock();
    }

    @Test
    void skipsBothCachesForNullResults() throws Throwable {
        ProceedingJoinPoint joinPoint = joinPoint();
        RBucket<String> bucket = bucket();
        remoteLock(true);
        when(joinPoint.proceed()).thenReturn(null);

        assertThat(aspect.around(joinPoint)).isNull();

        assertThat(local.getIfPresent(KEY)).isNull();
        verify(bucket, never()).set(anyString(), any());
    }

    @Test
    void failsOpenAndOnlyPopulatesLocalCacheWhenRedisReadFails() throws Throwable {
        ProceedingJoinPoint joinPoint = joinPoint();
        RBucket<String> bucket = bucket();
        when(bucket.get()).thenThrow(new RedisException("offline"));
        when(joinPoint.proceed()).thenReturn("source");

        assertThat(aspect.around(joinPoint)).isEqualTo("source");

        assertThat(local.getIfPresent(KEY).value()).isEqualTo("source");
        verify(redisson, never()).getLock(anyString());
    }

    @Test
    void remoteLockTimeoutRunsSourceWithoutCaching() throws Throwable {
        ProceedingJoinPoint joinPoint = joinPoint();
        bucket();
        remoteLock(false);
        when(joinPoint.proceed()).thenReturn("source");

        assertThat(aspect.around(joinPoint)).isEqualTo("source");

        assertThat(local.getIfPresent(KEY)).isNull();
    }

    @Test
    void interruptedLocalLockFallsBackAndRestoresInterruptFlag() throws Throwable {
        ProceedingJoinPoint joinPoint = joinPoint();
        when(joinPoint.proceed()).thenReturn("fallback");
        Thread.currentThread().interrupt();

        assertThat(aspect.around(joinPoint)).isEqualTo("fallback");
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @SuppressWarnings("unchecked")
    private RBucket<String> bucket() {
        RBucket<String> bucket = mock(RBucket.class);
        when(redisson.<String>getBucket(KEY, StringCodec.INSTANCE)).thenReturn(bucket);
        return bucket;
    }

    private RLock remoteLock(boolean acquired) throws InterruptedException {
        RLock remoteLock = mock(RLock.class);
        when(redisson.getLock("megalithRemoteLock:" + KEY)).thenReturn(remoteLock);
        when(remoteLock.tryLock(5000, TimeUnit.MILLISECONDS)).thenReturn(acquired);
        return remoteLock;
    }

    private ProceedingJoinPoint joinPoint() throws NoSuchMethodException {
        return joinPoint("load");
    }

    private ProceedingJoinPoint joinPoint(String method) throws NoSuchMethodException {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(Fixture.class.getDeclaredMethod(method, String.class));
        when(joinPoint.getArgs()).thenReturn(new Object[]{"value"});
        return joinPoint;
    }

    private CacheProperties properties() {
        CacheProperties result = new CacheProperties();
        result.getLocal().setTtlJitter(0);
        return result;
    }

    static final class Fixture {

        @Cache(namespace = "fixture", ttl = 2, trackKeys = true)
        String tracked(String value) {
            return value;
        }

        @Cache(namespace = "fixture", ttl = 2)
        String load(String value) {
            return value;
        }
    }
}
