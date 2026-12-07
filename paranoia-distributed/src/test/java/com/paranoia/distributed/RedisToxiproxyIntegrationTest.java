package com.paranoia.distributed;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paranoia.engine.service.JavaParserAnaliseService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.ToxiproxyContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class RedisToxiproxyIntegrationTest {
    private static final Network NETWORK = Network.newNetwork();
    @Container static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
        .withExposedPorts(6379).withNetwork(NETWORK).withNetworkAliases("redis");
    @Container static final ToxiproxyContainer TOXIPROXY = new ToxiproxyContainer(
        DockerImageName.parse("ghcr.io/shopify/toxiproxy:2.5.0")).withNetwork(NETWORK);
    @TempDir Path source;

    @Test
    void networkCutFallsBackToDeterministicAnalysisAndRecovers() throws Exception {
        Files.writeString(source.resolve("Example.java"),
            "class Example { @org.springframework.transaction.annotation.Transactional public void save() {} }");
        var proxy = TOXIPROXY.getProxy(REDIS, 6379);
        RedisStandaloneConfiguration redisConfig = new RedisStandaloneConfiguration(TOXIPROXY.getHost(), proxy.getProxyPort());
        LettuceClientConfiguration client = LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build();
        LettuceConnectionFactory connection = new LettuceConnectionFactory(redisConfig, client);
        connection.afterPropertiesSet();
        try {
            StringRedisTemplate template = new StringRedisTemplate(connection);
            template.afterPropertiesSet();
            SimpleMeterRegistry metrics = new SimpleMeterRegistry();
            RedisAnalysisResultCache cache = new RedisAnalysisResultCache(template, new ObjectMapper(), metrics,
                Duration.ofMinutes(1), 64 * 1024, "engine", "rules");
            JavaParserSourceAnalysis analysis = new JavaParserSourceAnalysis(cache, metrics, "engine", "rules",
                "default", "local-test", Duration.ofSeconds(5), Duration.ofMillis(100));
            var expected = new JavaParserAnaliseService().analisar(source.toString());
            proxy.setConnectionCut(true);
            for (int i = 0; i < 2; i++) assertThat(analysis.analyze(source)).isEqualTo(expected);
            assertThat(cache.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);
            proxy.setConnectionCut(false);
            Thread.sleep(5100);
            assertThat(analysis.analyze(source)).isEqualTo(expected);
            assertThat(analysis.analyze(source)).isEqualTo(expected);
            assertThat(cache.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
        } finally {
            proxy.setConnectionCut(false);
            connection.destroy();
        }
    }
}
