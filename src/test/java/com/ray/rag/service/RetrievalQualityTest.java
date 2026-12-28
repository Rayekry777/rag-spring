package com.ray.rag.service;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RetrievalQualityTest {
    @Test void identifiersAndPunctuation() {
        assertTrue(TsQueryBuilder.terms("请问 HR-230 的年假？").containsAll(List.of("hr230","年假")));
        assertNull(new TsQueryBuilder().build("|!&()"));
        assertEquals(Set.of(new EvidenceGraph.Fact("北辰项目","属于","技术中心")),
                EvidenceGraph.extract("北辰项目属于技术中心。"));
    }

    @Test void distinguishRevisionFromHeader() {
        var hits = new ArrayList<com.ray.rag.entity.DocChunk>();
        for (String text : List.of("imx6", "imx6 header", "v21")) {
            var row = new com.ray.rag.entity.DocChunk();
            row.setId((long) hits.size() + 1);
            row.setSearchText(text);
            hits.add(row);
        }
        assertEquals(List.of(hits.getLast()), HybridRetrieverService.specificMatches(
                TsQueryBuilder.codes("IMX6 V2.1"), hits));
        assertTrue(HybridRetrieverService.specificMatches(Set.of("imx6"), hits).isEmpty());
    }

    @Test void documentLevelDiscount() {
        var scored=RetrievalMetrics.score(List.of("x","x","b","c"),List.of("a","b"));
        assertEquals(.5,scored.mrr());
        assertEquals(.5,scored.recall_at_5());
        assertEquals(.3868528072,scored.ndcg_at_5(),1e-8);
        var empty=RetrievalMetrics.score(List.of(),List.of());
        assertNull(empty.hit_at_5());
        assertEquals(1.0,empty.empty_correct());
        assertEquals(.5,RetrievalMetrics.average(List.of(scored,empty)).mrr());
    }
}
