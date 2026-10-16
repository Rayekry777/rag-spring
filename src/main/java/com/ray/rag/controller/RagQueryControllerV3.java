package com.ray.rag.controller;

import com.ray.rag.common.ApiResponse;
import com.ray.rag.dto.RagQueryRequest;
import com.ray.rag.service.RagQueryServiceV3;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v3/rag")
@RequiredArgsConstructor
public class RagQueryControllerV3 {

    private final RagQueryServiceV3 ragQueryService;

    @PostMapping("/query")
    public ApiResponse<String> query(@RequestBody RagQueryRequest req) {
        return ApiResponse.ok(ragQueryService.query(req.getQuestion(), req.getKbIds()));
    }
}
