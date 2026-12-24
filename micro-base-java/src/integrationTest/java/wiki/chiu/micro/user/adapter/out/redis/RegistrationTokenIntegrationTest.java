package wiki.chiu.micro.user.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import wiki.chiu.micro.common.constant.Const;
import wiki.chiu.micro.common.exception.MissException;

@Testcontainers
class RegistrationTokenIntegrationTest {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.10.0").withExposedPorts(6379);

    @Test
    void rollbackPreservesTheOriginalDeadlineAndNeverReplacesAnotherValue() throws Exception {
        var connection = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connection.afterPropertiesSet();
        try {
            var redis = new StringRedisTemplate(connection);
            var store = new RedisRegistrationTokenStore(redis, new DefaultResourceLoader());
            store.loadScript();
            var token = store.issue("alice");
            String key = Const.REGISTER_PREFIX + token;
            redis.expire(key, Duration.ofMinutes(2));
            var before = redis.getExpire(key, TimeUnit.MILLISECONDS);
            assertThatThrownBy(() -> store.consumeForUsername(token, "other")).isInstanceOf(MissException.class);
            var restore = store.consumeForUsername(token, "alice");
            assertThat(store.exists(token)).isFalse();
            assertThatThrownBy(() -> store.consumeForUsername(token, "alice")).isInstanceOf(MissException.class);
            restore.run();
            assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isPositive().isLessThanOrEqualTo(before);
            var second = store.consumeForUsername(token, "alice");
            redis.opsForValue().set(key, "new", Duration.ofMinutes(1));
            second.run();
            assertThat(redis.opsForValue().get(key)).isEqualTo("new");
        } finally {
            connection.destroy();
        }
    }
}
