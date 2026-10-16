package com.ray.rag.controller;

import com.ray.rag.common.ApiResponse;
import com.ray.rag.dto.RagQueryRequest;
import com.ray.rag.service.FullRagPipeline;
import com.ray.rag.vo.RagVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v4/rag")
@RequiredArgsConstructor
public class RagQueryControllerV4 {
    private final FullRagPipeline fullRagPipeline;

    @PostMapping("/query")
    public ApiResponse<RagVO> query(@RequestBody RagQueryRequest req) {
        return ApiResponse.ok(fullRagPipeline.query(req.getQuestion(), req.getKbIds()));
    }
}
