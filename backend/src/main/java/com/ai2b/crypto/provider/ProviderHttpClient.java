package com.ai2b.crypto.provider;

import java.io.IOException;
import java.net.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.springframework.stereotype.Component;

@Component
class ProviderHttpClient {
    private static final long MAX_BYTES = 4 * 1024 * 1024;
    private final ObjectMapper mapper;
    private final OkHttpClient http = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(Duration.ofSeconds(15)).build();

    ProviderHttpClient(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    JsonNode get(HttpUrl url, String header, String key) {
        var request = new Request.Builder().url(url).header("Accept", "application/json")
                .header(header, key).build();
        try (var response = http.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new Failure("供应商 HTTP " + response.code(),
                        response.code() == 429 || response.code() == 503
                                ? retryDelay(response.header("Retry-After")) : 0);
            }
            var body = response.body();
            if (body == null) throw new Failure("供应商响应为空", 0);
            var source = body.source();
            if (source.request(MAX_BYTES + 1)) throw new Failure("供应商响应超过大小限制", 0);
            byte[] data = source.readByteArray();
            JsonNode root = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(data);
            if (root == null || !root.isArray()) throw new Failure("供应商响应格式异常", 0);
            return root;
        } catch (IOException exception) {
            throw new Failure("供应商请求失败或响应无法解析", 0);
        }
    }

    private long retryDelay(String value) {
        if (value == null) return 60;
        try {
            return Math.clamp(Long.parseLong(value), 60, 86400);
        } catch (NumberFormatException ignored) {
            try {
                var until = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return Math.clamp(Duration.between(Instant.now(), until).toSeconds(), 60, 86400);
            } catch (RuntimeException invalid) {
                return 60;
            }
        }
    }

    static class Failure extends RuntimeException {
        final long retrySeconds;

        Failure(String message, long retrySeconds) {
            super(message);
            this.retrySeconds = retrySeconds;
        }
    }
}
