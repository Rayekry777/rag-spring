package com.ray.rag.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenMetricsTest {

    private SimpleMeterRegistry meterRegistry;
    private TokenMetrics tokenMetrics;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        tokenMetrics = new TokenMetrics(meterRegistry);
    }

    @Test
    void accumulatesEmbeddingTokens() {
        tokenMetrics.recordEmbeddingTokens(120);
        tokenMetrics.recordEmbeddingTokens(80);

        assertThat(embeddingTokenCount()).isEqualTo(200);
    }

    @Test
    void ignoresZeroAndNegativeTokenCounts() {
        tokenMetrics.recordEmbeddingTokens(0);
        tokenMetrics.recordEmbeddingTokens(-10);

        assertThat(embeddingTokenCount()).isZero();
    }

    private double embeddingTokenCount() {
        return meterRegistry.get(TokenMetrics.EMBEDDING_TOKENS_METRIC)
                .counter()
                .count();
    }
}
