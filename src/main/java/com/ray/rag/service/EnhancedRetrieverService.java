package com.ray.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 带查询改写的检索服务。
 * 策略：原始问题 + HyDE 假设答案 → 各自向量化 → 多路检索 → RRF 融合。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class EnhancedRetrieverService {
    private final HybridRetrieverService hybridRetriever;
    private final QueryRewriterService queryRewriter;
    @Value("${rag.retrieval.hyde:false}")
    private boolean hydeEnabled;

    public List<HybridRetrieverService.ScoredChunk> retrieveWithHyde(String question,List<Long> ids,int limit) {
        var base=hybridRetriever.retrieve(question,ids,limit);
        return hydeEnabled ? expand(question,ids,base,limit,new ArrayList<>()) : base;
    }

    List<HybridRetrieverService.ScoredChunk> expand(String q,List<Long> ids,
            List<HybridRetrieverService.ScoredChunk> base,int limit,List<String> steps) {
        String text=queryRewriter.generateHypotheticalAnswer(q);
        if (text!=null && !text.isBlank() && !q.equals(text)) {
            try {
                var extra=hybridRetriever.vector(text.substring(0,Math.min(800,text.length())),ids).stream().map(c->c.chunk()).toList();
                steps.add("hyde");
                return HybridRetrieverService.fuse(List.of(base.stream().map(c->c.chunk()).toList(),extra),limit);
            } catch (org.springframework.dao.DataAccessException e) { throw e; }
            catch (RuntimeException e) { log.warn("HyDE unavailable"); }
        }
        steps.add("hyde_failed");
        return base;
    }
}
