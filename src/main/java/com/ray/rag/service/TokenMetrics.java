package com.ray.rag.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * AI Token 消耗指标。
 *
 * <p>这里只保存低基数、进程级的累计值。Prometheus 导出后，
 * {@code rag.embedding.tokens} 会呈现为 {@code rag_embedding_tokens_total}。</p>
 */
@Component
public class TokenMetrics {

    static final String EMBEDDING_TOKENS_METRIC = "rag.embedding.tokens";

    private final Counter embeddingTokens;

    public TokenMetrics(MeterRegistry meterRegistry) {
        this.embeddingTokens = Counter.builder(EMBEDDING_TOKENS_METRIC)
                .description("Total number of tokens consumed by embedding API calls")
                .baseUnit("tokens")
                .register(meterRegistry);
    }

    /**
     * 累计一次 Embedding API 响应报告的 Token 消耗。
     *
     * <p>监控代码不应影响主业务，因此供应商未返回用量（0）或返回异常负数时直接忽略。</p>
     */
    public void recordEmbeddingTokens(long tokenCount) {
        if (tokenCount > 0) {
            embeddingTokens.increment(tokenCount);
        }
    }
}
