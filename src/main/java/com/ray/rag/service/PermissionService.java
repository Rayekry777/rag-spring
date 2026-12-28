package com.ray.rag.service;

import com.ray.rag.entity.KbDocument;
import com.ray.rag.exception.BizException;
import com.ray.rag.repository.KbDocumentRepository;
import com.ray.rag.repository.KbPermissionRepository;
import com.ray.rag.repository.KnowledgeBaseRepository;
import com.ray.rag.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 统一执行主体、知识库、文档归属检查。未建立身份的线程不得读取公开资料。 */
@Service
@RequiredArgsConstructor
public class PermissionService {
    private static final List<String> READ = List.of("READ", "WRITE", "ADMIN");
    private static final List<String> WRITE = List.of("WRITE", "ADMIN");
    private final KbPermissionRepository permissionRepository;
    private final KnowledgeBaseRepository kbRepository;
    private final KbDocumentRepository documents;

    /** 拒绝空查询与部分授权的多库查询，消除重复库对排名的影响。 */
    public List<Long> authorizeQuery(String question, List<Long> ids) {
        if (question == null || question.isBlank() || question.codePointCount(0, question.length()) > 4000) {
            throw BizException.badRequest("问题须为 1 至 4000 个字符");
        }
        return requireAll(ids);
    }

    /** 返回已授权且排序去重后的知识库集合。 */
    public List<Long> requireAll(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 20
                || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw BizException.badRequest("请选择 1 至 20 个有效知识库");
        }
        var scope = ids.stream().distinct().sorted().toList();
        scope.forEach(this::requireRead);
        return scope;
    }

    /** 校验读权限，允许登录用户查看公开库。 */
    public void requireRead(Long kbId) { require(kbId, READ); }

    /** 校验写权限，公开可读不代表可写。 */
    public void requireWrite(Long kbId) { require(kbId, WRITE); }

    /** 评测管理要求知识库管理员或系统管理员。 */
    public void requireAdmin(Long kbId) { require(kbId, List.of("ADMIN")); }

    /** 资源必须属于路径指定的授权库，软删除后不可访问。 */
    public KbDocument requireDocument(Long kbId, Long docId, boolean write) {
        if (write) requireWrite(kbId);
        else requireRead(kbId);
        return documents.findById(docId)
                .filter(d -> kbId.equals(d.getKbId()) && Boolean.FALSE.equals(d.getIsDeleted()))
                .orElseThrow(() -> BizException.notFound("文档不存在"));
    }

    private void require(Long kbId, List<String> allowed) {
        Long userId = UserContext.getUserId();
        if (userId == null) throw new BizException(401, "请先登录");
        var kb = kbRepository.findById(kbId)
                .filter(item -> Boolean.FALSE.equals(item.getIsDeleted()))
                .orElseThrow(() -> BizException.notFound("知识库不存在"));
        if (userId.equals(kb.getCreatedBy()) || UserContext.isAdmin() || (allowed.contains("READ") && Boolean.TRUE.equals(kb.getIsPublic()))) return;
        String dept = UserContext.getDepartmentId();
        if (grant(kbId, "USER", userId.toString(), allowed)
                || (dept != null && !dept.isBlank() && grant(kbId, "DEPARTMENT", dept, allowed))) return;
        throw BizException.forbidden("无权操作该知识库");
    }

    private boolean grant(Long kbId, String type, String subject, List<String> allowed) {
        return permissionRepository.existsByKbIdAndSubjectTypeAndSubjectIdAndPermissionIn(
                kbId, type, subject, allowed);
    }
}
