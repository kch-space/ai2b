package com.ai2b.crypto.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PanelSecurityTest {
    private static final String PASSWORD = "test-only-panel-password";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @DynamicPropertySource
    static void credentials(DynamicPropertyRegistry registry) {
        String hash = new BCryptPasswordEncoder(10).encode(PASSWORD);
        registry.add("auth.password-hash", () -> hash);
        registry.add("integrations.panel-origin", () -> "https://panel.example");
    }

    @Test
    void protectsDataAndIntegrationWritesAndRotatesSessionOnLogin() throws Exception {
        mvc.perform(get("/api/v1/health")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/market-providers")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/integrations")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/signals")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/signals/replay")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").param("username", "admin").param("password", PASSWORD))
                .andExpect(status().isForbidden());

        var challenge = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) challenge.getRequest().getSession(false);
        String oldSessionId = session.getId();
        String token = token(challenge.getResponse().getContentAsString());
        mvc.perform(post("/api/v1/auth/login").session(session).header("X-CSRF-TOKEN", token)
                .param("username", "admin").param("password", "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").session(session).header("X-CSRF-TOKEN", token)
                .param("username", "admin").param("password", PASSWORD)).andExpect(status().isNoContent());

        assertThat(session.getId()).isNotEqualTo(oldSessionId);
        mvc.perform(get("/api/v1/auth/session").session(session)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/market-providers").session(session)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/signals").session(session)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/signals/replay").session(session)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/integrations").session(session).with(this::viaPanelProxy))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/integrations").session(session).header("Origin", "https://outside.example")
                .with(this::viaPanelProxy)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/integrations/telegram/test/send").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/auth/logout").session(session).header("X-CSRF-TOKEN", token))
                .andExpect(status().isForbidden());

        String freshToken = token(mvc.perform(get("/api/v1/auth/csrf").session(session))
                .andReturn().getResponse().getContentAsString());
        mvc.perform(put("/api/v1/integrations/ai").session(session).with(this::viaPanelProxy)
                .header("Origin", "https://panel.example").header("X-CSRF-TOKEN", freshToken)
                .header("X-AI2B-Action", "integration-admin").contentType("application/json")
                .content("""
                        {"version":0,"enabled":false,"settings":{"baseUrl":"https://api.openai.com/v1",
                        "model":"test-model","temperature":"0.2","maxTokens":"1024"},"clearSecret":false}
                        """)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/logout").session(session).header("X-CSRF-TOKEN", freshToken))
                .andExpect(status().isNoContent());
        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/api/v1/auth/session")).andExpect(status().isUnauthorized());
    }

    @Test
    void rateLimitHasAFixedBoundAndMissingConfigurationCannotAuthenticate() {
        var clock = java.time.Clock.fixed(java.time.Instant.EPOCH, java.time.ZoneOffset.UTC);
        var login = new AdminAuthentication("admin", new BCryptPasswordEncoder(10).encode(PASSWORD), clock);
        var wrong = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("admin", "wrong");
        var correct = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("admin", PASSWORD);
        for (int attempt = 0; attempt < 5; attempt++) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> login.authenticate(wrong))
                    .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class);
        }
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> login.authenticate(correct))
                .isInstanceOf(org.springframework.security.authentication.LockedException.class);
        var unconfigured = new AdminAuthentication("admin", "", clock);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> unconfigured.authenticate(correct))
                .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class);
    }

    private org.springframework.mock.web.MockHttpServletRequest viaPanelProxy(
            org.springframework.mock.web.MockHttpServletRequest request) {
        request.addHeader("Host", "panel.example");
        request.setRemoteAddr("172.22.0.1");
        request.setServerName("panel.example");
        request.setScheme("http");
        request.setServerPort(80);
        return request;
    }

    private String token(String body) throws Exception {
        return mapper.readTree(body).get("token").asText();
    }
}
