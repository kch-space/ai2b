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
        if ((!localPanel && !trustedPanel) || "cross-site".equals(request.getHeader("Sec-Fetch-Site"))) {
            return reject(response, "集成管理拒绝了当前面板来源，请核对 AI2B_PANEL_ORIGIN 和代理保留的 Host。");
        }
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

    private boolean matchesPanel(HttpServletRequest request, String origin) {
        if (panelOrigin.isBlank() || (origin != null && !origin.equals(panelOrigin))) return false;
        URI panel = URI.create(panelOrigin);
        String host = panel.getHost();
        String authority = request.getHeader("Host");
        if (host == null || authority == null || !request.getServerName().equalsIgnoreCase(host)) return false;

        // A TLS-terminating proxy forwards over HTTP but preserves the public Host.
        int defaultPort = "https".equals(panel.getScheme()) ? 443 : 80;
        int panelPort = panel.getPort() == -1 ? defaultPort : panel.getPort();
        return authority.equalsIgnoreCase(host + ":" + panelPort)
                || (panelPort == defaultPort && authority.equalsIgnoreCase(host));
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
