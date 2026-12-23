package com.krikbuzz.live.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.service.JwtAuthenticationFilter;
import com.krikbuzz.live.service.JwtService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtService jwtService,
            ObjectMapper objectMapper
    ) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(cors -> {})
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint((request, response, authException) -> {
                            Object customError = request.getAttribute(JwtAuthenticationFilter.AUTH_ERROR_ATTR);
                            String message = customError instanceof String s ? s : "Authentication required.";
                            writeJsonError(objectMapper, response, HttpServletResponse.SC_UNAUTHORIZED, message);
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                writeJsonError(
                                        objectMapper,
                                        response,
                                        HttpServletResponse.SC_FORBIDDEN,
                                        "Forbidden: admin role required."
                                )
                        )
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/matches/*/simulate").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/matches/*/predictions").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/matches/*/predictions/me").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/matches/*/chat").authenticated()
                        .anyRequest().permitAll()
                )
                .addFilterBefore(new JwtAuthenticationFilter(jwtService), UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    private static void writeJsonError(
            ObjectMapper objectMapper,
            HttpServletResponse response,
            int status,
            String message
    ) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), Map.of("error", message));
    }
}
