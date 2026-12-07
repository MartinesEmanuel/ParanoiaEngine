package com.paranoia.distributed;

import com.paranoia.engine.model.FragilidadePoint;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

interface AnalysisResultCache {
    boolean enabled();
    Optional<List<FragilidadePoint>> get(String key);
    void put(String key, List<FragilidadePoint> findings);
    boolean acquire(String key, String owner, Duration lease);
    void release(String key, String owner);
    void invalidate(String key);
}
