package com.ray.rag.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.ray.rag.dto.ChatDTO;
import com.ray.rag.exception.BizException;
import com.ray.rag.service.AccountService;
import com.ray.rag.service.KnowledgeBaseService;
import com.ray.rag.vo.RagVO;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Locale;

/** 独立于持久化实体的共享浏览器协议。契约见 contracts/web-v1.json。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/web/v1")
public class WebController {
    private final AccountService accounts;
    private final KnowledgeBaseService knowledge;
    private final ChatController chat;

    public record Capabilities(String contract_version, List<String> features) {}
    public record KB(String id, String name, String permission) {}
    public record Source(String chunk_id, String document_id, String document_name, Integer document_version,
                         Integer page, String section, String excerpt, int reference, double score, String score_type) {}
    public record Answer(String answer, boolean not_found, String session_id, String message_id,
                         int latency_ms, List<Source> sources) {
        public static Answer from(RagVO result) {
            var sources = result.getSources().stream().map(s -> new Source(
                    s.getChunkId().toString(), s.getDocId().toString(), s.getDocName(), s.getDocumentVersion(),
                    s.getPageNum(), s.getSectionTitle(), s.getExcerpt(), s.getReference(), s.getScore(),
                    s.getScoreType().toLowerCase(Locale.ROOT))).toList();
            return new Answer(result.getAnswer(), result.isNotFound(), result.getSessionId(),
                    result.getMessageId().toString(), result.getLatencyMs(), sources);
        }
    }

    public static class IdReader extends com.fasterxml.jackson.databind.JsonDeserializer<String> {
        @Override
        public String deserialize(com.fasterxml.jackson.core.JsonParser parser,
                                  com.fasterxml.jackson.databind.DeserializationContext context)
                throws java.io.IOException {
            if (!parser.hasToken(com.fasterxml.jackson.core.JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(String.class, "知识库编号必须为字符串");
            }
            return parser.getText();
        }
    }

    public record Request(String question,
                          @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentUsing = IdReader.class)
                          List<String> kb_ids, String session_id, String mode) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的提问字段");
        }

        ChatDTO dto() {
            if (question == null || question.isBlank() || question.codePointCount(0, question.length()) > 4000
                    || kb_ids == null || kb_ids.isEmpty() || kb_ids.size() > 20
                    || (session_id != null && !session_id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))) {
                throw BizException.badRequest("无效的提问参数");
            }
            var dto = new ChatDTO();
            if (mode!=null) dto.setMode(com.ray.rag.service.RetrievalEngine.check(mode));
            dto.setQuestion(question.strip());
            dto.setSessionId(session_id);
            dto.setKbIds(kb_ids.stream().map(id -> {
                if (id == null || !id.matches("[1-9][0-9]{0,18}")) throw BizException.badRequest("知识库编号无效");
                try { return Long.valueOf(id); }
                catch (NumberFormatException e) { throw BizException.badRequest("知识库编号超出范围"); }
            }).toList());
            return dto;
        }
    }

    @PostMapping("/auth/login")
    public AccountService.Token login(@RequestBody AuthController.LoginRequest request) {
        return accounts.login(request.username(), request.password());
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout() { StpUtil.logout(); }

    @GetMapping("/capabilities")
    public Capabilities capabilities() {
        return new Capabilities("1.4.0", List.of("chat", "chat_stream", "citations", "citation_text", "documents", "versions", "grants", "models", "office", "ocr", "multimodal", "retrieval", "evaluations", "graph", "agentic"));
    }

    @GetMapping("/kb")
    public List<KB> list() {
        return knowledge.listAccessible().stream().map(k -> new KB(k.getId().toString(), k.getName(), k.getPermission())).toList();
    }

    @PostMapping("/chat")
    public Answer query(@RequestBody Request request) {
        return Answer.from(chat.syncChat(request.dto()));
    }

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestBody Request request, HttpServletResponse response) {
        var dto = request.dto();
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        return chat.startStream(dto.getQuestion(), dto.getKbIds(), dto.getSessionId(), dto.getMode());
    }
}
