/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import com.donatodev.bcm_backend.jwt.JwtAuthEntryPoint;
import com.donatodev.bcm_backend.jwt.JwtAuthenticationFilter;
import com.donatodev.bcm_backend.service.CustomUserDetailsService;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private static final String AUTH_WHITELIST = "/auth/**";

    private static final String[] SWAGGER_WHITELIST = {
        "/swagger-ui/**",
        "/swagger-ui.html",
        "/v3/api-docs/**",
        "/api-docs/**",
        "/api-docs",
        "/swagger-resources/**",
        "/webjars/**"
    };

    @Bean
    @SuppressWarnings("java:S4502") // see CSRF rationale below — no exploitable cross-site risk
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            JwtAuthEntryPoint jwtAuthEntryPoint,
            CustomUserDetailsService userDetailsService,
            AuthenticationManager authenticationManager,
            SecurityEvents securityEvents) {

        http
                .cors(Customizer.withDefaults())
                // CSRF disabled: every authenticated request still relies on the
                // Authorization header (Bearer access token), which the browser
                // never attaches automatically — that's what actually rules out CSRF.
                // The only cookie in play is the HttpOnly refresh token, set by
                // RefreshCookieFactory, scoped to /auth and SameSite=Strict, so the
                // browser sends it only from this site. Its two endpoints, refresh
                // and logout, are never reached from another origin, another
                // subdomain included: CORS answers 403 to a foreign Origin, as set in
                // CorsConfig and tested in AuthControllerTest (OWASP CSRF Prevention,
                // origin verification). The CodeQL rule on disabled CSRF protection is
                // accepted for this reason, in the CodeQL workflow.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                // The container's error dispatch to /error carries no JWT: refused,
                // every error (a 404, a 500) reached the client as a 401 and the
                // frontend logged out (OWASP API8). GlobalExceptionHandler answers
                // errors raised in controllers; this covers those raised in filters.
                // The error body never carries details in prod (server.error.*).
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                // A streamed body (the data export) is finished on an async dispatch
                // that carries no JWT either: it continues a request already
                // authorized on its first dispatch, and refusing it cut the ZIP
                // short after the response had started (ExportOverHttpTest).
                .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                // /actuator/prometheus alongside /actuator/health: both are read-only,
                // low-sensitivity ops endpoints meant to be polled by infra (a scraper
                // has no JWT to present). Network-level restriction (reverse proxy /
                // separate management port) is the real access control before public
                // exposure — tracked in docs/SECURITY.md, not solved by JWT auth here.
                // A re-authentication is made by a signed-in user, never before a session.
                .requestMatchers(HttpMethod.POST, "/auth/reauth").authenticated()
                .requestMatchers(AUTH_WHITELIST, "/actuator/health", "/actuator/prometheus").permitAll()
                // The rest of the actuator (metrics, info, sbom...) describes the whole
                // platform, every organization's traffic included: no tenant user may
                // read it, an admin neither (OWASP API5). Ops read Prometheus instead.
                .requestMatchers("/actuator/**").denyAll()
                .requestMatchers(HttpMethod.POST, "/organizations/register", "/organizations/register/resend",
                        "/organizations/register/confirm").permitAll()
                // Calendar apps subscribe to this URL directly and cannot send a bearer
                // token; it is instead authenticated by the unguessable token in the path.
                .requestMatchers(HttpMethod.GET, "/calendar/**").permitAll()
                .requestMatchers(SWAGGER_WHITELIST).permitAll()
                // Ops endpoints with no tenant user behind them: authenticated by a
                // shared secret in InternalApiKeyGuard instead of a JWT, and refused
                // outright by the reverse proxy for every external client.
                .requestMatchers("/internal/**").permitAll()
                // Called by Stripe, authenticated by its Stripe-Signature HMAC
                // (BillingService.handleWebhook), not by a JWT.
                .requestMatchers(HttpMethod.POST, "/billing/webhook").permitAll()
                .requestMatchers(HttpMethod.POST, "/users/invite").hasRole("ADMIN")
                .anyRequest().authenticated()
                )
                // A refusal by the URL rules above (the actuator, /users/invite) is
                // recorded like the ones from @PreAuthorize (GlobalExceptionHandler).
                .exceptionHandling(ex -> ex.authenticationEntryPoint(jwtAuthEntryPoint)
                        .accessDeniedHandler((request, response, denied) -> {
                            securityEvents.accessDenied(request);
                            response.sendError(HttpServletResponse.SC_FORBIDDEN);
                        }))
                .authenticationManager(authenticationManager)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) {
        return config.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
