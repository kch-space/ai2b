package com.ai2b.crypto;

import com.ai2b.crypto.auth.AdminPassword;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class CryptoIntelligenceApplication {

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--hash-password")) {
            AdminPassword.printHash();
            return;
        }
        SpringApplication.run(CryptoIntelligenceApplication.class, args);
    }
}
