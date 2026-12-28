package com.ray.rag.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.rag.handler.GlobalExceptionHandler;
import com.ray.rag.repository.ChatMessageRepository;
import com.ray.rag.repository.ChatSessionRepository;
import com.ray.rag.service.*;
import com.ray.rag.vo.RagVO;
import org.junit.jupiter.api.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WebContractTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ChatSessionService sessions = mock(ChatSessionService.class);
    private final EnhancedRetrieverService retriever = mock(EnhancedRetrieverService.class);
    private final PermissionService access = mock(PermissionService.class);
    private final StreamingRagService pipeline = new StreamingRagService(
            new RetrievalEngine(null,retriever,null,mock(RerankerService.class),new ConfidenceFilter(),
                    mock(ContextTrimmerService.class),null,mapper), mock(ContextTrimmerService.class),
            mock(SourceBuilder.class), sessions, mock(ChatClient.class), mapper, mock(TokenMetrics.class));
    private final ChatController chat = new ChatController(pipeline, sessions, access,
            mock(ChatSessionRepository.class), mock(ChatMessageRepository.class));
    private final WebController web = new WebController(mock(AccountService.class),
            mock(KnowledgeBaseService.class), chat);
    private MockMvc mvc;
    private JsonNode example;
    private String base;
    private JsonNode spec;

    @BeforeEach void setup() throws Exception {
        mvc = MockMvcBuilders.standaloneSetup(web).setControllerAdvice(new GlobalExceptionHandler()).build();
        example = mapper.readTree(Path.of("contracts/web-example.json").toFile());
        spec = mapper.readTree(Path.of("contracts/web-v1.json").toFile());
        base = spec.at("/servers/0/url").asText();
        var ids = List.of(9007199254740993L);
        var sid = example.at("/answer/session_id").asText();
        when(access.authorizeQuery(anyString(), eq(ids))).thenReturn(ids);
        when(sessions.getOrCreateSession(null, ids)).thenReturn(sid);
        when(sessions.saveMessage(eq(sid), anyString(), anyString(), any(), anyInt())).thenReturn(9L);
    }

    @AfterEach void shutdown() { chat.stopStreaming(); }

    @Test void preservesBrowserIdsAndCitationShape() throws Exception {
        var request = mapper.treeToValue(example.get("request"), WebController.Request.class);
        assertEquals(9007199254740993L, request.dto().getKbIds().getFirst());
        var source = RagVO.Source.builder().chunkId(9007199254740995L).docId(9007199254740996L)
                .docName("制度.pdf").documentVersion(2).pageNum(3).excerpt("十天").reference(1)
                .score(0.9).scoreType("RERANK").build();
        var result = RagVO.builder().answer("十天。[参考1]").messageId(9007199254740994L)
                .sessionId(example.at("/answer/session_id").asText()).latencyMs(7).sources(List.of(source)).build();
        assertEquals(example.get("answer"), mapper.valueToTree(WebController.Answer.from(result)));
        assertEquals(spec.at("/info/version").asText(), web.capabilities().contract_version());
    }

    @Test void rejectsInvalidScope() throws Exception {
        mvc.perform(post(base + "/chat").contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":\"q\",\"kb_ids\":[\"0\"]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isString());
        for (String invalid : List.of("{\"question\":\"q\",\"kb_ids\":[12]}",
                "{\"question\":\"q\",\"kb_ids\":[\"1\"],\"image\":\"file-id\"}")) {
            mvc.perform(post(base + "/chat").contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(sessions);
    }

    @Test void streamDoneIsAPersistedAnswerEvenOnRefusal() throws Exception {
        var pending = mvc.perform(post(base + "/chat/stream").contentType(MediaType.APPLICATION_JSON)
                .content(example.get("request").toString())).andExpect(request().asyncStarted()).andReturn();
        var raw = mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(raw.contains("event:token\ndata:{\"text\":"), raw);
        assertEquals(1, raw.lines().filter("event:done"::equals).count(), raw);
        var done = mapper.readTree(raw.split("event:done\ndata:")[1]);
        assertTrue(done.get("not_found").asBoolean());
        assertEquals("9", done.get("message_id").textValue());
        assertEquals(example.at("/answer/session_id"), done.get("session_id"));
        assertEquals(0, done.get("sources").size());
        spec.at("/components/schemas/Answer/required").forEach(k -> assertTrue(done.has(k.asText())));
    }

    @Test void evaluationHasNoSessionSideEffects() {
        assertTrue(pipeline.evaluate("q", List.of(1L), true).answer().isNotFound());
        verifyNoInteractions(sessions);
        verify(retriever).retrieveWithHyde("q", List.of(1L), 20);
    }
    @Test void bothControllersCoverThePublishedWebRoutes() {
        var routes = new java.util.TreeSet<String>();
        for (var controller : List.of(WebController.class, WebLibraryController.class, WebModelController.class, WebRetrievalController.class)) {
            for (var method : controller.getDeclaredMethods()) {
                var mapping = org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(
                        method, org.springframework.web.bind.annotation.RequestMapping.class);
                if (mapping == null) continue;
                var status = method.getAnnotation(org.springframework.web.bind.annotation.ResponseStatus.class);
                routes.add(mapping.method()[0].name() + " " + mapping.value()[0] + " "
                        + (status == null ? 200 : status.value().value()));
            }
        }
        var expected = new java.util.TreeSet<String>();
        spec.get("paths").fields().forEachRemaining(path -> path.getValue().fields().forEachRemaining(verb ->
                verb.getValue().get("responses").fieldNames().forEachRemaining(code -> {
                    if (code.startsWith("2")) expected.add(verb.getKey().toUpperCase(java.util.Locale.ROOT)
                            + " " + path.getKey() + " " + code);
                })));
        assertEquals(expected, routes);
    }
}
