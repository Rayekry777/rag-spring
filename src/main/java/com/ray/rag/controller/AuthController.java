package com.ray.rag.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.ray.rag.common.ApiResponse;
import com.ray.rag.service.AccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 旧版登录响应保持兼容，认证与 Web 共用。 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AccountService accounts;
    public record LoginRequest(String username, String password) {}

    @PostMapping("/login")
    public ApiResponse<String> login(@RequestBody LoginRequest request) {
        return ApiResponse.ok(accounts.login(request.username(), request.password()).access_token());
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout() {
        StpUtil.logout();
        return ApiResponse.ok(null);
    }
}
