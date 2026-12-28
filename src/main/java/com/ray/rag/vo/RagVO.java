package com.ray.rag.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagVO {

    private String sessionId;
    private Long messageId;
    private String answer;
    private List<Source> sources;
    private int latencyMs;
    private boolean notFound;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Source {
        private Integer reference;
        private Integer documentVersion;
        private String scoreType;
        private Long chunkId;
        private Long docId;
        private String docName;      // 文档名，来自 kb_document.file_name
        private Integer pageNum;
        private String sectionTitle;
        private String excerpt;        // 相关段落摘要（前200字）
        private double score;          // 相关性分数
    }

    public static RagVO notFound() {
        return RagVO.builder()
                .answer("在知识库中未找到与该问题相关的内容。建议您：\n" +
                        "1. 确认问题是否属于该知识库的覆盖范围\n" +
                        "2. 尝试更换关键词提问\n" +
                        "3. 联系相关部门获取准确信息")
                .sources(List.of())
                .notFound(true)
                .build();
    }
}