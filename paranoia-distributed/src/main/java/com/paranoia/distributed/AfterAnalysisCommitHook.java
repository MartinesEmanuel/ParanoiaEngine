package com.paranoia.distributed;

import java.util.UUID;

interface AfterAnalysisCommitHook {
    void afterCommit(UUID jobId, int attempt) throws Exception;
}
