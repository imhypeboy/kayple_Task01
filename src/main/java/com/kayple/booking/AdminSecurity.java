package com.kayple.booking;

import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Configuration
class AdminSecurity {
    @Bean
    HttpSessionSecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SecurityFilterChain filters(HttpSecurity http, HttpSessionSecurityContextRepository sessions) throws Exception {
        return http
                .securityContext(context -> context.securityContextRepository(sessions))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/admin/login").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().permitAll())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) ->
                        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED)))
                .logout(logout -> logout.logoutUrl("/api/admin/logout")
                        .logoutSuccessHandler((request, response, auth) ->
                                response.setStatus(HttpServletResponse.SC_NO_CONTENT)))
                .build();
    }
}

@RestController
class AdminSession {
    private final HttpSessionSecurityContextRepository sessions;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final String username;
    private final String passwordHash;

    AdminSession(HttpSessionSecurityContextRepository sessions, @Value("${app.admin.user}") String username,
                 @Value("${app.admin.password}") String password) {
        if (username.isBlank() || password.isBlank()) {
            throw new IllegalStateException("ADMIN_USER and ADMIN_PASSWORD must be configured");
        }
        this.sessions = sessions;
        this.username = username;
        this.passwordHash = encoder.encode(password);
    }

    record Credentials(String username, String password) {}

    @PostMapping("/api/admin/login")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void login(@RequestBody Credentials input, HttpServletRequest request, HttpServletResponse response) {
        boolean validPassword = input.password() != null && input.password().getBytes(StandardCharsets.UTF_8).length <= 72
                && encoder.matches(input.password(), passwordHash);
        if (!validPassword || !username.equals(input.username())) {
            throw new Problem(HttpStatus.UNAUTHORIZED, "password", "아이디 또는 비밀번호가 올바르지 않습니다.");
        }
        request.getSession();
        request.changeSessionId();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(username, null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        SecurityContextHolder.setContext(context);
        sessions.saveContext(context, request, response);
    }

    @GetMapping("/api/admin/session")
    Map<String, Boolean> session() {
        return Map.of("authenticated", true);
    }
}
