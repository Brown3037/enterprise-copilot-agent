package com.enterprise.copilot.security;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class RedisRateLimiterIT {

    private static final int REDIS_PORT = 6379;
    private static final int WINDOW_CAPACITY = 15;
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final String KEY_PREFIX = "copilot:ratelimit:user:";

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
            .withExposedPorts(REDIS_PORT);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static RedisRateLimiter limiter;

    @BeforeAll
    static void connectToRedis() {
        var server = new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(REDIS_PORT));
        var client = LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(5)).build();
        connectionFactory = new LettuceConnectionFactory(server, client);
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        limiter = new RedisRateLimiter(redis);
    }

    @AfterAll
    static void closeRedisConnection() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void rejectsSixteenthRequestAcrossLimiterInstancesAndIsolatesUsers() {
        String user = "burst-user";
        consumeWindow(user);

        var secondLimiter = new RedisRateLimiter(redis);
        assertThatThrownBy(() -> secondLimiter.acquire(user))
                .isInstanceOfSatisfying(RateLimitExceededException.class, error -> {
                    assertThat(error.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    String retryAfter = error.getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
                    assertThat(retryAfter).isNotNull();
                    assertThat(Long.parseLong(retryAfter)).isBetween(1L, WINDOW.toSeconds());
                });

        secondLimiter.acquire("different-user");
        assertThat(redis.opsForZSet().zCard(KEY_PREFIX + user)).isEqualTo((long) WINDOW_CAPACITY);
    }

    @Test
    void prunesAnExpiredEntryAndRestoresCapacityWithoutWaitingForKeyExpiry() {
        String user = "rolling-window-user";
        String key = KEY_PREFIX + user;
        consumeWindow(user);

        var entries = redis.opsForZSet();
        var oldest = entries.range(key, 0, 0);
        assertThat(oldest).hasSize(1);
        String expiredMember = oldest.iterator().next();
        Long redisNow = redis.execute((RedisCallback<Long>) connection -> connection.serverCommands().time(MILLISECONDS));
        assertThat(redisNow).isNotNull();
        // Move one event outside the window using Redis's own clock, leaving the key alive.
        entries.add(key, expiredMember, redisNow - WINDOW.toMillis() - 1);
        assertThat(redis.getExpire(key, MILLISECONDS)).isBetween(1L, WINDOW.toMillis());

        limiter.acquire(user);

        assertThat(entries.score(key, expiredMember)).isNull();
        assertThat(entries.zCard(key)).isEqualTo((long) WINDOW_CAPACITY);
        assertThat(redis.getExpire(key, MILLISECONDS)).isBetween(1L, WINDOW.toMillis());
    }

    private static void consumeWindow(String user) {
        for (int i = 0; i < WINDOW_CAPACITY; i++) {
            limiter.acquire(user);
        }
    }
}
