package com.krikbuzz.live.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.krikbuzz.live.service.AuthService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SignupRequest(String email, String password, String name) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LoginRequest(String email, String password) {}

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/signup")
    public ResponseEntity<Map<String, Object>> signup(@RequestBody(required = false) SignupRequest body) {
        String email = body != null ? body.email() : null;
        String password = body != null ? body.password() : null;
        String name = body != null ? body.name() : null;
        Map<String, Object> result = authService.signup(email, password, name);
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody(required = false) LoginRequest body) {
        String email = body != null ? body.email() : null;
        String password = body != null ? body.password() : null;
        Map<String, Object> result = authService.login(email, password);
        return ResponseEntity.ok(result);
    }
}
