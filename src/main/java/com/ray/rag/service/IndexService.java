package com.ray.rag.service;

import com.ray.rag.entity.*;
import com.ray.rag.entity.IndexTask.TaskStatus;
import com.ray.rag.entity.KbDocument.DocumentStatus;
import com.ray.rag.exception.BizException;
import com.ray.rag.repository.*;
import com.ray.rag.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.ByteArrayInputStream;
import java.time.LocalDateTime;
import java.util.*;

/** PostgreSQL 为队列真源。网络请求在事务外执行，行锁和领取代次保护发布事务。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class IndexService {
    private final ModelProfiles profiles;
    private final EvidenceGraph graph;
    private final KbDocumentRepository docs;
    private final DocChunkRepository chunks;
    private final IndexTaskRepository tasks;
    private final DocumentLoaderService loader;
    private final ChunkService splitter;
    private final EmbeddingService embeddings;
    private final MinioStorageService storage;
    private final AccountService accounts;
    private final PermissionService permissions;
    private final TransactionTemplate transactions;
    private final JdbcTemplate jdbc;

    private LocalDateTime now() {
        return jdbc.queryForObject("SELECT LOCALTIMESTAMP", LocalDateTime.class);
    }

    private boolean permitted(IndexTask task, KbDocument doc) {
        var uid = UserContext.getUserId();
        var dept = UserContext.getDepartmentId();
        var role = UserContext.getRole();
        try {
            var actor = accounts.requireEnabled(task.getSubmittedBy());
            UserContext.set(actor.id(), actor.department(), actor.role());
            permissions.requireWrite(doc.getKbId());
            return true;
        } catch (BizException revoked) {
            return false;
        } finally {
            if (uid == null) UserContext.clear();
            else UserContext.set(uid, dept, role);
        }
    }

    private void stop(IndexTask task, KbDocument doc, String message, boolean retry) {
        var time = now();
        task.setErrorMsg(message);
        doc.setErrorMsg(message);
        task.setLeaseUntil(null);
        if (retry && task.getAttempts() < task.getMaxRetry()) {
            task.setRetryCount(task.getRetryCount()+1);
            task.setStatus(TaskStatus.PENDING);
            task.setDueAt(time.plusSeconds(1L << task.getAttempts()));
            doc.setStatus(DocumentStatus.PENDING);
        } else {
            task.setStatus(TaskStatus.FAILED);
            task.setFinishedAt(time);
            doc.setStatus(DocumentStatus.FAILED);
        }
    }

    private record Claim(Long id, Long docId, Long kbId, int version, int attempt,
                         String key, String name, String hash) {}

    private Claim claim(Long requested) {
        var task = tasks.claimNext(requested).orElse(null);
        if (task == null) return null;
        var doc = docs.findById(task.getDocId()).orElseThrow();
        if (task.getAttempts() >= task.getMaxRetry() || !permitted(task, doc)) {
            stop(task, doc, "领取次数已达上限或写入授权已失效", false);
            return null;
        }
        var time = now();
        task.setAttempts(task.getAttempts()+1);
        task.setStatus(TaskStatus.RUNNING);
        task.setStartedAt(time);
        task.setErrorMsg(null);
        task.setLeaseUntil(time.plusMinutes(15));
        doc.setStatus(DocumentStatus.PROCESSING);
        doc.setErrorMsg(null);
        return new Claim(task.getId(), doc.getId(), doc.getKbId(), task.getTargetVersion(),
                task.getAttempts(), task.getObjectKey(), task.getInputName(), task.getContentHash());
    }

    /** 两次进程启动之间只需要保留数据库和对象存储。 */
    public boolean runNext() { return run(null); }

    public boolean run(Long requested) {
        var work = transactions.execute(status -> claim(requested));
        if (work == null) return false;
        try {
            byte[] bytes = storage.download(work.key());
            String hash = DocumentUpdateService.digest(bytes);
            if (work.hash() != null && !work.hash().equals(hash)) throw new IllegalStateException("digest");
            var parsed = loader.load(new ByteArrayInputStream(bytes), work.name());
            if (!parsed.isSuccess()) throw new IllegalStateException("parse");
            var parts = splitter.chunk(parsed);
            if (parts.isEmpty()) throw new IllegalStateException("empty document");
            List<DocChunk> rows = new ArrayList<>();
            for (int i=0; i<parts.size(); i+=32) {
                var batch = parts.subList(i, Math.min(parts.size(), i+32));
                var vectors = embeddings.embedBatch(batch.stream().map(c -> c.getContent()).toList());
                if (vectors.size()!=batch.size()) throw new IllegalStateException("embedding count");
                for (int k=0; k<batch.size(); k++) {
                    var part = batch.get(k);
                    var row = new DocChunk();
                    row.setDocId(work.docId());
                    row.setKbId(work.kbId());
                    row.setDocVersion(work.version());
                    row.setChunkIndex(part.getChunkIndex());
                    row.setContent(part.getContent());
                    row.setSearchText(String.join(" ", TsQueryBuilder.terms(
                            Objects.toString(part.getSectionTitle(),"")+" "+part.getContent())));
                    row.setPageNum(part.getPageNum());
                    row.setSectionTitle(part.getSectionTitle());
                    row.setTokenCount(part.getEstimatedTokens());
                    row.setEmbeddingSpace(profiles.space());
                    row.setEmbedding(vectors.get(k));
                    rows.add(row);
                }
                if (i+32 < parts.size() && !Boolean.TRUE.equals(transactions.execute(s ->
                        finish(work, null, null, true)))) return false;
            }
            return Boolean.TRUE.equals(transactions.execute(s -> finish(work, rows, hash, false)));
        } catch (Exception ex) {
            log.warn("[Index] task={} attempt={} error={}",work.id(),work.attempt(),ex.getClass().getSimpleName());
            transactions.executeWithoutResult(status -> finish(work, null, null, false));
            return false;
        }
    }

    private boolean finish(Claim work, List<DocChunk> rows, String hash, boolean renew) {
        var doc = docs.lockById(work.docId()).orElseThrow();
        var task = tasks.findById(work.id()).orElseThrow();
        if (task.getStatus()!=TaskStatus.RUNNING || task.getAttempts()!=work.attempt()
                || doc.getIsDeleted() || doc.getDesiredVersion()!=work.version()
                || doc.getVersion()>=work.version() || !task.getLeaseUntil().isAfter(now())) return false;
        if (!permitted(task, doc)) {
            stop(task, doc, "写入授权已失效", false);
            return false;
        }
        if (renew) {
            task.setLeaseUntil(now().plusMinutes(15));
            return true;
        }
        if (rows == null) {
            stop(task, doc, "索引失败，请检查文件和模型配置", true);
            return false;
        }
        chunks.saveAllAndFlush(rows);
        graph.index(rows);
        if (doc.getVersion()>0) chunks.deleteByDocIdAndDocVersionLessThan(doc.getId(),doc.getVersion());
        doc.setFileName(work.name());
        doc.setFileType(DocumentTxService.type(work.name()));
        doc.setFileSize(task.getInputSize());
        doc.setMinioPath(work.key());
        doc.setVersion(work.version());
        doc.setStatus(DocumentStatus.DONE);
        doc.setChunkCount(rows.size());
        doc.setTokenCount(rows.stream().mapToInt(DocChunk::getTokenCount).sum());
        doc.setIndexedAt(now());
        task.setContentHash(hash);
        task.setLeaseUntil(null);
        task.setStatus(TaskStatus.DONE);
        task.setFinishedAt(doc.getIndexedAt());
        return true;
    }
}
