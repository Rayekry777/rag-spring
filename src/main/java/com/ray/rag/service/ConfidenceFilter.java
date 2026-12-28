package com.ray.rag.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 置信度过滤器：过滤掉低分 chunk，避免不相关内容影响生成质量。
 * 由 RetrievalEngine 注入使用，不单独暴露 HTTP。
 */
@Component
@Slf4j
public class ConfidenceFilter {

    @Value("${rag.retrieval.min-score:0.3}")
    private double minScore;

    /** RRF 只表示顺序。降级保留候选供引用校验，精排未达门槛则拒答。 */
    public List<HybridRetrieverService.ScoredChunk> filter(List<HybridRetrieverService.ScoredChunk> chunks) {
        return chunks.stream()
                .filter(c -> Double.isFinite(c.score()))
                .filter(c -> c.scoreType() == HybridRetrieverService.ScoreType.RRF || c.score() >= minScore)
                .toList();
    }
}
