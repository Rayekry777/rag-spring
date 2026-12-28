package com.ray.rag.eval;


import com.ray.rag.common.ApiResponse;
import com.ray.rag.entity.DocChunk;
import com.ray.rag.eval.entity.EvalDataset;
import com.ray.rag.eval.entity.EvalReport;
import com.ray.rag.eval.service.EvalDatasetRepository;
import com.ray.rag.eval.service.EvalService;
import com.ray.rag.repository.DocChunkRepository;
import com.ray.rag.security.UserContext;
import com.ray.rag.service.PermissionService;
import com.ray.rag.exception.BizException;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/eval")
@RequiredArgsConstructor
public class EvalController {

    private final PermissionService permissions;
    private final EvalService evalService;
    private final EvalDatasetRepository datasetRepository;
    private final DocChunkRepository chunkRepository;

    /** 触发评估（管理员专用） */
    @PostMapping("/{kbId}/run")
    public ApiResponse<EvalReport> runEval(
            @PathVariable Long kbId,
            @RequestParam(defaultValue = "latest") String version) {
        permissions.requireAdmin(kbId);
        EvalReport report = evalService.runEvaluation(kbId, version);
        return ApiResponse.ok(report);
    }

    /** 查看历史评估对比 */
    @GetMapping("/{kbId}/history")
    public ApiResponse<List<EvalReport>> getHistory(@PathVariable Long kbId) {
        permissions.requireAdmin(kbId);
        return ApiResponse.ok(evalService.compareVersions(kbId));
    }

    // ==================== 评估数据集管理 ====================

    /** 查询知识库的评估数据集 */
    @GetMapping("/{kbId}/dataset")
    public ApiResponse<List<EvalDataset>> listDataset(@PathVariable Long kbId) {
        permissions.requireAdmin(kbId);
        return ApiResponse.ok(datasetRepository.findByKbId(kbId));
    }

    /** 新增评估问题 */
    @PostMapping("/{kbId}/dataset")
    public ApiResponse<EvalDataset> addQuestion(
            @PathVariable Long kbId,
            @RequestBody EvalDatasetRequest req) {
        permissions.requireAdmin(kbId);
        validateEvidence(kbId, req.getExpectedChunkIds());
        EvalDataset item = new EvalDataset();
        item.setKbId(kbId);
        item.setQuestion(req.getQuestion());
        item.setExpectedAnswer(req.getExpectedAnswer());
        item.setExpectedChunkIds(req.getExpectedChunkIds());
        item.setCreatedBy(UserContext.getUserId());
        return ApiResponse.ok(datasetRepository.save(item));
    }

    /** 更新评估问题（含回填 expectedChunkIds） */
    @PutMapping("/{kbId}/dataset/{id}")
    public ApiResponse<EvalDataset> updateQuestion(
            @PathVariable Long kbId,
            @PathVariable Long id,
            @RequestBody EvalDatasetRequest req) {
        permissions.requireAdmin(kbId);
        validateEvidence(kbId, req.getExpectedChunkIds());
        EvalDataset item = scopedQuestion(kbId, id);
        if (req.getQuestion() != null) item.setQuestion(req.getQuestion());
        if (req.getExpectedAnswer() != null) item.setExpectedAnswer(req.getExpectedAnswer());
        if (req.getExpectedChunkIds() != null) item.setExpectedChunkIds(req.getExpectedChunkIds());
        return ApiResponse.ok(datasetRepository.save(item));
    }

    /** 删除评估问题 */
    @DeleteMapping("/{kbId}/dataset/{id}")
    public ApiResponse<Void> deleteQuestion(
            @PathVariable Long kbId,
            @PathVariable Long id) {
        permissions.requireAdmin(kbId);
        datasetRepository.delete(scopedQuestion(kbId, id));
        return ApiResponse.ok(null);
    }

    // ==================== Chunk 查询（用于标注 expectedChunkIds） ====================

    /** 查询知识库下的所有 Chunk（只返回 id、docId、chunkIndex 和内容摘要） */
    @GetMapping("/{kbId}/chunks")
    public ApiResponse<List<ChunkSummary>> listChunks(@PathVariable Long kbId) {
        permissions.requireAdmin(kbId);
        List<DocChunk> chunks = chunkRepository.findByKbId(kbId);
        List<ChunkSummary> summaries = chunks.stream().map(c -> {
            ChunkSummary s = new ChunkSummary();
            s.setId(c.getId());
            s.setDocId(c.getDocId());
            s.setChunkIndex(c.getChunkIndex());
            s.setContent(c.getContent().length() > 200
                    ? c.getContent().substring(0, 200) + "..."
                    : c.getContent());
            s.setTokenCount(c.getTokenCount());
            return s;
        }).toList();
        return ApiResponse.ok(summaries);
    }

    private EvalDataset scopedQuestion(Long kbId, Long id) {
        return datasetRepository.findById(id).filter(item -> kbId.equals(item.getKbId()))
                .orElseThrow(() -> BizException.notFound("评估数据不存在"));
    }

    private void validateEvidence(Long kbId, Long[] ids) {
        if (ids == null || ids.length == 0) return;
        if (java.util.Arrays.stream(ids).anyMatch(java.util.Objects::isNull)
                || chunkRepository.findAllById(List.of(ids)).stream()
                    .filter(c -> kbId.equals(c.getKbId())).count() != ids.length) {
            throw BizException.badRequest("标注片段须唯一且属于当前知识库");
        }
    }

    @Data
    public static class EvalDatasetRequest {
        private String question;
        private String expectedAnswer;
        private Long[] expectedChunkIds;
    }

    @Data
    public static class ChunkSummary {
        private Long id;
        private Long docId;
        private Integer chunkIndex;
        private String content;
        private Integer tokenCount;
    }
}