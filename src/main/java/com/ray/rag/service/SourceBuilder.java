package com.ray.rag.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.ray.rag.entity.KbDocument;
import com.ray.rag.repository.KbDocumentRepository;
import com.ray.rag.service.loader.CitationParser;
import com.ray.rag.vo.RagVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class SourceBuilder {

    private final CitationParser citationParser;
    private final KbDocumentRepository documentRepository;
    private final ObjectMapper objectMapper;

    /**
     * 从模型回答中解析引用，关联到文档信息，构建来源列表。
     *
     * @param answer    模型回答（含引用标注）
     * @param chunks    传入模型的 chunk 列表（顺序对应 [参考N] 编号）
     * @return 被引用的来源列表（前端展示用）
     */
    public List<RagVO.Source> buildSources(
            String answer,
            List<HybridRetrieverService.ScoredChunk> chunks) {

        // 解析被引用的 chunk 索引（1-based）
        Set<Integer> citedIndices = citationParser.extractCitedIndices(answer);

        if (citedIndices.isEmpty() || citedIndices.stream().anyMatch(i -> i < 1 || i > chunks.size())) {
            return List.of();
        }

        // 批量查询文档信息（避免 N+1 查询）
        Set<Long> docIds = chunks.stream()
                .map(sc -> sc.chunk().getDocId())
                .collect(Collectors.toSet());
        Map<Long, KbDocument> docMap = documentRepository.findAllById(docIds).stream()
                .collect(Collectors.toMap(KbDocument::getId, d -> d));

        // 组装来源信息
        List<RagVO.Source> sources = new ArrayList<>();
        for (int idx : citedIndices) {
            if (idx < 1 || idx > chunks.size()) continue;

            HybridRetrieverService.ScoredChunk sc = chunks.get(idx - 1);
            KbDocument doc = docMap.get(sc.chunk().getDocId());

            if (doc == null || Boolean.TRUE.equals(doc.getIsDeleted())
                    || !Objects.equals(doc.getVersion(), sc.chunk().getDocVersion())
                    || !Objects.equals(doc.getKbId(), sc.chunk().getKbId())) return List.of();
            sources.add(RagVO.Source.builder()
                    .reference(idx)
                    .documentVersion(doc.getVersion())
                    .scoreType(sc.scoreType().name())
                    .chunkId(sc.id())
                    .docId(sc.chunk().getDocId())
                    .docName(doc.getFileName())
                    .pageNum(sc.chunk().getPageNum())
                    .sectionTitle(sc.chunk().getSectionTitle())
                    .excerpt(sc.content().substring(0, sc.content().offsetByCodePoints(0, Math.min(512, sc.content().codePointCount(0, sc.content().length())))))
                    .score(sc.score())
                    .build());
        }

        return sources;
    }

    /**
     * 序列化来源列表为 JSON 字符串，用于存储到 chat_message.sources 字段。
     */
    public String sourcesToJson(List<RagVO.Source> sources) {
        try {
            return objectMapper.writeValueAsString(sources);
        } catch (JsonProcessingException e) {
            log.error("[SourceBuilder] 来源序列化失败：{}", e.getMessage());
            return "[]";
        }
    }
}