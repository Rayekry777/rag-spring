package com.ray.rag.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.rag.service.EnhancedRetrieverService;
import com.ray.rag.service.EmbeddingService;
import com.ray.rag.service.IndexService;
import com.ray.rag.service.MinioStorageService;
import com.ray.rag.repository.IndexTaskRepository;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.http.HttpMethod;
import java.util.ArrayList;
import java.util.List;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 真实验证 VM 的登录、会话、授权、拒答、注销。测试主体及消息均在事务内回滚。 */
@EnabledIfEnvironmentVariable(named = "RAG_JAVA_VM_TEST", matches = "1")
@SpringBootTest(properties = {"rag.worker.enabled=false", "spring.sql.init.mode=never",
        "spring.ai.openai.base-url=http://127.0.0.1:1",
        "spring.ai.openai.embedding.base-url=http://127.0.0.1:1",
        "reranker.endpoint=http://127.0.0.1:1"})
@AutoConfigureMockMvc
@ActiveProfiles("vm")
@Transactional
class VmWebIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @MockitoBean com.ray.rag.service.VisionService vision;
    @MockitoBean(answers = org.mockito.Answers.RETURNS_DEEP_STUBS)
    org.springframework.ai.chat.client.ChatClient chatClient;
    @MockitoBean EnhancedRetrieverService retrieval;
    @MockitoBean EmbeddingService embeddings;
    @Autowired IndexService worker;
    @Autowired MinioStorageService storage;
    @Autowired IndexTaskRepository tasks;
    @Autowired jakarta.persistence.EntityManager entityManager;

    @Test void authenticatedWebTurn() throws Exception {
        assertEquals("rag_java_web_dev", jdbc.queryForObject("SELECT current_database()", String.class));
        var name = "test-" + UUID.randomUUID();
        var password = UUID.randomUUID().toString();
        long uid = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
        var hash = PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(password);
        jdbc.update("INSERT INTO kb_account(id, username, password_hash, department_id, role, enabled) " +
                "VALUES (?,?,?,'TEST','MEMBER',true)", uid, name, hash);
        var kb = jdbc.queryForObject("INSERT INTO kb_knowledge_base(name, department_id, is_public, created_by) " +
                "VALUES (?, 'TEST', true, ?) RETURNING id", Long.class, name, uid);
        var prefix = "/api/web/v1";
        mvc.perform(get(prefix + "/kb")).andExpect(status().isUnauthorized());
        var login = mvc.perform(post(prefix + "/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(Map.of("username", name, "password", password))))
                .andExpect(status().isOk()).andReturn();
        var header = "Bearer " + mapper.readTree(login.getResponse().getContentAsByteArray()).get("access_token").asText();
        try {
            mvc.perform(get(prefix + "/kb").header("Authorization", header))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.hasItem(kb.toString())));
            mvc.perform(get(prefix+"/models").header("Authorization",header))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.can_switch").value(false))
                    .andExpect(jsonPath("$.profiles[0].api_key").doesNotExist());
            mvc.perform(put(prefix+"/models").header("Authorization",header).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"profile\":\"local\"}")).andExpect(status().isForbidden());
            when(vision.decode("sample")).thenReturn("normalized");
            when(vision.analyze("normalized","Q")).thenReturn(new com.ray.rag.service.VisionService.Analysis("图中有表格","请核实"));
            mvc.perform(post(prefix+"/chat/image").header("Authorization",header).contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(Map.of("image_base64","sample",
                            "chat",Map.of("question","Q","kb_ids",List.of(kb.toString()))))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.result.not_found").value(true))
                    .andExpect(jsonPath("$.result.sources").isEmpty()).andExpect(jsonPath("$.observation").value("图中有表格"))
                    .andExpect(jsonPath("$.advice").value("请核实"));
            exerciseLifecycle(prefix,header);
            mvc.perform(post(prefix + "/chat").header("Authorization", header)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"question\":\"Q\",\"kb_ids\":[\"" + kb + "\"]}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.not_found").value(true))
                    .andExpect(jsonPath("$.message_id").isString());
        } finally {
            mvc.perform(post(prefix + "/auth/logout").header("Authorization", header))
                    .andExpect(status().isNoContent());
        }
        mvc.perform(get(prefix + "/kb").header("Authorization", header)).andExpect(status().isUnauthorized());
    }

    private void exerciseLifecycle(String prefix, String header) throws Exception {
        var input = mvc.perform(post(prefix+"/kb").header("Authorization", header)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"QA\"}"))
                .andExpect(status().isCreated()).andReturn();
        var kb = mapper.readTree(input.getResponse().getContentAsByteArray()).get("id").asText();
        entityManager.flush();
        var path = prefix+"/kb/"+kb;
        var grant = mvc.perform(put(path+"/grants").header("Authorization",header)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject_type\":\"DEPARTMENT\",\"subject_id\":\"QA\",\"permission\":\"WRITE\"}"))
                .andExpect(status().isOk()).andReturn();
        var grantId = mapper.readTree(grant.getResponse().getContentAsByteArray()).get("id").asText();
        mvc.perform(delete(path+"/grants/"+grantId).header("Authorization",header))
                .andExpect(status().isNoContent());
        var keys = new ArrayList<String>();
        try {
            when(embeddings.embedBatch(anyList())).thenAnswer(invocation -> {
                List<String> texts = invocation.getArgument(0);
                return texts.stream().map(text -> {
                    var vector = new float[1024];
                    vector[0] = 1f;
                    return vector;
                }).toList();
            });
            var first = mvc.perform(multipart(path+"/documents")
                    .file(new MockMultipartFile("file","original.txt","text/plain","Original policy".getBytes()))
                    .header("Authorization",header)).andExpect(status().isAccepted()).andReturn();
            var task = mapper.readTree(first.getResponse().getContentAsByteArray());
            long id = task.get("id").asLong();
            var root = path+"/documents/"+task.get("document_id").asText();
            keys.add(tasks.findById(id).orElseThrow().getObjectKey());
            mvc.perform(get(root+"/download").header("Authorization",header)).andExpect(status().isConflict());
            assertTrue(worker.run(id));
            entityManager.flush();
            entityManager.clear();
            assertFalse(worker.run(id));
            mvc.perform(get(path+"/documents").header("Authorization",header))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].needs_reindex").value(false));
            var chunkId = jdbc.queryForObject(
                    "SELECT min(id) FROM kb_doc_chunk WHERE doc_id=?", Long.class, task.get("document_id").asLong());
            String citation = root + "/versions/1/chunks/" + chunkId;
            mvc.perform(get(citation).header("Authorization", header))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.document_version").value(1))
                    .andExpect(jsonPath("$.content").isNotEmpty())
                    .andExpect(jsonPath("$.chunk_id").value(chunkId.toString()));
            mvc.perform(get(root + "/versions/1/chunks/9223372036854775807").header("Authorization", header))
                    .andExpect(status().isNotFound());
            mvc.perform(get(root + "/download?version=2").header("Authorization", header))
                    .andExpect(status().isConflict());
            mvc.perform(get(root + "/versions/2/chunks/" + chunkId).header("Authorization", header))
                    .andExpect(status().isConflict());
            jdbc.update("UPDATE kb_doc_chunk SET embedding_space='test-other' WHERE doc_id=?",task.get("document_id").asLong());
            mvc.perform(get(path+"/documents").header("Authorization",header))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].needs_reindex").value(true));
            mvc.perform(get(prefix+"/tasks/"+id).header("Authorization",header))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
            var replacement = mvc.perform(multipart(HttpMethod.PUT,root+"/file")
                    .file(new MockMultipartFile("file","revised.txt","text/plain","Updated policy".getBytes()))
                    .header("Authorization",header)).andExpect(status().isAccepted()).andReturn();
            long second = mapper.readTree(replacement.getResponse().getContentAsByteArray()).get("id").asLong();
            keys.add(tasks.findById(second).orElseThrow().getObjectKey());
            mvc.perform(get(root+"/download").header("Authorization",header))
                    .andExpect(content().string("Original policy"));
            entityManager.flush();
            entityManager.clear();
            jdbc.update("UPDATE kb_index_task SET status='RUNNING',attempts=1,lease_until=LOCALTIMESTAMP-interval '1 minute' WHERE id=?",second);
            assertTrue(worker.run(second));
            entityManager.flush();
            entityManager.clear();
            mvc.perform(get(root+"/download").header("Authorization",header))
                    .andExpect(content().string("Updated policy"));
            var obsolete = mvc.perform(post(root+"/reindex").header("Authorization",header))
                    .andExpect(status().isAccepted()).andReturn();
            entityManager.flush();
            entityManager.clear();
            var restored = mvc.perform(post(root+"/versions/1/restore").header("Authorization",header))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.target_version").value(4)).andReturn();
            entityManager.flush();
            entityManager.clear();
            assertFalse(worker.run(mapper.readTree(obsolete.getResponse().getContentAsByteArray()).get("id").asLong()));
            assertTrue(worker.run(mapper.readTree(restored.getResponse().getContentAsByteArray()).get("id").asLong()));
            mvc.perform(get(root+"/versions").header("Authorization",header))
                    .andExpect(jsonPath("$[0].status").value("DONE"))
                    .andExpect(jsonPath("$[1].status").value("CANCELLED"));
            mvc.perform(get(root+"/download").header("Authorization",header))
                    .andExpect(content().string("Original policy"));
            mvc.perform(delete(root).header("Authorization",header)).andExpect(status().isNoContent());
            mvc.perform(get(root+"/download").header("Authorization",header)).andExpect(status().isNotFound());
            List<String> published=new ArrayList<>();
            for (String line:List.of("北辰项目属于技术中心。","技术中心负责人是林青。")) {
                var file=mvc.perform(multipart(path+"/documents")
                        .file(new MockMultipartFile("file","edge"+published.size()+".txt","text/plain",
                                line.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .header("Authorization",header)).andExpect(status().isAccepted()).andReturn();
                var info=mapper.readTree(file.getResponse().getContentAsByteArray());
                long job=info.get("id").asLong();
                keys.add(tasks.findById(job).orElseThrow().getObjectKey());
                assertTrue(worker.run(job));
                entityManager.flush();
                entityManager.clear();
                published.add(info.get("document_id").asText());
            }
            var unrelated=new float[1024];
            unrelated[1]=1;
            when(embeddings.embed(anyString())).thenReturn(unrelated);
            String q="北辰项目的主管是谁";
            mvc.perform(post(path+"/retrieval").header("Authorization",header)
                    .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Map.of("question",q,"mode","graph"))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.edges[1].hop").value(2))
                    .andExpect(jsonPath("$.hits[1].document_id").value(published.getLast()));
            when(chatClient.prompt().system(anyString()).user(anyString()).call().content())
                    .thenReturn("{\"tool\":\"graph\"}","{\"tool\":\"search\",\"query\":\"技术中心\"}","{\"tool\":\"delete\"}");
            for (String action:List.of("agent_graph","agent_search","agent_fallback")) {
                mvc.perform(post(path+"/retrieval").header("Authorization",header)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(Map.of("question",q,"mode","agentic"))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.steps").value(org.hamcrest.Matchers.hasItem(action)))
                        .andExpect(jsonPath("$.hits.length()").value(action.equals("agent_fallback")?1:2));
            }
            mvc.perform(post(path+"/evaluations").header("Authorization",header)
                    .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Map.of(
                            "cases",List.of(Map.of("question",q,"expected_document_ids",published),
                                    Map.of("question","外星探测","expected_document_ids",List.of())),
                            "modes",List.of("vector","hybrid","graph")))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].metrics.hit_at_5").value(0.0))
                    .andExpect(jsonPath("$[1].metrics.recall_at_5").value(0.5))
                    .andExpect(jsonPath("$[2].metrics.recall_at_5").value(1.0))
                    .andExpect(jsonPath("$[2].metrics.empty_correct").value(1.0));
            mvc.perform(delete(path+"/documents/"+published.getLast()).header("Authorization",header))
                    .andExpect(status().isNoContent());
            entityManager.flush();
            mvc.perform(post(path+"/retrieval").header("Authorization",header)
                    .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(Map.of("question",q,"mode","graph"))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.edges.length()").value(1));
        } finally {
            keys.forEach(storage::delete);
        }
    }
}
