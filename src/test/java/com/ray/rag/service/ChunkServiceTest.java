package com.ray.rag.service;


import com.ray.rag.service.loader.ParseResult;
import com.ray.rag.service.splitter.ChunkConfig;
import com.ray.rag.service.splitter.ChunkResult;
import com.ray.rag.service.splitter.SlidingWindowChunkSplitter;
import com.ray.rag.service.splitter.StructureAwareChunkSplitter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkServiceTest {

    private ChunkService chunkService;

    @BeforeEach
    void setUp() {
        SlidingWindowChunkSplitter slidingWindowSplitter = new SlidingWindowChunkSplitter();
        StructureAwareChunkSplitter structureAwareSplitter =
                new StructureAwareChunkSplitter(slidingWindowSplitter);
        chunkService = new ChunkService(slidingWindowSplitter, structureAwareSplitter);
    }

    @Test
    void chunksNotTooLargeOrTooSmall() {
        String longText = "这是一段测试文本。".repeat(200); // 约 1800 字符
        ParseResult result = ParseResult.builder()
                .success(true)
                .pages(List.of(ParseResult.PageContent.builder()
                        .pageNum(1)
                        .text(longText)
                        .build()))
                .totalPages(1)
                .build();

        ChunkConfig config = ChunkConfig.builder()
                .chunkSize(512)
                .chunkOverlap(64)
                .build();

        List<ChunkResult> chunks = chunkService.chunk(result, config);

        assertThat(chunks).isNotEmpty();
        for (ChunkResult chunk : chunks) {
            // 每块不应超过 chunkSize（findGoodBreakPoint 只向前回退断点，不会超出上限）
            assertThat(chunk.getContent().length()).isLessThanOrEqualTo(512);
            // 每块至少 20 字符（ChunkService 已过滤更短的碎片）
            assertThat(chunk.getContent().length()).isGreaterThanOrEqualTo(20);
        }

        // 验证相邻块有重叠
        if (chunks.size() >= 2) {
            String end0 = chunks.get(0).getContent();
            String start1 = chunks.get(1).getContent();
            // 第一块末尾的内容应该出现在第二块开头附近（重叠）
            String overlapPart = end0.substring(Math.max(0, end0.length() - 64));
            assertThat(start1).contains(overlapPart.substring(0, Math.min(30, overlapPart.length())));
        }
    }
}
