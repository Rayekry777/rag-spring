package com.ray.rag.interceptor;

import cn.dev33.satoken.stp.StpUtil;

import com.ray.rag.service.AccountService;
import com.ray.rag.security.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;




/**
 * 知识库权限拦截器。
 * 在请求进入 Controller 前，把用户信息写入 UserContext。
 * 注意：具体的知识库权限校验在 PermissionService 中执行（Controller 调用），
 * 这个拦截器只负责初始化 UserContext。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KbAuthInterceptor implements org.springframework.web.servlet.AsyncHandlerInterceptor {

    private final AccountService accounts;

    @Override
    public boolean preHandle(HttpServletRequest request,
                              HttpServletResponse response,
                              Object handler) throws Exception {
        UserContext.clear();
        var actor = accounts.requireEnabled(StpUtil.getLoginIdAsLong());
        UserContext.set(actor.id(), actor.department(), actor.role());
        return true;
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        UserContext.clear();
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                 Object handler, Exception ex) {
        UserContext.clear();  // 请求结束后清理，防止内存泄漏
    }
}