package com.ai2b.crypto.integration;

import java.net.InetAddress;
import java.net.URI;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Component
public class LocalAdminGuard implements HandlerInterceptor, WebMvcConfigurer {
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");

    @Value("${integrations.panel-origin:}")
    private String panelOrigin = "";

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/integrations/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        boolean read = "GET".equals(request.getMethod());
        String origin = request.getHeader("Origin");
        String host = request.getServerName();
        boolean trustedPanel = matchesPanel(request, origin);
        boolean localPanel = isLoopback(request.getRemoteAddr()) && LOOPBACK_HOSTS.contains(host)
                && (origin == null || isLocalOrigin(origin));
        boolean explicitWrite = "integration-admin".equals(request.getHeader("X-AI2B-Action"))
                && request.getContentType() != null && request.getContentType().startsWith("application/json");
        if ((!localPanel && !trustedPanel) || "cross-site".equals(request.getHeader("Sec-Fetch-Site"))
                || (!read && !explicitWrite)) {
            response.setStatus(403);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"message\":\"集成管理仅允许受信任面板操作，写入需要明确操作请求头\"}");
            return false;
        }
        response.setHeader("Cache-Control", "no-store");
        return true;
    }

    private boolean matchesPanel(HttpServletRequest request, String origin) {
        if (panelOrigin.isBlank() || (origin != null && !origin.equals(panelOrigin))) return false;
        URI uri = URI.create(panelOrigin);
        int port = uri.getPort() == -1 ? ("https".equals(uri.getScheme()) ? 443 : 80) : uri.getPort();
        return request.getServerName().equalsIgnoreCase(uri.getHost()) && request.getServerPort() == port
                && request.getScheme().equals(uri.getScheme());
    }

    private boolean isLoopback(String address) {
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean isLocalOrigin(String origin) {
        try {
            URI uri = URI.create(origin);
            return Set.of("http", "https").contains(uri.getScheme())
                    && LOOPBACK_HOSTS.contains(uri.getHost()) && Set.of(-1, 5173, 8080).contains(uri.getPort());
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
