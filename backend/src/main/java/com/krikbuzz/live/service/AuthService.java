package com.krikbuzz.live.service;

import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.UserRecord;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public Map<String, Object> signup(String email, String password, String name) {
        String cleanEmail = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        String cleanName = name == null ? "" : name.trim();
        String rawPassword = password == null ? "" : password;

        if (cleanEmail.isEmpty() || !EMAIL_PATTERN.matcher(cleanEmail).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "A valid email address is required.");
        }
        if (rawPassword.length() < 6) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Password must be at least 6 characters long.");
        }
        if (cleanName.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Name is required.");
        }

        UUID id = UUID.randomUUID();
        String passwordHash = passwordEncoder.encode(rawPassword);

        // Role is ALWAYS forced to 'fan' on public signup regardless of client payload
        try {
            jdbcTemplate.update(
                    "INSERT INTO users (id, email, password_hash, name, role) VALUES (?, ?, ?, ?, 'fan')",
                    id, cleanEmail, passwordHash, cleanName
            );
        } catch (DuplicateKeyException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "An account with this email already exists.");
        }

        UserRecord user = new UserRecord(id.toString(), cleanEmail, cleanName, "fan");
        String token = jwtService.sign(user);
        return authResponse(token, user);
    }

    public Map<String, Object> login(String email, String password) {
        String cleanEmail = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        String rawPassword = password == null ? "" : password;

        if (cleanEmail.isEmpty() || rawPassword.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Email and password are required.");
        }

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, email, password_hash, name, role FROM users WHERE email = ?",
                cleanEmail
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password.");
        }

        Map<String, Object> row = rows.get(0);
        String storedHash = String.valueOf(row.get("password_hash"));
        if (!passwordEncoder.matches(rawPassword, storedHash)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password.");
        }

        UserRecord user = new UserRecord(
                String.valueOf(row.get("id")),
                String.valueOf(row.get("email")),
                String.valueOf(row.get("name")),
                String.valueOf(row.get("role"))
        );
        String token = jwtService.sign(user);
        return authResponse(token, user);
    }

    private static Map<String, Object> authResponse(String token, UserRecord user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", token);
        body.put("user", user);
        return body;
    }
}
