package com.ray.rag.service;


import com.ray.rag.entity.DocChunk;
import com.ray.rag.exception.BizException;
import com.ray.rag.repository.DocChunkRepository;
import com.ray.rag.repository.KbPermissionRepository;
import com.ray.rag.repository.KnowledgeBaseRepository;
import com.ray.rag.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class HybridRetrieverService {
    private final ModelProfiles profiles;

    private final EmbeddingService embeddingService;
    private final DocChunkRepository chunkRepository;
    private final TsQueryBuilder tsQueryBuilder;
    private final KnowledgeBaseRepository kbRepository;
    private final KbPermissionRepository permissionRepository;

    @Value("${rag.retrieval.vector-top-k:20}")
    private int vectorTopK;

    @Value("${rag.retrieval.fulltext-top-k:20}")
    private int fulltextTopK;

    @Value("${rag.retrieval.vector-min-score:0.30}")
    private double vectorFloor;

    /** Compare cosine to its own floor before ranking. Never threshold a reciprocal rank. */
    List<ScoredChunk> vector(String question,List<Long> ids) {
        float[] query=embeddingService.embed(question);
        return chunkRepository.findByVectorSimilarity(ids,toVectorString(query),vectorTopK,profiles.space()).stream()
                .map(c -> new ScoredChunk(c, cosine(query,c.getEmbedding()),ScoreType.VECTOR))
                .filter(c -> c.score()>=vectorFloor).toList();
    }

    static double cosine(float[] a,float[] b) {
        if (b==null || a.length!=b.length) return -1;
        double dot=0,x=0,y=0;
        for (int i=0;i<a.length;i++) {
            dot+=(double)a[i]*b[i];
            x+=(double)a[i]*a[i];
            y+=(double)b[i]*b[i];
        }
        return x*y==0 ? -1 : dot/Math.sqrt(x*y);
    }

    public List<ScoredChunk> retrieve(String question,List<Long> ids,int limit) {
        return retrieve(question,ids,limit,false,new ArrayList<>());
    }

    public List<ScoredChunk> retrieve(String question,List<Long> ids,int limit,boolean vectorOnly,List<String> steps) {
        var codes=TsQueryBuilder.codes(question);
        String query=codes.isEmpty()?tsQueryBuilder.build(question):String.join(" | ",codes);
        List<DocChunk> lexical=vectorOnly || query==null ? List.of()
                :chunkRepository.findByFullTextSearch(ids,query,fulltextTopK,profiles.space());
        if (!vectorOnly) steps.add("keyword");
        List<ScoredChunk> dense;
        try {
            dense=vector(question,ids);
            steps.add("vector");
        } catch (RuntimeException e) {
            if (lexical.isEmpty() || e instanceof org.springframework.dao.DataAccessException) throw e;
            steps.add("vector_failed");
            dense=List.of();
        }
        if (vectorOnly) return dense.stream().limit(limit).toList();
        steps.add("rrf");
        List<List<DocChunk>> rankings=new ArrayList<>(List.of(dense.stream().map(ScoredChunk::chunk).toList(),lexical));
        if (!codes.isEmpty() && !lexical.isEmpty()) {
            steps.add("identifier");
            rankings.add(lexical);
            var specific = specificMatches(codes, lexical);
            if (!specific.isEmpty()) {
                rankings.add(specific);
                steps.add("specific_identifier");
            }
        }
        return fuse(rankings,limit);
    }

    // Repeated product codes in headers should not drown out a specific release number.
    static List<DocChunk> specificMatches(Set<String> codes, List<DocChunk> hits) {
        if (codes.size() < 2) return List.of();
        Map<String, List<DocChunk>> matches = new HashMap<>();
        for (var hit : hits) {
            var terms = new HashSet<>(Arrays.asList(Objects.toString(hit.getSearchText(), "").split(" ")));
            for (var code : codes) {
                if (terms.contains(code)) matches.computeIfAbsent(code, k -> new ArrayList<>()).add(hit);
            }
        }
        var sizes = matches.values().stream().mapToInt(List::size).summaryStatistics();
        if (sizes.getCount() < 2 || sizes.getMin() == sizes.getMax()) return List.of();
        var selected = new HashSet<Long>();
        matches.values().stream().filter(rows -> rows.size() == sizes.getMin())
                .forEach(rows -> rows.forEach(row -> selected.add(row.getId())));
        return hits.stream().filter(row -> selected.contains(row.getId())).toList();
    }

    static List<ScoredChunk> fuse(List<List<DocChunk>> rankings,int limit) {
        Map<Long,Double> scores=new HashMap<>();
        Map<Long,DocChunk> chunks=new HashMap<>();
        for (var list:rankings) {
            Set<Long> seen=new HashSet<>();
            for (int i=0;i<list.size();i++) {
                var chunk=list.get(i);
                if (!seen.add(chunk.getId())) continue;
                scores.merge(chunk.getId(),1d/(61+i),Double::sum);
                chunks.put(chunk.getId(),chunk);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<Long,Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(e->new ScoredChunk(chunks.get(e.getKey()),e.getValue())).limit(limit).toList();
    }

    private String toVectorString(float[] embedding) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < embedding.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(embedding[i]);
        }
        sb.append("]");
        return sb.toString();
    }

    /** 带分数的 Chunk 包装类 */
    public enum ScoreType { RRF, RERANK, VECTOR }

    public record ScoredChunk(DocChunk chunk, double score, ScoreType scoreType) {
        public ScoredChunk(DocChunk chunk, double score) { this(chunk, score, ScoreType.RRF); }
        public Long id() { return chunk.getId(); }
        public String content() { return chunk.getContent(); }
    }

    /**
     * 权限安全的混合检索——在调用前过滤 kbIds。
     * 用户传入 kbIds，只有实际有权限的才会被检索。
     */
    public List<ScoredChunk> retrieveWithPermissionCheck(
            String question, List<Long> requestedKbIds, int topN) {

        List<Long> allowedKbIds = filterAllowedKbIds(requestedKbIds);

        if (allowedKbIds.isEmpty()) {
            throw BizException.forbidden("您对所请求的知识库没有访问权限");
        }

        if (allowedKbIds.size() < requestedKbIds.size()) {
            List<Long> denied = requestedKbIds.stream()
                    .filter(id -> !allowedKbIds.contains(id))
                    .toList();
            log.warn("[权限过滤] userId={} 无权访问 kbIds={}，已过滤",
                    UserContext.getUserId(), denied);
        }

        return retrieve(question, allowedKbIds, topN);
    }

    private List<Long> filterAllowedKbIds(List<Long> kbIds) {
        if (UserContext.isAdmin()) return kbIds;

        String userId = String.valueOf(UserContext.getUserId());
        String deptId = UserContext.getDepartmentId();

        return kbIds.stream()
                .filter(kbId -> {
                    boolean isPublic = kbRepository.findById(kbId)
                            .map(kb -> kb.getIsPublic())
                            .orElse(false);
                    if (isPublic) return true;

                    return permissionRepository.existsByKbIdAndSubjectTypeAndSubjectId(
                            kbId, "USER", userId)
                            || permissionRepository.existsByKbIdAndSubjectTypeAndSubjectId(
                            kbId, "DEPARTMENT", deptId);
                })
                .toList();
    }
}