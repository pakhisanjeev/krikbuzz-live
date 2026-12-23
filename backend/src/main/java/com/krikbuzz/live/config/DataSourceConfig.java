package com.krikbuzz.live.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Auto-configures HikariCP from Neon/PostgreSQL DATABASE_URL (postgresql://user:pass@host/db?sslmode=require...)
 * or standard jdbc:postgresql:// URLs with zero manual edits to .env.
 */
@Configuration
public class DataSourceConfig {

    @Bean
    public DataSource dataSource(Environment environment) {
        String rawUrl = environment.getProperty("DATABASE_URL");
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalStateException("Missing required environment variable: DATABASE_URL");
        }
        String pgSsl = environment.getProperty("PG_SSL", "");

        HikariConfig config = buildHikariConfig(rawUrl.trim(), pgSsl.trim());
        return new HikariDataSource(config);
    }

    static HikariConfig buildHikariConfig(String rawUrl, String pgSslOverride) {
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("krikbuzz-hikari");
        hikari.setDriverClassName("org.postgresql.Driver");
        hikari.setMaximumPoolSize(15);
        hikari.setMinimumIdle(2);
        hikari.setIdleTimeout(30_000L);
        hikari.setConnectionTimeout(20_000L);
        hikari.setMaxLifetime(1_200_000L);

        if (rawUrl.startsWith("jdbc:postgresql://")) {
            hikari.setJdbcUrl(rawUrl);
            return hikari;
        }

        if (!rawUrl.startsWith("postgresql://") && !rawUrl.startsWith("postgres://")) {
            throw new IllegalArgumentException(
                    "DATABASE_URL must start with postgresql://, postgres://, or jdbc:postgresql://"
            );
        }

        URI uri = URI.create(rawUrl);
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("DATABASE_URL is missing a host.");
        }
        int port = uri.getPort();
        String path = uri.getPath();
        if (path == null || path.isBlank() || path.equals("/")) {
            throw new IllegalArgumentException("DATABASE_URL is missing a database name.");
        }

        String rawUserInfo = uri.getRawUserInfo();
        if (rawUserInfo != null && !rawUserInfo.isEmpty()) {
            int colon = rawUserInfo.indexOf(':');
            if (colon >= 0) {
                hikari.setUsername(decode(rawUserInfo.substring(0, colon)));
                hikari.setPassword(decode(rawUserInfo.substring(colon + 1)));
            } else {
                hikari.setUsername(decode(rawUserInfo));
            }
        }

        Map<String, String> params = parseQueryParams(uri.getRawQuery());

        // Map Neon's snake_case channel_binding to pgjdbc's camelCase channelBinding
        String channelBinding = params.remove("channel_binding");
        if (channelBinding != null && !channelBinding.isBlank()) {
            params.putIfAbsent("channelBinding", channelBinding);
        }

        String lowerHost = host.toLowerCase(Locale.ROOT);
        boolean isLocal = lowerHost.equals("localhost") || lowerHost.equals("127.0.0.1") || lowerHost.equals("::1");

        if ("false".equalsIgnoreCase(pgSslOverride)) {
            params.put("sslmode", "disable");
        } else if ("true".equalsIgnoreCase(pgSslOverride)) {
            params.putIfAbsent("sslmode", "require");
        } else if (!isLocal) {
            params.putIfAbsent("sslmode", "require");
        }

        StringBuilder jdbc = new StringBuilder("jdbc:postgresql://").append(host);
        if (port > 0) {
            jdbc.append(':').append(port);
        }
        jdbc.append(path);

        if (!params.isEmpty()) {
            StringJoiner joiner = new StringJoiner("&", "?", "");
            for (Map.Entry<String, String> entry : params.entrySet()) {
                joiner.add(encode(entry.getKey()) + "=" + encode(entry.getValue()));
            }
            jdbc.append(joiner);
        }

        hikari.setJdbcUrl(jdbc.toString());
        return hikari;
    }

    private static Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                params.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
            } else {
                params.put(decode(pair), "");
            }
        }
        return params;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
