package com.ai2b.crypto.auth;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class PanelSecurity {
    @Bean
    SecurityFilterChain panelFilterChain(HttpSecurity http, AdminAuthentication authentication) throws Exception {
        return http
                .authenticationProvider(authentication)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf", "/api/v1/health", "/actuator/health").permitAll()
                        .anyRequest().hasRole("ADMIN"))
                .requestCache(cache -> cache.disable())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> response.setStatus(401)))
                .formLogin(login -> login.loginPage("/").loginProcessingUrl("/api/v1/auth/login")
                        .successHandler((request, response, user) -> response.setStatus(204))
                        .failureHandler((request, response, failure) -> {
                            if (failure instanceof LockedException) response.setHeader("Retry-After", "60");
                            response.setStatus(!authentication.configured() ? 503
                                    : failure instanceof LockedException ? 429 : 401);
                        }))
                .logout(logout -> logout.logoutUrl("/api/v1/auth/logout")
                        .deleteCookies("AI2B_SESSION")
                        .logoutSuccessHandler((request, response, user) -> response.setStatus(HttpServletResponse.SC_NO_CONTENT)))
                .build();
    }
}
