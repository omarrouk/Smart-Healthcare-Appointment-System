package com.smarthealthcare.config;

import com.smarthealthcare.repository.UserRepository;
import com.smarthealthcare.security.SecurityErrorHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Configuration
public class InternalSecurityConfig {
    @Bean
    @Order(1)
    SecurityFilterChain internalSecurity(HttpSecurity http, UserRepository users, SecurityErrorHandler errors,
                                         @Value("${app.internal.service-key}") String key) throws Exception {
        // Internal service credentials are not browser cookie authentication.
        return http.securityMatcher("/internal/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable).requestCache(AbstractHttpConfigurer::disable)
                .addFilterBefore(new OncePerRequestFilter() {
                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws ServletException, IOException {
                        String supplied = request.getHeader("X-Service-Key");
                        try {
                            if (key.isBlank() || supplied == null || !MessageDigest.isEqual(
                                    key.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
                                throw new UsernameNotFoundException("Authentication required");
                            }
                            long id = Long.parseLong(request.getHeader("X-Actor-Id"));
                            var user = users.findById(id).filter(account -> account.isEnabled())
                                    .orElseThrow(() -> new UsernameNotFoundException("Authentication required"));
                            var auth = new UsernamePasswordAuthenticationToken(user.getEmail(), null,
                                    List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name())));
                            SecurityContextHolder.getContext().setAuthentication(auth);
                        } catch (NumberFormatException | UsernameNotFoundException exception) {
                            errors.commence(request, response, new UsernameNotFoundException("Authentication required"));
                            return;
                        }
                        chain.doFilter(request, response);
                    }
                }, AnonymousAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                .authorizeHttpRequests(r -> r.requestMatchers(HttpMethod.GET,
                        "/internal/clinical-access/profile", "/internal/clinical-access/appointments/{id}",
                        "/internal/clinical-access/patients/{id}").hasAnyRole("DOCTOR", "PATIENT")
                        .anyRequest().denyAll()).build();
    }
}
