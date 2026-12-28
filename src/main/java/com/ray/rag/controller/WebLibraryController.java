package com.ray.rag.controller;

import com.ray.rag.dto.KnowledgeBaseCreateDTO;
import com.ray.rag.entity.*;
import com.ray.rag.exception.BizException;
import com.ray.rag.repository.*;
import com.ray.rag.security.UserContext;
import com.ray.rag.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** 共享知识库接口。响应不暴露对象键、提交者或模型服务的错误详情。 */
@RestController
@RequestMapping("/api/web/v1")
@RequiredArgsConstructor
public class WebLibraryController {
    private final KnowledgeBaseService knowledge;
    private final PermissionService access;
    private final KbPermissionRepository grants;
    private final KbDocumentRepository docs;
    private final IndexTaskRepository tasks;
    private final DocumentUpdateService files;
    private final DocumentTxService tx;
    private final MinioStorageService storage;
    private final JdbcTemplate jdbc;
    private final com.ray.rag.service.ModelProfiles profiles;

    public record Create(String name) {}
    public record GrantRequest(String subject_type, String subject_id, String permission) {}
    public record Grant(String id, String subject_type, String subject_id, String permission) {
        static Grant view(KbPermission row) {
            return new Grant(row.getId().toString(), row.getSubjectType(), row.getSubjectId(), row.getPermission());
        }
    }
    public record Document(String id, String name, String status, int active_version, int desired_version,
                           int chunk_count, String error, boolean needs_reindex) {
        static Document view(KbDocument d, boolean stale) {
            return new Document(d.getId().toString(), d.getFileName(), d.getStatus().name(), d.getVersion(),
                    d.getDesiredVersion(), Objects.requireNonNullElse(d.getChunkCount(), 0),
                    d.getErrorMsg()==null ? null : "文档索引失败", stale);
        }
    }
    public record Task(String id, String document_id, int target_version, String name,
                       String status, int attempts, String error) {
        static Task view(IndexTask t) {
            return new Task(t.getId().toString(), t.getDocId().toString(), t.getTargetVersion(),
                    t.getInputName(), t.getStatus().name(), t.getAttempts(), t.getErrorMsg());
        }
    }

    @PostMapping("/kb")
    @ResponseStatus(HttpStatus.CREATED)
    public WebController.KB create(@RequestBody Create request) {
        if (request.name()==null || request.name().isBlank() || request.name().length()>100)
            throw BizException.badRequest("知识库名称为 1 至 100 字");
        var dto = new KnowledgeBaseCreateDTO();
        dto.setName(request.name().strip());
        var kb = knowledge.create(dto);
        return new WebController.KB(kb.getId().toString(), kb.getName(), "ADMIN");
    }

    private String owner(Long kb, boolean lock) {
        var owners = jdbc.queryForList("SELECT created_by FROM kb_knowledge_base WHERE id=? AND NOT is_deleted"
                + (lock ? " FOR UPDATE" : ""), Long.class, kb);
        if (owners.isEmpty()) throw BizException.notFound("知识库不存在");
        access.requireAdmin(kb);
        return owners.getFirst().toString();
    }

    @GetMapping("/kb/{kb}/grants")
    public List<Grant> listGrants(@PathVariable Long kb) {
        String creator = owner(kb, false);
        return grants.findByKbId(kb).stream().filter(g -> !("USER".equals(g.getSubjectType())
                && creator.equals(g.getSubjectId()))).sorted(Comparator.comparing(KbPermission::getId))
                .map(Grant::view).toList();
    }

    @PutMapping("/kb/{kb}/grants")
    @Transactional
    public Grant grant(@PathVariable Long kb, @RequestBody GrantRequest req) {
        String creator = owner(kb, true);
        String target = Objects.toString(req.subject_id(), "").strip();
        boolean user = "USER".equals(req.subject_type());
        if ((!user && !"DEPARTMENT".equals(req.subject_type())) || target.isBlank() || target.length()>50
                || (user && !target.matches("[1-9][0-9]{0,18}"))
                || !Set.of("READ","WRITE","ADMIN").contains(Objects.toString(req.permission(),""))) {
            throw BizException.badRequest("授权参数无效");
        }
        if (user && creator.equals(target)) throw new BizException(409,"创建者权限不可更改");
        if (user && jdbc.queryForList("SELECT id FROM kb_account WHERE id::text=? AND enabled",
                Long.class, target).isEmpty()) throw BizException.notFound("用户不存在或已禁用");
        var row = grants.findByKbId(kb).stream().filter(g -> req.subject_type().equals(g.getSubjectType())
                && target.equals(g.getSubjectId())).findFirst().orElseGet(KbPermission::new);
        row.setKbId(kb);
        row.setSubjectType(req.subject_type());
        row.setSubjectId(target);
        row.setPermission(req.permission());
        row.setGrantedBy(UserContext.getUserId());
        return Grant.view(grants.save(row));
    }

