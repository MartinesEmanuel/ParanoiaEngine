package com.paranoia.distributed;

import com.paranoia.engine.model.FragilidadePoint;
import com.paranoia.engine.service.JavaParserAnaliseService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
class JavaParserSourceAnalysis implements SourceAnalysis {
    private final JavaParserAnaliseService analyzer = new JavaParserAnaliseService();
    private final AnalysisResultCache cache;
    private final MeterRegistry metrics;
    private final String engineVersion;
    private final String rulesVersion;
    private final String analysisConfig;
    private final String isolationScope;
    private final Duration lockLease;
    private final Duration lockWait;

    JavaParserSourceAnalysis(AnalysisResultCache cache, MeterRegistry metrics,
        @Value("${paranoia.cache.engine-version:2.0.0}") String engineVersion,
        @Value("${paranoia.cache.rules-version:3}") String rulesVersion,
        @Value("${paranoia.cache.analysis-config:default}") String analysisConfig,
        @Value("${paranoia.cache.scope:local}") String isolationScope,
        @Value("${paranoia.cache.redis.lock-lease:PT2M}") Duration lockLease,
        @Value("${paranoia.cache.redis.lock-wait:PT1S}") Duration lockWait) {
        this.cache = cache;
        this.metrics = metrics;
        this.engineVersion = engineVersion;
        this.rulesVersion = rulesVersion;
        this.analysisConfig = analysisConfig;
        this.isolationScope = isolationScope;
        this.lockLease = lockLease;
        this.lockWait = lockWait;
    }

    @Override
    public List<FragilidadePoint> analyze(Path path) throws Exception {
        if (!cache.enabled()) return runAnalysis(path, "disabled");

        String key = AnalysisCacheKey.forDirectory(path, engineVersion, rulesVersion, analysisConfig, isolationScope);
        Optional<List<FragilidadePoint>> cached = cache.get(key);
        if (cached.isPresent()) {
            metrics.counter("paranoia.cache.hits").increment();
            return cached.get();
        }
        metrics.counter("paranoia.cache.misses").increment();

        String owner = UUID.randomUUID().toString();
        if (!cache.acquire(key, owner, lockLease)) {
            try {
                List<FragilidadePoint> joined = awaitCacheFill(key);
                if (joined != null) return joined;
                metrics.counter("paranoia.cache.singleflight_fallbacks").increment();
                return runAnalysis(path, "stampede_fallback");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for an identical analysis", interrupted);
            }
        }

        try {
            // Another worker may have filled the key between the first lookup and lock acquisition.
            Optional<List<FragilidadePoint>> afterLock = cache.get(key);
            if (afterLock.isPresent()) return afterLock.get();
            List<FragilidadePoint> result = runAnalysis(path, "cold");
            String afterAnalysis = AnalysisCacheKey.forDirectory(path, engineVersion, rulesVersion,
                analysisConfig, isolationScope);
            if (key.equals(afterAnalysis)) cache.put(key, result);
            else metrics.counter("paranoia.cache.skipped", "reason", "input_changed").increment();
            return result;
        } finally {
            cache.release(key, owner);
        }
    }

    private List<FragilidadePoint> awaitCacheFill(String key) throws InterruptedException {
        long deadline = System.nanoTime() + lockWait.toNanos();
        do {
            Thread.sleep(50);
            Optional<List<FragilidadePoint>> cached = cache.get(key);
            if (cached.isPresent()) {
                metrics.counter("paranoia.cache.coalesced_hits").increment();
                return cached.get();
            }
        } while (System.nanoTime() < deadline);
        return null;
    }

    private List<FragilidadePoint> runAnalysis(Path path, String mode) {
        Timer.Sample sample = Timer.start(metrics);
        try {
            return analyzer.analisar(path.toString());
        } finally {
            sample.stop(metrics.timer("paranoia.analysis.duration", "cache_mode", mode));
        }
    }
}
