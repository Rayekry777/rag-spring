package com.ray.rag.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 可在 API 节点关闭轮询，多实例通过 SKIP LOCKED 分摊任务。 */
@Component
@EnableScheduling
@ConditionalOnProperty(name="rag.worker.enabled", havingValue="true", matchIfMissing=true)
@RequiredArgsConstructor
public class IndexTaskLauncher {
    private final IndexService worker;

    @Scheduled(fixedDelayString="${rag.worker.delay-ms:2000}")
    public void poll() { worker.runNext(); }
}
