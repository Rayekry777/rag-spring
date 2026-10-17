package com.ray.rag.dto;

import lombok.Data;

@Data
public class KnowledgeBaseCreateDTO {
    private String name;
    private String description;
    private String departmentId;
    private Boolean isPublic = false;
}
