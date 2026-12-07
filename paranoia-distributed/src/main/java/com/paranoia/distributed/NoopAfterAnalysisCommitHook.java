package com.paranoia.distributed;

import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
class NoopAfterAnalysisCommitHook implements AfterAnalysisCommitHook {
    @Override public void afterCommit(UUID jobId, int attempt) {}
}
