package com.ray.rag.dto;

import lombok.Data;

import java.util.List;

@Data
public class RagQueryDTO {
    private String question;
    private List<Long> kbIds;
}