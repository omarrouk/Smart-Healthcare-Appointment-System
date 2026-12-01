package com.smarthealthcare.clinical.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthealthcare.clinical.integration.SchedulingClient;
import com.smarthealthcare.clinical.integration.SchedulingRequestException;
import com.smarthealthcare.clinical.security.ClinicalActor;
import com.smarthealthcare.dto.ApiError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean
    SecurityFilterChain clinicalSecurity(HttpSecurity http, SchedulingClient scheduling, ObjectMapper mapper,
                                         @Value("${clinical.service-key}") String key) throws Exception {
        if (key.isBlank()) throw new IllegalArgumentException("CLINICAL_SERVICE_KEY is required");
        // Internal service credentials are not browser cookie authentication.
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable).requestCache(AbstractHttpConfigurer::disable)
                .addFilterBefore(new OncePerRequestFilter() {
                    @Override
                    protected boolean shouldNotFilter(HttpServletRequest request) {
                        return request.getMethod().equals("GET") && request.getRequestURI().equals("/actuator/health");
                    }

                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws ServletException, IOException {
                        try {
                            String supplied = request.getHeader("X-Service-Key");
                            if (supplied == null || !MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),
                                    supplied.getBytes(StandardCharsets.UTF_8))) throw new NumberFormatException();
                            long id = Long.parseLong(request.getHeader("X-Actor-Id"));
                            if (id < 1) throw new NumberFormatException();
                            var profile = scheduling.profile(id);
                            var actor = new ClinicalActor(id, profile);
                            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                                    actor, null, List.of(new SimpleGrantedAuthority("ROLE_" + profile.role().name()))));
                        } catch (NumberFormatException exception) {
                            write(mapper, response, ApiError.of(HttpStatus.UNAUTHORIZED, "Service authentication required", request.getRequestURI()));
                            return;
                        } catch (SchedulingRequestException exception) {
                            write(mapper, response, exception.getError());
                            return;
                        }
                        chain.doFilter(request, response);
                    }
                }, AnonymousAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint((r,s,x) -> write(mapper, s,
                        ApiError.of(HttpStatus.UNAUTHORIZED, "Service authentication required", r.getRequestURI())))
                        .accessDeniedHandler((r,s,x) -> write(mapper, s,
                                ApiError.of(HttpStatus.FORBIDDEN, "Access denied", r.getRequestURI()))))
                .authorizeHttpRequests(r -> r.requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.GET, "/internal/clinical/prescriptions/**", "/internal/clinical/medical-records/**")
                            .hasAnyRole("DOCTOR", "PATIENT")
                        .requestMatchers(HttpMethod.POST, "/internal/clinical/prescriptions", "/internal/clinical/medical-records").hasRole("DOCTOR")
                        .requestMatchers(HttpMethod.PUT, "/internal/clinical/prescriptions/{id}", "/internal/clinical/medical-records/{id}").hasRole("DOCTOR")
                        .anyRequest().denyAll()).build();
    }

    private static void write(ObjectMapper mapper, HttpServletResponse response, ApiError error) throws IOException {
        response.setStatus(error.status());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), error);
    }
}
