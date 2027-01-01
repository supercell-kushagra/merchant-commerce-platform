package com.merchantcommerce.platform.helpdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Protects {@code /api/internal/support/**}, which only the support application calls. It is not a person,
 * so it has no session: it sends a long random token with every request. The token opens these paths and
 * nothing else. The web container also answers 404 for {@code /api/internal}, so the internet can't reach
 * them at all; this check is what holds if that were ever misconfigured.
 */
@Configuration(proxyBeanMethods = false)
class HelpdeskSecurity {

    @Bean
    @Order(0)
    SecurityFilterChain internalSecurity(HttpSecurity http, HelpdeskProperties properties) throws Exception {
        http
            .securityMatcher("/api/internal/**")
            .addFilterBefore(new ServiceTokenFilter(properties), UsernamePasswordAuthenticationFilter.class)
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/internal/support/**").permitAll() // only reached with the token
                .anyRequest().denyAll())
            // No cookies are used here, so there is nothing a foreign page could make a browser send.
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .requestCache(cache -> cache.disable())
            .securityContext(context -> context.disable())
            .formLogin(form -> form.disable())
            .httpBasic(basic -> basic.disable())
            .logout(logout -> logout.disable());
        return http.build();
    }

    /** Not a bean on purpose: Spring Boot would otherwise also run it for every other request. */
    private static final class ServiceTokenFilter extends OncePerRequestFilter {

        private static final String PREFIX = "Bearer ";

        private final HelpdeskProperties properties;

        ServiceTokenFilter(HelpdeskProperties properties) {
            this.properties = properties;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (!properties.serviceEnabled()) {
                response.setStatus(HttpStatus.NOT_FOUND.value());
                return;
            }
            String header = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (header == null || !header.startsWith(PREFIX)
                    || !matches(header.substring(PREFIX.length()), properties.serviceToken())) {
                response.setStatus(HttpStatus.UNAUTHORIZED.value());
                return;
            }
            chain.doFilter(request, response);
        }

        /** Compares hashes in constant time, so the answer's timing says nothing about the token. */
        private static boolean matches(String given, String expected) {
            return MessageDigest.isEqual(sha256(given), sha256(expected));
        }

        private static byte[] sha256(String text) {
            try {
                return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e); // every Java platform has SHA-256
            }
        }
    }
}
