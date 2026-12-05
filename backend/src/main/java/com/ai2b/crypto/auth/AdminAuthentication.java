package com.ai2b.crypto.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

@Component
class AdminAuthentication implements AuthenticationProvider {
    private static final int MAX_FAILURES = 5;
    private static final Duration FAILURE_WINDOW = Duration.ofMinutes(1);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final String username;
    private final String passwordHash;
    private final Clock clock;
    private int failures;
    private Instant retryAt = Instant.EPOCH;

    AdminAuthentication(@Value("${auth.username}") String username,
            @Value("${auth.password-hash}") String passwordHash, Clock clock) {
        this.username = username.strip();
        this.passwordHash = passwordHash.strip();
        this.clock = clock;
        if (!this.passwordHash.isEmpty() && !configured()) {
            throw new IllegalArgumentException("登录配置需要有效的用户名和 BCrypt 密码哈希");
        }
    }

    boolean configured() {
        return !username.isEmpty() && passwordHash.matches("\\$2[aby]\\$(1[0-4])\\$[./A-Za-z0-9]{53}");
    }

    @Override
    public synchronized Authentication authenticate(Authentication request) {
        if (!configured()) throw new BadCredentialsException("Admin login is not configured");
        Instant now = clock.instant();
        if (!now.isBefore(retryAt)) failures = 0;
        if (failures >= MAX_FAILURES) throw new LockedException("Too many attempts");
        String password = request.getCredentials().toString();
        boolean matches = AdminPassword.isSupported(password) && encoder.matches(password, passwordHash);
        if (!matches || !username.equals(request.getName())) {
            if (failures++ == 0) retryAt = now.plus(FAILURE_WINDOW);
            throw new BadCredentialsException("Invalid credentials");
        }
        failures = 0;
        return UsernamePasswordAuthenticationToken.authenticated(username, null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    }

    @Override
    public boolean supports(Class<?> type) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(type);
    }
}
