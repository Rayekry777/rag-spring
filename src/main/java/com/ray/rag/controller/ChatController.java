package com.ray.rag.controller;


import com.ray.rag.common.ApiResponse;
import com.ray.rag.dto.ChatDTO;
import com.ray.rag.entity.ChatMessage;
import com.ray.rag.entity.ChatSession;
import com.ray.rag.repository.ChatMessageRepository;
import com.ray.rag.repository.ChatSessionRepository;
import com.ray.rag.security.UserContext;
import com.ray.rag.service.ChatSessionService;
import com.ray.rag.service.PermissionService;
import com.ray.rag.service.StreamingRagService;
import com.ray.rag.vo.RagVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.*;

@RestController
@RequestMapping("/api/v1/chat")
@RequiredArgsConstructor
@Slf4j
public class ChatController {

    private final StreamingRagService streamingRagService;
    private final ChatSessionService sessionService;
    private final PermissionService permissionService;
    private final ChatSessionRepository sessionRepository;
    private final ChatMessageRepository messageRepository;

    private final ExecutorService sseExecutor = new ThreadPoolExecutor(
            0, 100, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            Thread.ofPlatform().daemon().name("rag-sse-", 0).factory(),
            new ThreadPoolExecutor.AbortPolicy());

    @jakarta.annotation.PreDestroy
    void stopStreaming() { sseExecutor.shutdownNow(); }

    SseEmitter startStream(String question, List<Long> kbIds, String sessionId, String mode) {
        // 校验权限
        List<Long> scope = permissionService.authorizeQuery(question, kbIds);

        // 创建或获取会话
        String sid = sessionService.getOrCreateSession(sessionId, scope);

        SseEmitter emitter = new SseEmitter(60_000L);  // 60秒超时

        // 捕获当前 HTTP 线程的用户上下文，传递给 SSE 线程
        Long currentUserId = UserContext.getUserId();
        String currentDeptId = UserContext.getDepartmentId();
        String currentRole = UserContext.getRole();

        Runnable send = () -> {
            UserContext.set(currentUserId, currentDeptId, currentRole);
            try {
                streamingRagService.streamQuery(question, scope, sid, emitter, WebController.Answer::from, mode);
            } catch (Exception e) {
                log.error("[Chat] SSE 执行异常：{}", e.getClass().getSimpleName());
                try {
                    emitter.send(SseEmitter.event()
                            .name("error")
                            .data("{\"message\":\"系统内部错误，请稍后重试\"}"));
                    emitter.complete();
                } catch (IOException ignored) {}
            } finally {
                UserContext.clear();
            }
        };
        try {
            var future = sseExecutor.submit(send);
            emitter.onTimeout(() -> future.cancel(true));
            emitter.onError(error -> future.cancel(true));
        } catch (RejectedExecutionException e) {
            throw new com.ray.rag.exception.BizException(429, "流式请求过多，请稍后重试");
        }
        return emitter;
    }

    /**
     * 同步问答接口（测试用）。
     */
    @PostMapping
    public RagVO syncChat(@RequestBody ChatDTO request) {
        var scope = permissionService.authorizeQuery(request.getQuestion(), request.getKbIds());
        String sid = sessionService.getOrCreateSession(request.getSessionId(), scope);
        return streamingRagService.syncQuery(request.getQuestion(), scope, sid,request.getMode());
    }

    /** 获取当前用户的会话列表（按最近活跃时间倒序） */
    @GetMapping("/sessions")
    public ApiResponse<List<ChatSession>> listSessions() {
        List<ChatSession> sessions = sessionRepository
                .findByUserIdAndIsDeletedFalseOrderByLastActiveAtDesc(UserContext.getUserId());
        return ApiResponse.ok(sessions.stream().filter(sessionService::visible).toList());
    }

    /** 获取指定会话的消息列表 */
    @GetMapping("/sessions/{sessionId}/messages")
    public ApiResponse<List<ChatMessage>> getMessages(@PathVariable String sessionId) {
        sessionService.requireOwned(sessionId);
        return ApiResponse.ok(
                messageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId));
    }
}