    @DeleteMapping("/kb/{kb}/grants/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void revoke(@PathVariable Long kb, @PathVariable Long id) {
        String creator = owner(kb, true);
        var row = grants.findById(id).filter(g -> kb.equals(g.getKbId()))
                .orElseThrow(() -> BizException.notFound("授权不存在"));
        if ("USER".equals(row.getSubjectType()) && creator.equals(row.getSubjectId()))
            throw new BizException(409,"创建者权限不可更改");
        grants.delete(row);
    }

    @GetMapping("/kb/{kb}/documents")
    public List<Document> list(@PathVariable Long kb) {
        access.requireRead(kb);
        var current = new java.util.HashSet<>(jdbc.queryForList("""
            SELECT DISTINCT c.doc_id FROM kb_doc_chunk c JOIN kb_document d ON d.id=c.doc_id
            WHERE c.kb_id=? AND c.doc_version=d.version AND c.embedding_space=? AND c.search_text IS NOT NULL
            """,Long.class,kb,profiles.space()));
        return docs.findByKbIdAndIsDeletedFalse(kb).stream().sorted(Comparator.comparing(KbDocument::getId))
                .map(d -> Document.view(d,d.getVersion()>0 && !current.contains(d.getId()))).toList();
    }

    @PostMapping("/kb/{kb}/documents")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Task upload(@PathVariable Long kb, @RequestParam("file") MultipartFile file) {
        return Task.view(files.stage(kb, null, file).task());
    }

    @PutMapping("/kb/{kb}/documents/{id}/file")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Task replace(@PathVariable Long kb, @PathVariable Long id, @RequestParam("file") MultipartFile file) {
        return Task.view(files.stage(kb, id, file).task());
    }

    @PostMapping("/kb/{kb}/documents/{id}/reindex")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Task reindex(@PathVariable Long kb, @PathVariable Long id) {
        access.requireDocument(kb,id,true);
        return Task.view(tx.reuse(kb,id,null).task());
    }

    @GetMapping("/kb/{kb}/documents/{id}/versions")
    public List<Task> versions(@PathVariable Long kb, @PathVariable Long id) {
        access.requireDocument(kb,id,false);
        return tasks.findByDocIdAndTargetVersionIsNotNullOrderByTargetVersionDesc(id)
                .stream().map(Task::view).toList();
    }

    @PostMapping("/kb/{kb}/documents/{id}/versions/{version}/restore")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Task restore(@PathVariable Long kb, @PathVariable Long id, @PathVariable Integer version) {
        access.requireDocument(kb,id,true);
        return Task.view(tx.reuse(kb,id,version).task());
    }

    @GetMapping("/tasks/{task_id}")
    public Task task(@PathVariable("task_id") String id) {
        long key;
        try { key = Long.parseLong(id); }
        catch (NumberFormatException e) { throw BizException.notFound("任务不存在"); }
        var task = tasks.findById(key).filter(t -> t.getTargetVersion()!=null)
                .orElseThrow(() -> BizException.notFound("任务不存在"));
        var doc = docs.findById(task.getDocId()).filter(d -> !d.getIsDeleted())
                .orElseThrow(() -> BizException.notFound("文档不存在"));
        access.requireRead(doc.getKbId());
        return Task.view(task);
    }

    public record CitationText(String chunk_id, String document_id, String document_name,
                               int document_version, Integer page, String section, String content) {}

    private void checkPublished(KbDocument doc, Integer version) {
        if (doc.getVersion() == 0) throw new BizException(409, "文档尚未发布");
        if (version != null && !version.equals(doc.getVersion())) {
            throw new BizException(409, "引用版本已变更，请重新提问");
        }
    }

    @GetMapping("/kb/{kb}/documents/{id}/versions/{version}/chunks/{chunk}")
    public ResponseEntity<CitationText> citationText(@PathVariable Long kb, @PathVariable Long id,
            @PathVariable Integer version, @PathVariable Long chunk) {
        var doc = access.requireDocument(kb, id, false);
        checkPublished(doc, version);
        var rows = jdbc.query("""
                SELECT c.page_num, c.section_title, c.content, d.file_name
                FROM kb_doc_chunk c JOIN kb_document d ON d.id=c.doc_id AND d.kb_id=c.kb_id
                WHERE c.kb_id=? AND c.doc_id=? AND c.doc_version=? AND c.id=?
                  AND d.version=c.doc_version AND d.is_deleted=FALSE
                """, (rs, row) -> new CitationText(chunk.toString(), id.toString(),
                        rs.getString("file_name"), version, rs.getObject("page_num", Integer.class),
                        rs.getString("section_title"), rs.getString("content")), kb, id, version, chunk);
        if (rows.isEmpty()) throw BizException.notFound("引用片段不存在");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    @GetMapping("/kb/{kb}/documents/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long kb, @PathVariable Long id,
            @RequestParam(required = false) Integer version) {
        var doc = access.requireDocument(kb,id,false);
        checkPublished(doc, version);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(doc.getFileName(), StandardCharsets.UTF_8).build().toString())
                .body(storage.download(doc.getMinioPath()));
    }

    @DeleteMapping("/kb/{kb}/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long kb, @PathVariable Long id) {
        access.requireDocument(kb,id,true);
        tx.delete(id);
    }
}
