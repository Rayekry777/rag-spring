package com.ray.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.rag.config.SpringAiConfig;
import com.ray.rag.exception.BizException;
import com.ray.rag.service.loader.*;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.pdmodel.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.mock.env.MockEnvironment;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ModelProfilesTest {
    @TempDir Path dir;
    @Test void switchAndVision() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var json=new ObjectMapper();
        var auth=new ArrayList<String>();
        server.createContext("/v1/", exchange -> {
            auth.add(exchange.getRequestHeaders().getFirst("Authorization"));
            var body=json.readTree(exchange.getRequestBody());
            String content=body.at("/messages/0/content").asText().contains("转录") ? "ACME 780" :
                    "{\"observation\":\"表格\",\"advice\":\"核实\"}";
            var bytes=json.writeValueAsBytes(switch(body.path("model").asText()) {
                case "embed" -> Map.of("data",List.of(Map.of("index",0,"embedding",new float[1024])));
                case "local-chat" -> Map.of("id","1","created",1,"model","local-chat","choices",
                        List.of(Map.of("index",0,"finish_reason","stop","message",Map.of("role","assistant","content","local answer"))));
                default -> Map.of("choices",List.of(Map.of("message",Map.of("content",content))));
            });
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            var env=new MockEnvironment().withProperty("RAG_PROFILE_FILE",dir.resolve("model").toString())
                .withProperty("RAG_LOCAL_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort()+"/v1")
                .withProperty("RAG_LOCAL_CHAT_MODEL","local-chat").withProperty("RAG_LOCAL_EMBEDDING_MODEL","embed")
                .withProperty("RAG_LOCAL_VISION_MODEL","vl").withProperty("RAG_OCR_ENABLED","true")
                .withProperty("spring.ai.openai.chat.options.model","cloud-chat")
                .withProperty("spring.ai.openai.embedding.options.model","embed")
                .withProperty("spring.ai.openai.api-key","cloud-test-token");
            var cfg=new ModelProfiles(env,json);
            var space=cfg.space();
            cfg.select("local");
            assertNotEquals(space,cfg.space());
            assertTrue(new ModelProfiles(env,json).local());
            assertEquals(1024,cfg.embed(List.of("a")).getFirst().length);
            var cloud=mock(ChatModel.class);
            var chat=new SpringAiConfig().chatClient(cloud,cfg);
            assertEquals("local answer",chat.prompt().user("hello").call().content());
            verify(cloud,never()).call(any(org.springframework.ai.chat.prompt.Prompt.class));
            var vision=new VisionService(cfg,json);
            var out=new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(8,8,BufferedImage.TYPE_INT_RGB),"png",out);
            assertEquals("表格",vision.analyze(vision.normalize(out.toByteArray()),"question").observation());
            assertThrows(BizException.class,()->vision.normalize(new byte[0]));
            out.reset();
            try (var doc=new PDDocument()) {
                doc.addPage(new PDPage());
                doc.save(out);
            }
            var result=new PdfParser(vision).parse(new ByteArrayInputStream(out.toByteArray()),"scan.pdf");
            assertEquals("OCR",result.getPages().getFirst().getSectionTitle());
            assertEquals("ACME 780",result.getFullText());
            assertEquals(Collections.nCopies(4,"Bearer local-only"),auth);
            cfg.select("cloud");
            assertEquals(space,cfg.space());
            env.setProperty("RAG_LOCAL_BASE_URL","https://example.org/v1");
            assertThrows(BizException.class,()->cfg.select("local"));
        } finally { server.stop(0); }
    }
}
