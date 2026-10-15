package com.ray.rag.vo;

import lombok.Data;

@Data
public class DocumentUploadVO {
    private Long docId;
    private String fileName;
    private String status;
    private String message;

    public static DocumentUploadVO submitted(Long docId, String fileName) {
        DocumentUploadVO vo = new DocumentUploadVO();
        vo.setDocId(docId);
        vo.setFileName(fileName);
        vo.setStatus("PENDING");
        vo.setMessage("文档已上传，正在后台索引，请通过 /status 接口查询进度");
        return vo;
    }
}
