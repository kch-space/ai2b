package com.ai2b.crypto.integration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties="integrations.master-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
@ActiveProfiles("test")
@AutoConfigureMockMvc(addFilters = false)
@Transactional
class IntegrationTest {
    @Autowired IntegrationService configs;
    @Autowired IntegrationClients clients;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @MockitoBean SafeHttpTransport http;
    private final String token="123456789:abcdefghijklmnopqrstuvw";
    private Map<String,Object> tg(String chat) {return Map.of("chatId",chat,"minimumSeverity","P1","includeEvidence",true);}
    private Map<String,Object> ai() {return Map.of("baseUrl","https://api.openai.com/v1","model","test-model","temperature","0.2","maxTokens","1024");}
    @BeforeEach void defaults(){when(http.allowedHosts()).thenReturn(Set.of("api.openai.com"));}
    @Test void encryptedSecretsAreNeverReturnedAndBlankPreservesExplicitDeleteClears() throws Exception {
        var saved=configs.save("TELEGRAM",new IntegrationService.Update(0,false,tg("-1001"),token,false));
        assertThat(saved.toString()).doesNotContain(token);
        assertThat(jdbc.queryForObject("SELECT secret_ciphertext FROM integration_config WHERE kind='TELEGRAM'",String.class)).doesNotContain(token);
        assertThat(configs.secret(configs.ready("TELEGRAM",false))).isEqualTo(token);
        configs.save("TELEGRAM",new IntegrationService.Update(1,false,tg("-1001"),"",false));
        assertThat(configs.secret(configs.ready("TELEGRAM",false))).isEqualTo(token);
        assertThatThrownBy(()->configs.save("TELEGRAM",new IntegrationService.Update(0,false,tg("-1001"),null,false))).isInstanceOf(IntegrationException.class);
        configs.save("TELEGRAM",new IntegrationService.Update(2,false,tg("-1001"),null,true));
        assertThat(configs.config("TELEGRAM").ciphertext()).isNull();
        mvc.perform(get("/api/v1/integrations")).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(token))));
        assertThat(configs.audits().toString()).doesNotContain(token);
    }
    @Test void tokenCanBeSavedBeforeChatIdButCannotEnableNotificationsYet() {
        var saved=configs.save("TELEGRAM",new IntegrationService.Update(0,false,tg(""),token,false));
        assertThat(saved).containsEntry("enabled",false).containsEntry("secretConfigured",true);
        assertThat(configs.ready("TELEGRAM",false).settings()).containsEntry("chatId","");
        assertThatThrownBy(()->configs.save("TELEGRAM",new IntegrationService.Update(1,true,tg(""),null,false)))
                .isInstanceOf(IntegrationException.class).hasMessageContaining("启用前");
        verify(http,never()).request(anyString(),anyString(),any(),any(),anyBoolean());
    }
    @Test void enableRequiresSecretAndFieldsAndServerRejectsInvalidValues(){
        assertThatThrownBy(()->configs.save("TELEGRAM",new IntegrationService.Update(0,true,tg(""),null,false))).isInstanceOf(IntegrationException.class);
        assertThatThrownBy(()->configs.save("TELEGRAM",new IntegrationService.Update(0,true,tg("phone"),token,false))).isInstanceOf(IntegrationException.class);
        assertThatThrownBy(()->configs.save("TELEGRAM",new IntegrationService.Update(0,false,tg("-1001"),"bad",false))).isInstanceOf(IntegrationException.class);
        var values=new HashMap<>(ai());values.put("maxTokens","0");
        assertThatThrownBy(()->configs.save("AI",new IntegrationService.Update(0,false,values,"key",false))).isInstanceOf(IntegrationException.class);
    }
    @Test void localGuardRejectsRemoteOriginAndMissingExplicitHeaders() throws Exception {
        String body=mapper.writeValueAsString(new IntegrationService.Update(0,false,tg("-1001"),token,false));
        mvc.perform(put("/api/v1/integrations/telegram").contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/integrations/telegram").header("X-AI2B-Action","integration-admin").header("Origin","https://evil.example").contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/integrations").with(r->{r.setRemoteAddr("10.0.0.5");return r;})).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/integrations").with(r->{r.setServerName("evil.example");return r;})).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/integrations/telegram").header("X-AI2B-Action","integration-admin").header("Origin","http://127.0.0.1:5173").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.secretConfigured").value(true));
        verify(http,never()).request(anyString(),anyString(),any(),any(),anyBoolean());
    }
    @Test void realClientsSendExpectedRequestAndRedactEchoedKey() throws Exception {
        configs.save("TELEGRAM",new IntegrationService.Update(0,false,tg("-1001"),token,false));
        when(http.request(contains("getMe"),eq("POST"),isNull(),any(),eq(true))).thenReturn(mapper.readTree("{\"ok\":true,\"result\":{\"username\":\"test_bot\"}}"));
        assertThat(clients.telegramConnect()).containsEntry("botUsername","test_bot");
        when(http.request(contains("sendMessage"),eq("POST"),isNull(),any(),eq(true))).thenReturn(mapper.readTree("{\"ok\":true,\"result\":{\"message_id\":42}}"));
        assertThat(clients.telegramSend(configs.ready("TELEGRAM",false),"-1001","test")).isEqualTo("telegram:42");
        configs.save("AI",new IntegrationService.Update(0,false,ai(),"test-secret",false));
        when(http.request(endsWith("/models"),eq("GET"),eq("test-secret"),isNull(),eq(false))).thenReturn(mapper.readTree("{\"data\":[{\"id\":\"test-model\"}]}"));
        assertThat(clients.aiConnect()).containsEntry("modelAvailable",true);
        when(http.request(endsWith("/chat/completions"),eq("POST"),eq("test-secret"),any(),eq(false)))
                .thenReturn(mapper.readTree("{\"choices\":[{\"message\":{\"content\":\"echo test-secret\"}}]}"));
        assertThat(clients.aiReply(configs.ready("AI",false),"system","test")).isEqualTo("echo [REDACTED]");
        verify(http).request(eq("https://api.openai.com/v1/chat/completions"),eq("POST"),eq("test-secret"),argThat(body->body instanceof Map<?,?> m && m.get("model").equals("test-model")),eq(false));
    }
    @Test void testsRequireConfirmationBeforeNetwork() throws Exception {
        mvc.perform(post("/api/v1/integrations/ai/test/reply").header("X-AI2B-Action","integration-admin").contentType("application/json")
                .content("{\"confirmed\":false,\"version\":0}")).andExpect(status().isBadRequest());
        verify(http,never()).request(anyString(),anyString(),any(),any(),anyBoolean());
    }
    @Test void savedVersionAndCooldownProtectRealTestCalls() throws Exception {
        configs.save("TELEGRAM",new IntegrationService.Update(0,false,tg("-1001"),token,false));
        when(http.request(contains("getMe"),eq("POST"),isNull(),any(),eq(true)))
                .thenReturn(mapper.readTree("{\"ok\":true,\"result\":{\"username\":\"test_bot\"}}"));
        // New controller gives this test an isolated local request gate.
        var controller=new IntegrationController(configs,clients,Clock.fixed(Instant.now(),ZoneOffset.UTC));
        assertThat(controller.test("telegram","connect",new IntegrationController.Confirmation(true,1))).containsEntry("success",true);
        assertThatThrownBy(()->controller.test("telegram","send",new IntegrationController.Confirmation(true,1)))
                .isInstanceOf(IntegrationException.class).hasMessageContaining("频繁");
        var fresh=new IntegrationController(configs,clients,Clock.fixed(Instant.now(),ZoneOffset.UTC));
        assertThatThrownBy(()->fresh.test("telegram","connect",new IntegrationController.Confirmation(true,0)))
                .isInstanceOf(IntegrationException.class).hasMessageContaining("已变更");
        verify(http,times(1)).request(anyString(),anyString(),any(),any(),anyBoolean());
    }

}
