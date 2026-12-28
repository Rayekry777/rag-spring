package com.ray.rag.dto;

import lombok.Data;
import java.util.List;

@Data
public class ChatDTO {
    private String question;
    private String mode;
    private List<Long> kbIds;
    private String sessionId;     // 为空时创建新会话
}