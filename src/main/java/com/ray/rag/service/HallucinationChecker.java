package com.ray.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 幻觉检测器：校验模型的回答是否有事实依据（来自 context）。
 *
 * 使用 LLM 自评估（Self-Evaluation）：
 * 让另一个 LLM 调用判断答案是否忠实于给定的参考内容。
 *
 * 注意：这会增加一次额外的 LLM 调用，建议只在重要场景或抽样时使用，
 * 不建议每次查询都跑（增加延迟和成本）。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class HallucinationChecker {

    private final ChatClient chatClient;
    private final TokenMetrics tokenMetrics;
    private final ContextTrimmerService contextTrimmer;

    /**
     * 幻觉检测结果。
     */
    public record FaithfulnessResult(
            boolean isFaithful,
            Double score,           // 0.0 ~ 1.0，越高越忠实
            String reason           // 判断理由
    ) {}

    /**
     * 检测答案是否忠实于参考内容。
     *
     * @param question  用户问题
     * @param answer    模型回答
     * @param context   参考内容
     * @return 忠实性评估结果
     */
    public FaithfulnessResult check(String question, String answer, String context) {
        String prompt = """
                请判断以下【答案】是否忠实于【参考内容】（即答案中的事实是否都能在参考内容中找到依据）。
                
                【问题】：%s
                
                【参考内容】：
                %s
                
                【答案】：
                %s
                
                请回答以下内容（格式严格按照示例）：
                忠实性分数：[0-10的整数，10=完全忠实，0=完全不忠实]
                是否忠实：[是/否]
                理由：[一句话解释]
                """.formatted(question, context, answer);

        try {
            String response = chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();

            int genTokens = contextTrimmer.countTokens(response);
            tokenMetrics.recordGenerationTokens(genTokens);

            return parseResult(response);

        } catch (Exception e) {
            log.warn("[HallucinationChecker] 检测失败，本次未评判。原因类型={}", e.getClass().getSimpleName());
            return new FaithfulnessResult(false, null, "未评判");
        }
    }

    private FaithfulnessResult parseResult(String response) {
        Double score = null;
        Boolean faithful = null;
        String reason = "";
        for (String line : response.lines().map(String::strip).toList()) {
            if (line.startsWith("忠实性分数：")) {
                String value = line.substring("忠实性分数：".length()).strip();
                if (value.matches("10|[0-9]")) score = Integer.parseInt(value) / 10.0;
            } else if (line.startsWith("是否忠实：")) {
                String value = line.substring("是否忠实：".length()).strip();
                if (value.equals("是") || value.equals("否")) faithful = value.equals("是");
            } else if (line.startsWith("理由：")) {
                reason = line.substring("理由：".length()).strip();
            }
        }
        if (score == null || faithful == null) return new FaithfulnessResult(false, null, "未评判");
        return new FaithfulnessResult(faithful, score, reason);
    }
}
