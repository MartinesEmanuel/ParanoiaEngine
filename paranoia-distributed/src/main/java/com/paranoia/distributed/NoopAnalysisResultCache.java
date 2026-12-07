package com.paranoia.distributed;

import com.paranoia.engine.model.FragilidadePoint;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
@ConditionalOnProperty(name = "paranoia.cache.redis.enabled", havingValue = "false", matchIfMissing = true)
class NoopAnalysisResultCache implements AnalysisResultCache {
    @Override public boolean enabled() { return false; }
    @Override public Optional<List<FragilidadePoint>> get(String key) { return Optional.empty(); }
    @Override public void put(String key, List<FragilidadePoint> findings) {}
    @Override public boolean acquire(String key, String owner, Duration lease) { return true; }
    @Override public void release(String key, String owner) {}
    @Override public void invalidate(String key) {}
}
