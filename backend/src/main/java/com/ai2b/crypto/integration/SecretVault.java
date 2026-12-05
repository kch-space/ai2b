package com.ai2b.crypto.integration;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
public class SecretVault {
    private static final String PLAINTEXT_PREFIX = "plain:";
    private final String configured;
    private final Path file;

    public SecretVault(@Value("${integrations.master-key:}") String configured,
            @Value("${integrations.key-file:${user.home}/.ai2b/integration.key}") String file) {
        this.configured = configured;
        this.file = Path.of(file);
    }

    public String store(String plaintext) {
        return PLAINTEXT_PREFIX + plaintext;
    }

    public String read(String kind, String stored) {
        if (stored.startsWith(PLAINTEXT_PREFIX)) return stored.substring(PLAINTEXT_PREFIX.length());
        try {
            String[] parts = stored.split(":", 2);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(legacyKey(), "AES"),
                    new GCMParameterSpec(128, Base64.getDecoder().decode(parts[0])));
            cipher.updateAAD(kind.getBytes(UTF_8));
            return new String(cipher.doFinal(Base64.getDecoder().decode(parts[1])), UTF_8);
        } catch (Exception e) {
            throw new IntegrationException(503, "旧版凭据无法解密，请重新填写并保存凭据，或恢复原主密钥");
        }
    }

    private byte[] legacyKey() throws Exception {
        String encoded = configured;
        if (encoded.isBlank()) {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || Files.getPosixFilePermissions(file).stream()
                            .anyMatch(permission -> permission.name().startsWith("GROUP_") || permission.name().startsWith("OTHERS_"))) {
                throw new IllegalStateException("Legacy key file must be private");
            }
            encoded = Files.readString(file);
        }
        byte[] key = Base64.getDecoder().decode(encoded.trim());
        if (key.length != 32) throw new IllegalStateException("Invalid legacy encryption key");
        return key;
    }
}
