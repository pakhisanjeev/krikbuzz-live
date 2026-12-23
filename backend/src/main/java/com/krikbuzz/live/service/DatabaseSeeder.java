package com.krikbuzz.live.service;

import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.cricket.Teams;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Idempotently seeds the default admin account from ADMIN_EMAIL / ADMIN_PASSWORD
 * and the default matches ("demo" always-live MUM vs CHE, and "ind-aus-t20").
 */
@Component
public class DatabaseSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DatabaseSeeder.class);

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final MatchService matchService;
    private final AppProperties properties;

    public DatabaseSeeder(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            MatchService matchService,
            AppProperties properties
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.matchService = matchService;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedAdminUser();
        matchService.seedMatchIfAbsent(
                "demo",
                "Mumbai Strikers vs Chennai Royals",
                "MUM vs CHE",
                "T20",
                "Wankhede Stadium, Mumbai",
                "live",
                Teams.MUM,
                Teams.CHE,
                20
        );
        matchService.seedMatchIfAbsent(
                "ind-aus-t20",
                "India XI vs Australia XI",
                "IND vs AUS",
                "T20",
                "MCG, Melbourne",
                "scheduled",
                Teams.IND,
                Teams.AUS,
                20
        );
        log.info("[seed] Admin user and default matches verified.");
    }

    private void seedAdminUser() {
        String email = properties.getAdmin().getEmail();
        String password = properties.getAdmin().getPassword();

        List<Map<String, Object>> existing = jdbcTemplate.queryForList(
                "SELECT id, role FROM users WHERE email = ?", email
        );

        if (existing.isEmpty()) {
            if (password == null || password.isBlank()) {
                throw new IllegalStateException("Missing required environment variable: ADMIN_PASSWORD");
            }
            UUID id = UUID.randomUUID();
            String passwordHash = passwordEncoder.encode(password);
            jdbcTemplate.update(
                    """
                    INSERT INTO users (id, email, password_hash, name, role)
                    VALUES (?, ?, ?, 'Match Admin', 'admin')
                    ON CONFLICT (email) DO NOTHING
                    """,
                    id, email, passwordHash
            );
            return;
        }

        // Ensure the seeded admin account retains admin privileges without overwriting custom passwords
        Object role = existing.get(0).get("role");
        if (!"admin".equals(role)) {
            jdbcTemplate.update("UPDATE users SET role = 'admin' WHERE id = ?", existing.get(0).get("id"));
        }
    }
}
