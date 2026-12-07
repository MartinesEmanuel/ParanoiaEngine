package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class RedisCircuitBreakerTest {
    @Test
    void opensAfterFailuresAndClosesAfterHalfOpenSuccess() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("key"))
            .thenThrow(new RedisConnectionFailureException("offline"))
            .thenThrow(new RedisConnectionFailureException("offline"))
            .thenThrow(new RedisConnectionFailureException("offline"))
            .thenThrow(new RedisConnectionFailureException("offline"))
            .thenReturn(null);
        RedisAnalysisResultCache cache = new RedisAnalysisResultCache(redis, new ObjectMapper(),
            new SimpleMeterRegistry(), Duration.ofMinutes(1), 1024, "engine", "rules");

        for (int i = 0; i < 4; i++) assertThat(cache.get("key")).isEmpty();
        assertThat(cache.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(cache.get("key")).isEmpty();
        verify(values, times(4)).get("key");

        Thread.sleep(5100);
        assertThat(cache.get("key")).isEmpty();
        assertThat(cache.circuitState()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
        assertThat(cache.get("key")).isEmpty();
        assertThat(cache.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
        verify(values, times(6)).get("key");
    }
}
