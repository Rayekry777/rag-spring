package com.ray.rag.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.rag.exception.BizException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only operator-defined endpoints are selectable. Pin a snapshot on the actual worker thread. */
@Component
@Aspect
public class ModelProfiles {
    private final Environment env;
    private final ObjectMapper json;
    private final Path file;
    private final ThreadLocal<String> pinned = new ThreadLocal<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .proxy(HttpClient.Builder.NO_PROXY).build();

    public ModelProfiles(Environment env, ObjectMapper json) {
        this.env = env;
        this.json = json;
        file = Path.of(env.getProperty("RAG_PROFILE_FILE", ".rag-model-profile")).toAbsolutePath();
    }

    @Around("execution(public * com.ray.rag.controller.WebRetrievalController.*(..)) || " +
            "execution(public * com.ray.rag.service.StreamingRagService.*(..)) || " +
            "execution(public * com.ray.rag.service.IndexService.run*(..))")
    public Object pin(ProceedingJoinPoint call) throws Throwable {
        if (pinned.get() != null) return call.proceed();
        pinned.set(active());
        try { return call.proceed(); }
        finally { pinned.remove(); }
    }

    public String active() {
        if (pinned.get() != null) return pinned.get();
        String name;
        try { name = Files.readString(file).strip(); }
        catch (NoSuchFileException e) { name = env.getProperty("RAG_MODEL_PROFILE", "cloud"); }
        catch (java.io.IOException e) { throw new BizException(503,"无法读取模型配置"); }
        if (!List.of("local","cloud").contains(name)) throw new BizException(503,"模型配置无效");
        return name;
    }

    public record View(String profile,String chat,String embedding,String vision,boolean configured,boolean ocr,String ocr_engine) {}

    String value(String key) { return env.getProperty(key,"").strip(); }

    public String url(boolean local) {
        return local ? value("RAG_LOCAL_BASE_URL").replaceAll("/+$","")
                : value("spring.ai.openai.base-url") + "/v1";
    }

    public String key(boolean local) {
        String secret = value(local ? "RAG_LOCAL_API_KEY" : "spring.ai.openai.api-key");
        return local && secret.isBlank() ? "local-only" : secret;
    }

    private boolean internal() {
        try {
            URI uri = URI.create(url(true));
            if (!List.of("http","https").contains(uri.getScheme()) || uri.getUserInfo()!=null ||
                    uri.getQuery()!=null || uri.getFragment()!=null || !uri.getPath().endsWith("/v1")) return false;
            String host = uri.getHost();
            if ("localhost".equals(host) || "[::1]".equals(host)) return true;
            if (host == null || !host.matches("[0-9]+(\\.[0-9]+){3}")) return false;
            var ip = java.net.InetAddress.getByName(host);
            return ip.isLoopbackAddress() || ip.isSiteLocalAddress();
        } catch (Exception e) { return false; }
    }

    public View view(String name) {
        boolean local = "local".equals(name);
        String chat = value(local ? "RAG_LOCAL_CHAT_MODEL":"spring.ai.openai.chat.options.model");
        String embed = value(local ? "RAG_LOCAL_EMBEDDING_MODEL":"spring.ai.openai.embedding.options.model");
        String vision = value(local ? "RAG_LOCAL_VISION_MODEL":"RAG_VISION_MODEL");
        boolean ready = !chat.isEmpty() && !embed.isEmpty() && (local ? internal() :
                !List.of("","unconfigured","REPLACE_ME").contains(key(false)));
        String engine = "off";
        if (env.getProperty("RAG_OCR_ENABLED",Boolean.class,false)) {
            if (ocrPort()!=0) engine = "rapidocr";
            else if (ready && !vision.isEmpty()) engine = "vision";
        }
        return new View(name,chat,embed,vision,ready,!"off".equals(engine),engine);
    }

    int ocrPort() { return env.getProperty("RAG_OCR_PORT",Integer.class,0); }

    String offlineOcr(byte[] bytes) {
        try {
            var req = HttpRequest.newBuilder(URI.create("http://"+env.getProperty("RAG_OCR_HOST","127.0.0.1")+":"+ocrPort()+"/ocr"))
                    .timeout(Duration.ofSeconds(60)).header("Content-Type","application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
            var result = http.send(req,HttpResponse.BodyHandlers.ofString(UTF_8));
            if (result.statusCode()==200) return result.body().strip();
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (java.io.IOException ignored) { }
        throw new BizException(502,"本机 OCR 服务不可用");
    }

    public void select(String name) {
        if (!"local".equals(name) && !"cloud".equals(name)) throw BizException.badRequest("无效模型配置");
        if (!view(name).configured()) throw new BizException(409,"请先在服务端配置模型");
        try {
            var tmp = Files.createTempFile(file.getParent(),".rag-model-profile-",".tmp");
            try {
                Files.writeString(tmp,name);
                Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
        } catch (java.io.IOException e) { throw new BizException(503,"无法保存模型配置"); }
    }

    public boolean local() { return "local".equals(active()); }

    public String space() {
        String name = active();
        String base = "local".equals(name) ? url(true) : value("spring.ai.openai.embedding.base-url")+"/v1";
        String identity = name+"\n"+base+"\n"+view(name).embedding()+"\n1024";
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public JsonNode post(String path, Object body) {
        boolean local = local();
        if (!view(active()).configured()) throw new BizException(503,"模型配置无效");
        try {
            var req = HttpRequest.newBuilder(URI.create(url(local)+path)).timeout(Duration.ofSeconds(60))
                    .header("Content-Type","application/json").header("Authorization","Bearer "+key(local))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
            var response = http.send(req,HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode()==200) return json.readTree(response.body());
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        catch (java.io.IOException ignored) { /* redact upstream messages */ }
        throw new BizException(502,"模型服务调用失败");
    }

    List<float[]> embed(List<String> batch) {
        var items = post("/embeddings",Map.of("model",view("local").embedding(),"input",batch)).path("data");
        var vectors = new float[batch.size()][];
        if (items.size()!=batch.size()) throw new IllegalArgumentException("batch");
        for (var row: items) {
            int i = row.path("index").asInt(-1);
            var vector = row.path("embedding");
            if (i<0 || i>=batch.size() || vectors[i]!=null || vector.size()!=1024)
                throw new IllegalArgumentException("embedding shape");
            vectors[i] = new float[1024];
            for (int k=0;k<1024;k++) {
                float v = (float) vector.path(k).asDouble(Double.NaN);
                if (!Float.isFinite(v)) throw new IllegalArgumentException("embedding");
                vectors[i][k] = v;
            }
        }
        return Arrays.asList(vectors);
    }
}
