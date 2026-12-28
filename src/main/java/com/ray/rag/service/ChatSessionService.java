package com.ray.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.ray.rag.entity.ChatMessage;
import com.ray.rag.exception.BizException;
import com.ray.rag.entity.ChatSession;
import com.ray.rag.repository.ChatMessageRepository;
import com.ray.rag.repository.ChatSessionRepository;
import com.ray.rag.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** 按当前登录主体和创建时的知识库集合管理私有会话。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ChatSessionService {

    private final ChatSessionRepository sessionRepository;
    private final ChatMessageRepository messageRepository;
    private final ObjectMapper objectMapper;
    private final PermissionService permissions;
    private final AccountService accounts;

    /** 长请求不能沿用已失效的身份快照。 */
    public void recheck(String sessionId) {
        if (UserContext.getUserId() == null) throw new BizException(401, "登录已失效");
        var actor = accounts.requireEnabled(UserContext.getUserId());
        if (!java.util.Objects.equals(actor.department(), UserContext.getDepartmentId())
                || !java.util.Objects.equals(actor.role(), UserContext.getRole())) {
            throw new BizException(401, "账户权限已变更，请重新登录");
        }
        requireOwned(sessionId);
    }

    /** 读取历史、反馈和续聊前都必须再次校验属主及全部知识库。 */
    public List<Long> requireOwned(String sessionId) {
        var session = sessionRepository.findById(sessionId)
                .filter(row -> Boolean.FALSE.equals(row.getIsDeleted()))
                .orElseThrow(() -> BizException.notFound("会话不存在"));
        if (UserContext.getUserId() == null || !UserContext.getUserId().equals(session.getUserId())) {
            throw BizException.forbidden("无权访问该会话");
        }
        try {
            var ids = objectMapper.readValue(session.getKbIds(), Long[].class);
            return permissions.requireAll(java.util.Arrays.asList(ids));
        } catch (com.fasterxml.jackson.core.JsonProcessingException | NullPointerException e) {
            throw BizException.forbidden("无法验证会话范围");
        }
    }

    /** 不泄露撤权后保存在会话标题中的问题。 */
    public boolean visible(ChatSession row) {
        try {
            requireOwned(row.getId());
            return true;
        } catch (BizException e) {
            return false;
        }
    }


    /** 最多保留的历史轮数（超出后截断旧消息） */
    private static final int MAX_HISTORY_ROUNDS = 5;

    /**
     * 获取已有会话，或创建新会话。
     */
    @Transactional
    public String getOrCreateSession(String sessionId, List<Long> kbIds) {
        if (sessionId != null && !sessionId.isBlank()) {
            if (!requireOwned(sessionId).equals(kbIds)) {
                throw new BizException(409, "已有会话不能改变知识库范围");
            }
            return sessionId;
        }

        // 创建新会话
        ChatSession session = new ChatSession();
        session.setId(UUID.randomUUID().toString());
        session.setUserId(UserContext.getUserId());
        session.setKbIds(kbIds.toString());
        session.setMessageCount(0);
        sessionRepository.save(session);

        log.info("[ChatSession] 新建会话：sessionId={}，userId={}",
                session.getId(), UserContext.getUserId());
        return session.getId();
    }

    /**
     * 保存一轮对话（用户问题 + 助手回答）。
     */
    @Transactional
    public Long saveMessage(String sessionId, String question, String answer,
                             String sourcesJson, int latencyMs) {
        recheck(sessionId);
        // 保存用户消息
        ChatMessage userMsg = new ChatMessage();
        userMsg.setSessionId(sessionId);
        userMsg.setRole("USER");
        userMsg.setContent(question);
        messageRepository.save(userMsg);

        // 保存助手回答
        ChatMessage assistantMsg = new ChatMessage();
        assistantMsg.setSessionId(sessionId);
        assistantMsg.setRole("ASSISTANT");
        assistantMsg.setContent(answer);
        assistantMsg.setSources(sourcesJson);
        assistantMsg.setLatencyMs(latencyMs);
        messageRepository.save(assistantMsg);

        // 更新会话消息数和活跃时间
        sessionRepository.findById(sessionId).ifPresent(s -> {
            s.setMessageCount(s.getMessageCount() + 2);
            s.setLastActiveAt(LocalDateTime.now());
            if (s.getTitle() == null && question.length() > 0) {
                s.setTitle(question.substring(0, question.offsetByCodePoints(0, Math.min(50, question.codePointCount(0, question.length())))));
            }
            sessionRepository.save(s);
        });
        return assistantMsg.getId();
    }

    /**
     * 获取会话历史（用于多轮对话上下文）。
     * 最近 MAX_HISTORY_ROUNDS 轮，不含当前问题。
     */
    public List<ChatMessage> getHistory(String sessionId) {
        requireOwned(sessionId);
        List<ChatMessage> all = messageRepository
                .findBySessionIdOrderByCreatedAtAsc(sessionId);

        // 取最近的 N 轮（N * 2 条消息：用户 + 助手）
        int maxMessages = MAX_HISTORY_ROUNDS * 2;
        if (all.size() > maxMessages) {
            all = all.subList(all.size() - maxMessages, all.size());
        }
        return all;
    }
}