package com.krikbuzz.live.config;

import static org.junit.jupiter.api.Assertions.*;

import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.Test;

class DataSourceConfigTest {

    @Test
    void parsesNeonPostgresUrlWithSslAndChannelBinding() {
        String url = "postgresql://neon_user:p%40ss%3Aword@ep-example.ap-southeast-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require";
        HikariConfig config = DataSourceConfig.buildHikariConfig(url, "");

        assertEquals("neon_user", config.getUsername());
        assertEquals("p@ss:word", config.getPassword());
        assertTrue(config.getJdbcUrl().startsWith("jdbc:postgresql://ep-example.ap-southeast-1.aws.neon.tech/neondb?"));
        assertTrue(config.getJdbcUrl().contains("sslmode=require"));
        assertTrue(config.getJdbcUrl().contains("channelBinding=require"));
        assertFalse(config.getJdbcUrl().contains("channel_binding="));
    }

    @Test
    void respectsPgSslDisableOverride() {
        String url = "postgresql://postgres:secret@localhost:5432/krikbuzz";
        HikariConfig config = DataSourceConfig.buildHikariConfig(url, "false");

        assertTrue(config.getJdbcUrl().startsWith("jdbc:postgresql://localhost:5432/krikbuzz?"));
        assertTrue(config.getJdbcUrl().contains("sslmode=disable"));
    }

    @Test
    void passesThroughJdbcUrlUnchanged() {
        String url = "jdbc:postgresql://db.example.com:5432/krikbuzz?sslmode=require";
        HikariConfig config = DataSourceConfig.buildHikariConfig(url, "");
        assertEquals(url, config.getJdbcUrl());
    }
}
