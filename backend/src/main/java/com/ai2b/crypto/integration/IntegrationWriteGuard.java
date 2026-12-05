package com.ai2b.crypto.integration;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Component
public class IntegrationWriteGuard implements HandlerInterceptor, WebMvcConfigurer {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/integrations/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        boolean read = "GET".equals(request.getMethod());
        boolean explicitWrite = "integration-admin".equals(request.getHeader("X-AI2B-Action"))
                && request.getContentType() != null && request.getContentType().startsWith("application/json");
        if (!read && !explicitWrite) {
            return reject(response, "集成管理写入需要 JSON 和 X-AI2B-Action 请求头，请检查代理是否保留请求头。");
        }
        response.setHeader("Cache-Control", "no-store");
        return true;
    }

    private boolean reject(HttpServletResponse response, String message) throws java.io.IOException {
        response.setStatus(403);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
        return false;
    }
}
