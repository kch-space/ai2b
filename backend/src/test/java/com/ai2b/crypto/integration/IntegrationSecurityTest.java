package com.ai2b.crypto.integration;

import static org.assertj.core.api.Assertions.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IntegrationSecurityTest {
    @TempDir Path temp;
    @Test void readsNewPlaintextWithoutAnyKeyAndStillReadsLegacyCiphertext() throws Exception {
        var file = temp.resolve("integration.key");
        var vault = new SecretVault("", file.toString());
        assertThat(vault.store("test-secret")).isEqualTo("plain:test-secret");
        assertThat(vault.read("AI", "plain:test-secret")).isEqualTo("test-secret");
        assertThat(file).doesNotExist();

        String legacy = "AAAAAAAAAAAAAAAA:usIzSWATDg11K7FVWdDensa1A2VJpuwYL5bV";
        assertThatThrownBy(() -> vault.read("AI", legacy)).isInstanceOf(IntegrationException.class);
        Files.writeString(file, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        assertThat(vault.read("AI", legacy)).isEqualTo("test-secret");
        assertThatThrownBy(() -> vault.read("TELEGRAM", legacy)).isInstanceOf(IntegrationException.class);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        assertThatThrownBy(() -> vault.read("AI", legacy)).isInstanceOf(IntegrationException.class);
    }
    @Test void acceptsCustomModelHostsAndRejectsPrivateDnsAddresses() throws Exception {
        var http=new SafeHttpTransport(new ObjectMapper());
        for(String url:new String[]{"http://api.openai.com/v1","https://user:secret@api.openai.com/v1","https://api.openai.com/v1?key=secret"}) {
            assertThatThrownBy(()->http.validateAI(url)).isInstanceOf(IntegrationException.class);
        }
        assertThat(http.validateAI("https://model.example:8443/v1").getHost()).isEqualTo("model.example");
        assertThat(http.validateAI("http://127.0.0.1:11434/v1").getPort()).isEqualTo(11434);
        for(String address:new String[]{"127.0.0.1","10.0.0.1","172.16.0.1","192.168.0.1","169.254.169.254","100.64.0.1","::1","fc00::1"})assertThat(SafeHttpTransport.publicAddress(InetAddress.getByName(address))).isFalse();
        assertThat(SafeHttpTransport.publicAddress(InetAddress.getByName("8.8.8.8"))).isTrue();
    }
    @Test void localModelWorksWithoutConfigurationAndRedirectsAreNeverFollowed() throws Exception {
        var http=new SafeHttpTransport(new ObjectMapper());
        var server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        java.util.concurrent.atomic.AtomicInteger targetHits=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/v1/models",e->{e.getResponseHeaders().set("Location","/private");e.sendResponseHeaders(302,-1);e.close();});
        server.createContext("/v1/health", e -> {
            byte[] body = "{\"ok\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            e.sendResponseHeaders(200, body.length);
            try (var output = e.getResponseBody()) { output.write(body); }
        });
        server.createContext("/private",e->{targetHits.incrementAndGet();e.sendResponseHeaders(200,0);e.close();});server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            assertThat(http.request(baseUrl + "/v1/health", "GET", "test-key", null, false).path("ok").asBoolean()).isTrue();
            String url = baseUrl + "/v1/models";
            assertThatThrownBy(()->http.request(url,"GET","test-key",null,false)).isInstanceOf(IntegrationException.class);
            assertThat(targetHits).hasValue(0);
        } finally {server.stop(0);}
    }
}
