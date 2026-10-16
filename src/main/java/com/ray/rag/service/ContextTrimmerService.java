package com.ray.rag.service;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.IntArrayList;
import com.ray.rag.entity.DocChunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 上下文裁剪服务。
 *
 * 职责：
 * 1. 用 jtokkit（cl100k_base 编码）精确统计文本 Token 数，估算模型输入长度；
 * 2. 按 rag.context.max-tokens 预算，对召回的 Chunk 列表做贪心裁剪，
 *    优先保留排在前面（相关性更高）的 Chunk，超出预算的 Chunk 直接丢弃；
 * 3. 裁剪后拼成最终传给大模型的上下文文本，避免撑爆模型上下文窗口。
 */
@Slf4j
@Service
public class ContextTrimmerService {

    /**
     * jtokkit 编码注册表。默认用 CL100K_BASE：
     * GPT-4 / DeepSeek / Qwen 等主流大模型均采用同源 BPE 词表，计数误差可接受。
     */
    private final Encoding encoding;

    /**
     * 传给模型的上下文最大 Token 预算，来自 application.yml 的 rag.context.max-tokens。
     */
    private final int maxContextTokens;

    public ContextTrimmerService(
            @Value("${rag.context.max-tokens:3000}") int maxContextTokens) {
        EncodingRegistry registry = Encodings.newDefaultEncodingRegistry();
        this.encoding = registry.getEncoding(EncodingType.CL100K_BASE);
        this.maxContextTokens = maxContextTokens;
        log.info("[ContextTrimmer] 初始化完成，上下文预算={} tokens", maxContextTokens);
    }

    /**
     * 精确统计文本的 Token 数。
     *
     * @param text 待统计文本，null 视为 0
     * @return Token 数量
     */
    public int countTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return encoding.countTokens(text);
    }

    /**
     * 按默认预算（rag.context.max-tokens）裁剪 Chunk 列表，拼成最终上下文。
     *
     * 贪心策略：按传入顺序（已按相关度排序）逐个累加 Chunk，
     * 累加后总 Token 不超预算就保留，超了就丢弃后续所有 Chunk。
     * 这样保证高相关性的内容不被截断。
     *
     * @param chunks 召回的 Chunk 列表（已按相关度从高到低排序）
     * @return 裁剪后拼接好的上下文文本
     */
    public String trimContext(List<DocChunk> chunks) {
        return trimContext(chunks, maxContextTokens);
    }

    /**
     * 按指定 Token 预算裁剪 Chunk 列表，拼成最终上下文。
     *
     * @param chunks    召回的 Chunk 列表
     * @param maxTokens 上下文 Token 预算上限
     * @return 裁剪后拼接好的上下文文本
     */
    public String trimContext(List<DocChunk> chunks, int maxTokens) {
        if (chunks == null || chunks.isEmpty()) {
            return "";
        }

        List<DocChunk> kept = new ArrayList<>();
        int usedTokens = 0;
        int dropped = 0;

        for (int i = 0; i < chunks.size(); i++) {
            DocChunk chunk = chunks.get(i);
            String content = chunk.getContent() == null ? "" : chunk.getContent();
            // 估算这个 chunk 拼上去需要的 token（含序号、标题、换行等格式开销）
            int chunkTokens = estimateChunkTokens(i + 1, chunk.getSectionTitle(), content);

            if (usedTokens + chunkTokens > maxTokens) {
                dropped = chunks.size() - i;
                log.debug("[ContextTrimmer] 达到预算上限，丢弃后续 {} 个 Chunk（已用 {} / 预算 {} tokens）",
                        dropped, usedTokens, maxTokens);
                break;
            }

            kept.add(chunk);
            usedTokens += chunkTokens;
        }

        log.debug("[ContextTrimmer] 裁剪完成：保留 {}/{} 个 Chunk，共 {} tokens（预算 {}）",
                kept.size(), chunks.size(), usedTokens, maxTokens);

        return buildContextText(kept);
    }

    /**
     * 裁剪单段长文本到指定 Token 数。
     * 用于对单个超长 Chunk 或模型输出做硬截断。
     *
     * @param text      原始文本
     * @param maxTokens 最大 Token 数
     * @return 截断后的文本
     */
    public String truncateText(String text, int maxTokens) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        IntArrayList allTokens = encoding.encode(text);
        if (allTokens.size() <= maxTokens) {
            return text;
        }
        // jtokkit 的 IntArrayList 没有 subList，手动截取前 maxTokens 个 token 再 decode
        IntArrayList truncated = new IntArrayList(maxTokens);
        for (int i = 0; i < maxTokens; i++) {
            truncated.add(allTokens.get(i));
        }
        return encoding.decode(truncated);
    }

    /**
     * 估算一个 Chunk 拼入上下文后的 Token 开销（含格式前缀）。
     */
    private int estimateChunkTokens(int index, String sectionTitle, String content) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("[参考%d]", index));
        if (sectionTitle != null && !sectionTitle.isBlank()) {
            sb.append(" ").append(sectionTitle);
        }
        sb.append("\n").append(content).append("\n\n");
        return countTokens(sb.toString());
    }

    /**
     * 把保留的 Chunk 拼成和 RagQueryServiceV3 一致格式的上下文文本。
     */
    private String buildContextText(List<DocChunk> chunks) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            DocChunk chunk = chunks.get(i);
            sb.append(String.format("[参考%d]", i + 1));
            if (chunk.getSectionTitle() != null && !chunk.getSectionTitle().isBlank()) {
                sb.append(" ").append(chunk.getSectionTitle());
            }
            sb.append("\n").append(chunk.getContent()).append("\n\n");
        }
        return sb.toString().strip();
    }
}
