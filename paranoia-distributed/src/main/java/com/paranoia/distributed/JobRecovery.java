package com.paranoia.distributed;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("api")
class JobRecovery {
    private final JobStore store;
    JobRecovery(JobStore store) { this.store = store; }
    @Scheduled(fixedDelayString = "${paranoia.recovery.poll-ms:60000}")
    void recover() { store.recoverStale(); }
}
