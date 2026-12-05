package com.ai2b.crypto.auth;

import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final AdminAuthentication authentication;

    AuthController(AdminAuthentication authentication) {
        this.authentication = authentication;
    }

    record Challenge(String token, boolean configured) {}

    @GetMapping("/csrf")
    Challenge csrf(CsrfToken token) {
        return new Challenge(token.getToken(), authentication.configured());
    }

    @GetMapping("/session")
    ResponseEntity<Void> session() {
        return ResponseEntity.noContent().build();
    }
}
