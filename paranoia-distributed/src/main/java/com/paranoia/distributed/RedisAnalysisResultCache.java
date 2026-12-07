package com.paranoia.distributed;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paranoia.engine.model.FragilidadePoint;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import io.micrometer.core.instrument.MeterRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import java.util.function.Supplier;

@Component
@Profile("worker")
@ConditionalOnProperty(name = "paranoia.cache.redis.enabled", havingValue = "true")
class RedisAnalysisResultCache implements AnalysisResultCache {
    private static final int SERIALIZATION_VERSION = 1;
    private static final TypeReference<List<FragilidadePoint>> FINDINGS_TYPE = new TypeReference<>() {};
    private static final DefaultRedisScript<Long> RELEASE_LOCK = new DefaultRedisScript<>(
        "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end", Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final Duration ttl;
    private final int maxPayloadBytes;
    private final String engineVersion;
    private final String rulesVersion;
    private final CircuitBreaker breaker;

    RedisAnalysisResultCache(StringRedisTemplate redis, ObjectMapper json, MeterRegistry metrics,
        @Value("${paranoia.cache.redis.ttl:PT6H}") Duration ttl,
        @Value("${paranoia.cache.redis.max-payload-bytes:1048576}") int maxPayloadBytes,
        @Value("${paranoia.cache.engine-version:2.0.0}") String engineVersion,
        @Value("${paranoia.cache.rules-version:3}") String rulesVersion) {
        this.redis = redis;
        this.json = json;
        this.metrics = metrics;
        this.ttl = ttl;
        this.maxPayloadBytes = maxPayloadBytes;
        this.engineVersion = engineVersion;
        this.rulesVersion = rulesVersion;
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .slidingWindowSize(4)
            .minimumNumberOfCalls(4)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(5))
            .permittedNumberOfCallsInHalfOpenState(2)
            .build();
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.of(config);
        this.breaker = breakers.circuitBreaker("redisCache");
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(metrics);
    }

    @Override public boolean enabled() { return true; }

    @Override
    public Optional<List<FragilidadePoint>> get(String key) {
        try {
            String payload = guarded(() -> redis.opsForValue().get(key));
            if (payload == null) return Optional.empty();
            CacheEnvelope envelope = json.readValue(payload, CacheEnvelope.class);
            if (envelope == null || envelope.findings() == null
                || envelope.serializationVersion() != SERIALIZATION_VERSION
                || !engineVersion.equals(envelope.engineVersion())
                || !rulesVersion.equals(envelope.rulesVersion())) {
                invalidate(key);
                return Optional.empty();
            }
            return Optional.of(List.copyOf(envelope.findings()));
        } catch (DataAccessException | JsonProcessingException | IllegalArgumentException | CallNotPermittedException failure) {
            metrics.counter("paranoia.cache.failures").increment();
            return Optional.empty();
        }
    }

    @Override
    public void put(String key, List<FragilidadePoint> findings) {
        try {
            CacheEnvelope envelope = new CacheEnvelope(SERIALIZATION_VERSION, engineVersion, rulesVersion, findings);
            String payload = json.writeValueAsString(envelope);
            if (payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxPayloadBytes) {
                metrics.counter("paranoia.cache.skipped", "reason", "payload_limit").increment();
                return;
            }
            guarded(() -> { redis.opsForValue().set(key, payload, ttl); return null; });
        } catch (DataAccessException | JsonProcessingException | CallNotPermittedException failure) {
            metrics.counter("paranoia.cache.failures").increment();
        }
    }

    @Override
    public boolean acquire(String key, String owner, Duration lease) {
        try {
            return Boolean.TRUE.equals(guarded(() -> redis.opsForValue().setIfAbsent(lockKey(key), owner, lease)));
        } catch (DataAccessException | CallNotPermittedException unavailable) {
            metrics.counter("paranoia.cache.failures").increment();
            return true; // Cache outage degrades to local analysis; it never blocks correctness.
        }
    }

    @Override
    public void release(String key, String owner) {
        try { guarded(() -> redis.execute(RELEASE_LOCK, List.of(lockKey(key)), owner)); }
        catch (DataAccessException | CallNotPermittedException unavailable) { metrics.counter("paranoia.cache.failures").increment(); }
    }

    @Override
    public void invalidate(String key) {
        try { guarded(() -> redis.delete(List.of(key, lockKey(key)))); }
        catch (DataAccessException | CallNotPermittedException unavailable) { metrics.counter("paranoia.cache.failures").increment(); }
    }

    private <T> T guarded(Supplier<T> operation) { return breaker.executeSupplier(operation); }

    CircuitBreaker.State circuitState() { return breaker.getState(); }

    private static String lockKey(String key) { return key + ":lock"; }

    private record CacheEnvelope(int serializationVersion, String engineVersion, String rulesVersion,
                                 List<FragilidadePoint> findings) {}
}
