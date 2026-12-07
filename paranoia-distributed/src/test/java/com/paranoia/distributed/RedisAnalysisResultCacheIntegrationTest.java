package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paranoia.engine.model.FragilidadePoint;
import com.paranoia.engine.model.FragilidadeType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class RedisAnalysisResultCacheIntegrationTest {
    @Container static final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
        .withExposedPorts(6379)
        .withCommand("redis-server", "--maxmemory", "64mb", "--maxmemory-policy", "allkeys-lru", "--save", "");

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate template;
    private static RedisAnalysisResultCache cache;
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final SimpleMeterRegistry METRICS = new SimpleMeterRegistry();
    private static final FragilidadePoint FINDING = new FragilidadePoint(
        FragilidadeType.TRANSACAO, "example.AccountService", "transfer", 12, "", "Possible transaction risk");

    @BeforeAll
    static void connect() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379));
        connectionFactory = new LettuceConnectionFactory(config);
        connectionFactory.afterPropertiesSet();
        template = new StringRedisTemplate(connectionFactory);
        template.afterPropertiesSet();
        cache = new RedisAnalysisResultCache(template, new ObjectMapper(), METRICS, TTL,
            64 * 1024, "2.0.0", "3");
    }

    @AfterAll
    static void close() {
        if (connectionFactory != null) connectionFactory.destroy();
    }

    @Test
    void redisStoresVersionedFindingsWithTtlAndSupportsInvalidation() {
        String key = "paranoia:analysis:v1:test:sha256-a";
        assertThat(cache.get(key)).isEmpty();
        cache.put(key, List.of(FINDING));
        assertThat(cache.get(key)).contains(List.of(FINDING));
        assertThat(template.getExpire(key, java.util.concurrent.TimeUnit.MILLISECONDS)).isBetween(1L, TTL.toMillis());
        cache.invalidate(key);
        assertThat(cache.get(key)).isEmpty();
    }

    @Test
    void ttlExpiresEntries() {
        RedisAnalysisResultCache shortLived = new RedisAnalysisResultCache(
            template, new ObjectMapper(), new SimpleMeterRegistry(), Duration.ofMillis(250), 64 * 1024, "2.0.0", "3");
        String key = "paranoia:analysis:v1:test:ttl";
        shortLived.put(key, List.of(FINDING));
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(shortLived.get(key)).isEmpty());
    }

    @Test
    void aDifferentSerializerVersionCannotReuseTheEntry() {
        String key = "paranoia:analysis:v1:test:sha256-b";
        cache.put(key, List.of(FINDING));
        String entry = template.opsForValue().get(key);
        String envelope = entry.replace("\"serializationVersion\":1", "\"serializationVersion\":99");
        template.opsForValue().set(key, envelope);
        assertThat(cache.get(key)).isEmpty();
    }

    @Test
    void lockLeaseIsOwnerCheckedAndPreventsConcurrentStampede() {
        String key = "paranoia:analysis:v1:test:sha256-c";
        assertThat(cache.acquire(key, "worker-a", Duration.ofSeconds(5))).isTrue();
        assertThat(cache.acquire(key, "worker-b", Duration.ofSeconds(5))).isFalse();
        cache.release(key, "worker-b");
        assertThat(cache.acquire(key, "worker-b", Duration.ofSeconds(5))).isFalse();
        cache.release(key, "worker-a");
        assertThat(cache.acquire(key, "worker-b", Duration.ofSeconds(5))).isTrue();
        cache.release(key, "worker-b");
    }

    @Test
    void keyChangesForContentRulesConfigAndIsolationScope(@TempDir Path directory) throws Exception {
        Path source = directory.resolve("Example.java");
        Files.writeString(source, "class Example { int value; }");
        String initial = AnalysisCacheKey.forDirectory(directory, "2", "3", "default", "tenant-a");
        String anotherScope = AnalysisCacheKey.forDirectory(directory, "2", "3", "default", "tenant-b");
        String anotherRules = AnalysisCacheKey.forDirectory(directory, "2", "4", "default", "tenant-a");
        String anotherConfig = AnalysisCacheKey.forDirectory(directory, "2", "3", "strict", "tenant-a");
        Files.writeString(source, "class Example { long value; }");
        String changedContent = AnalysisCacheKey.forDirectory(directory, "2", "3", "default", "tenant-a");

        assertThat(initial).isNotEqualTo(anotherScope).isNotEqualTo(anotherRules).isNotEqualTo(anotherConfig)
            .isNotEqualTo(changedContent);
    }

    @Test
    void oversizedSerializedResultsAreNotCached() {
        RedisAnalysisResultCache bounded = new RedisAnalysisResultCache(
            new StringRedisTemplate(connectionFactory), new ObjectMapper(), new SimpleMeterRegistry(),
            TTL, 16, "2.0.0", "3");
        String key = "paranoia:analysis:v1:test:oversized";
        bounded.put(key, List.of(FINDING));
        assertThat(bounded.get(key)).isEmpty();
    }

    @Test
    void coldAndWarmAnalysisReturnTheSameFindingsAndWarmPathHitsRedis() throws Exception {
        Path fixtures = Path.of(System.getProperty("user.dir")).getParent()
            .resolve("paranoia-engine/src/test/resources/fixtures").toAbsolutePath().normalize();
        SourceAnalysis analysis = new JavaParserSourceAnalysis(cache, METRICS,
            "2.0.0", "3", "default", "test-scope", Duration.ofMinutes(2), Duration.ofSeconds(1));

        List<FragilidadePoint> cold = analysis.analyze(fixtures);
        List<FragilidadePoint> warm = analysis.analyze(fixtures);

        assertThat(cold).hasSize(9);
        assertThat(warm).isEqualTo(cold);
        assertThat(METRICS.counter("paranoia.cache.hits").count()).isEqualTo(1);
        assertThat(METRICS.counter("paranoia.cache.misses").count()).isEqualTo(1);
    }

    @Test
    void concurrentEquivalentAnalysisJoinsTheRedisFill() throws Exception {
        Path fixtures = Path.of(System.getProperty("user.dir")).getParent()
            .resolve("paranoia-engine/src/test/resources/fixtures").toAbsolutePath().normalize();
        String key = AnalysisCacheKey.forDirectory(fixtures, "2.0.0", "3", "default", "test-scope");
        cache.invalidate(key);
        assertThat(cache.acquire(key, "fill-owner", Duration.ofSeconds(10))).isTrue();
        JavaParserSourceAnalysis analysis = new JavaParserSourceAnalysis(cache, METRICS,
            "2.0.0", "3", "default", "test-scope", Duration.ofMinutes(2), Duration.ofSeconds(2));
        long parserRunsBefore = METRICS.timer("paranoia.analysis.duration", "cache_mode", "cold").count();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            var result = executor.submit(() -> analysis.analyze(fixtures));
            Thread.sleep(100);
            cache.put(key, List.of(FINDING));
            assertThat(result.get(5, TimeUnit.SECONDS)).containsExactly(FINDING);
            assertThat(METRICS.counter("paranoia.cache.coalesced_hits").count()).isPositive();
            assertThat(METRICS.timer("paranoia.analysis.duration", "cache_mode", "cold").count())
                .isEqualTo(parserRunsBefore);
        } finally {
            cache.release(key, "fill-owner");
            executor.shutdownNow();
        }
    }

    @Test
    void connectionFailureDegradesToCacheMissAndLocalWorkCanContinue() throws Exception {
        LettuceConnectionFactory absentFactory = new LettuceConnectionFactory(
            new RedisStandaloneConfiguration("127.0.0.1", 1));
        absentFactory.afterPropertiesSet();
        try {
            StringRedisTemplate absentTemplate = new StringRedisTemplate(absentFactory);
            absentTemplate.afterPropertiesSet();
            RedisAnalysisResultCache degraded = new RedisAnalysisResultCache(
                absentTemplate, new ObjectMapper(), new SimpleMeterRegistry(), TTL, 1024, "2.0.0", "3");
            assertThat(degraded.get("paranoia:analysis:missing")).isEmpty();
            assertThat(degraded.acquire("paranoia:analysis:missing", "worker", Duration.ofSeconds(1))).isTrue();
            degraded.put("paranoia:analysis:missing", List.of(FINDING));
            Path fixtures = Path.of(System.getProperty("user.dir")).getParent()
                .resolve("paranoia-engine/src/test/resources/fixtures").toAbsolutePath().normalize();
            SourceAnalysis localFallback = new JavaParserSourceAnalysis(degraded, new SimpleMeterRegistry(),
                "2.0.0", "3", "default", "test-scope", Duration.ofMinutes(2), Duration.ofSeconds(1));
            assertThat(localFallback.analyze(fixtures)).hasSize(9);
        } finally {
            absentFactory.destroy();
        }
    }
}
