package com.ray.rag.service;

import com.ray.rag.entity.*;
import com.ray.rag.exception.BizException;
import com.ray.rag.repository.*;
import com.ray.rag.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Locale;

/** 在文档行锁内分配版本并提交任务。原件和发布版本由工作进程一起切换。 */
@Service
@RequiredArgsConstructor
public class DocumentTxService {
    private final KbDocumentRepository docs;
    private final IndexTaskRepository tasks;
    private final DocChunkRepository chunks;
    private final PermissionService access;
    private final JdbcTemplate jdbc;

    public record Input(String name, String key, long size, String hash) {}
    public record Submission(KbDocument document, IndexTask task) {}

    static String type(String name) {
        return name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
    }

    private KbDocument lock(Long id) {
        return docs.lockById(id).filter(d -> !d.getIsDeleted())
                .orElseThrow(() -> BizException.notFound("文档不存在"));
    }

    @Transactional
    public Submission upload(Long kb, Long id, Input input) {
        access.requireWrite(kb);
        KbDocument doc;
        if (id == null) {
            doc = new KbDocument();
            doc.setKbId(kb);
            doc.setUploadedBy(UserContext.getUserId());
            doc.setMinioPath(input.key());
            doc.setFileName(input.name());
            doc.setFileType(type(input.name()));
            doc.setFileSize(input.size());
            docs.save(doc);
        } else {
            doc = lock(id);
            if (!kb.equals(doc.getKbId())) throw BizException.notFound("文档不存在");
        }
        return enqueue(doc, input, UserContext.getUserId());
    }

    @Transactional
    public Submission reuse(Long kb, Long id, Integer version) {
        KbDocument doc = lock(id);
        if (!kb.equals(doc.getKbId())) throw BizException.notFound("文档不存在");
        access.requireWrite(kb);
        int source = version != null ? version : doc.getVersion();
        var old = tasks.findByDocIdAndTargetVersion(id, source)
                .filter(task -> task.getStatus() == IndexTask.TaskStatus.DONE)
                .orElseThrow(() -> new BizException(409, "指定版本尚未发布"));
        return enqueue(doc, new Input(old.getInputName(), old.getObjectKey(), old.getInputSize(),
                old.getContentHash()), UserContext.getUserId());
    }

    private void cancel(Long id) {
        jdbc.update("""
            UPDATE kb_index_task SET status='CANCELLED',lease_until=NULL,finished_at=LOCALTIMESTAMP
            WHERE doc_id=? AND status IN ('PENDING','RUNNING')
            """, id);
    }

    private Submission enqueue(KbDocument doc, Input input, Long owner) {
        cancel(doc.getId());
        doc.setDesiredVersion(doc.getDesiredVersion()+1);
        doc.setStatus(KbDocument.DocumentStatus.PENDING);
        doc.setErrorMsg(null);
        var task = new IndexTask();
        task.setDueAt(jdbc.queryForObject("SELECT LOCALTIMESTAMP", java.time.LocalDateTime.class));
        task.setDocId(doc.getId());
        task.setTargetVersion(doc.getDesiredVersion());
        task.setObjectKey(input.key());
        task.setInputName(input.name());
        task.setInputSize(input.size());
        task.setContentHash(input.hash());
        task.setSubmittedBy(owner);
        return new Submission(doc, tasks.save(task));
    }

    @Transactional
    public void delete(Long id) {
        var doc = lock(id);
        access.requireWrite(doc.getKbId());
        doc.setIsDeleted(true);
        cancel(id);
        chunks.deleteByDocId(id);
    }
}
