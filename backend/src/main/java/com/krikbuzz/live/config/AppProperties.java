package com.krikbuzz.live.config;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "krikbuzz")
public class AppProperties {

    private Jwt jwt = new Jwt();
    private Admin admin = new Admin();
    private Simulator simulator = new Simulator();
    private Cors cors = new Cors();
    private Ai ai = new Ai();
    private Redis redis = new Redis();
    private String frontendDist = "";
    private String pgSsl = "";

    public Jwt getJwt() {
        return jwt;
    }

    public void setJwt(Jwt jwt) {
        this.jwt = jwt;
    }

    public Admin getAdmin() {
        return admin;
    }

    public void setAdmin(Admin admin) {
        this.admin = admin;
    }

    public Simulator getSimulator() {
        return simulator;
    }

    public void setSimulator(Simulator simulator) {
        this.simulator = simulator;
    }

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors;
    }

    public Ai getAi() {
        return ai;
    }

    public void setAi(Ai ai) {
        this.ai = ai;
    }

    public Redis getRedis() {
        return redis;
    }

    public void setRedis(Redis redis) {
        this.redis = redis;
    }

    public String getFrontendDist() {
        return frontendDist;
    }

    public void setFrontendDist(String frontendDist) {
        this.frontendDist = frontendDist;
    }

    public String getPgSsl() {
        return pgSsl;
    }

    public void setPgSsl(String pgSsl) {
        this.pgSsl = pgSsl;
    }

    public static class Jwt {
        private String secret = "";
        private String expiresIn = "7d";

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String getExpiresIn() {
            return expiresIn;
        }

        public void setExpiresIn(String expiresIn) {
            this.expiresIn = expiresIn;
        }

        public Duration resolveTtl() {
            String raw = expiresIn == null ? "" : expiresIn.trim().toLowerCase();
            if (raw.isEmpty()) {
                return Duration.ofDays(7);
            }
            try {
                if (raw.endsWith("d")) {
                    return Duration.ofDays(Long.parseLong(raw.substring(0, raw.length() - 1)));
                }
                if (raw.endsWith("h")) {
                    return Duration.ofHours(Long.parseLong(raw.substring(0, raw.length() - 1)));
                }
                if (raw.endsWith("m")) {
                    return Duration.ofMinutes(Long.parseLong(raw.substring(0, raw.length() - 1)));
                }
                if (raw.endsWith("s")) {
                    return Duration.ofSeconds(Long.parseLong(raw.substring(0, raw.length() - 1)));
                }
                return Duration.ofSeconds(Long.parseLong(raw));
            } catch (NumberFormatException ex) {
                return Duration.ofDays(7);
            }
        }
    }

    public static class Admin {
        private String email = "admin@krikbuzz.live";
        private String password = "";

        public String getEmail() {
            return email == null ? "admin@krikbuzz.live" : email.trim().toLowerCase();
        }

        public void setEmail(String email) {
            this.email = email;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class Simulator {
        private boolean enabled = true;
        private long intervalMs = 2500L;
        private String matchId = "demo";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getIntervalMs() {
            return intervalMs > 0 ? intervalMs : 2500L;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public String getMatchId() {
            return matchId;
        }

        public void setMatchId(String matchId) {
            this.matchId = matchId;
        }
    }

    public static class Cors {
        private String origins = "";

        public String getOrigins() {
            return origins;
        }

        public void setOrigins(String origins) {
            this.origins = origins;
        }

        public List<String> getOriginList() {
            if (origins == null || origins.isBlank()) {
                return List.of();
            }
            return Arrays.stream(origins.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
        }
    }

    public static class Ai {
        private String apiKey = "";
        private String model = "gemini-3.5-flash-lite";
        private boolean enabled = true;
        private int maxCallsPerMinute = 20;
        private long commentaryTimeoutMs = 4000L;
        private long moderationTimeoutMs = 3000L;
        private long askTimeoutMs = 5000L;

        public String getApiKey() {
            return apiKey == null ? "" : apiKey.trim();
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return (model == null || model.isBlank()) ? "gemini-3.5-flash-lite" : model.trim();
        }

        public void setModel(String model) {
            this.model = model;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxCallsPerMinute() {
            return Math.max(1, maxCallsPerMinute);
        }

        public void setMaxCallsPerMinute(int maxCallsPerMinute) {
            this.maxCallsPerMinute = maxCallsPerMinute;
        }

        public long getCommentaryTimeoutMs() {
            return Math.max(500L, commentaryTimeoutMs);
        }

        public void setCommentaryTimeoutMs(long commentaryTimeoutMs) {
            this.commentaryTimeoutMs = commentaryTimeoutMs;
        }

        public long getModerationTimeoutMs() {
            return Math.max(500L, moderationTimeoutMs);
        }

        public void setModerationTimeoutMs(long moderationTimeoutMs) {
            this.moderationTimeoutMs = moderationTimeoutMs;
        }

        public long getAskTimeoutMs() {
            return Math.max(1000L, askTimeoutMs);
        }

        public void setAskTimeoutMs(long askTimeoutMs) {
            this.askTimeoutMs = askTimeoutMs;
        }
    }

    public static class Redis {
        private String url = "";
        private String channel = "krikbuzz:match:events";

        public String getUrl() {
            return url == null ? "" : url.trim();
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getChannel() {
            return (channel == null || channel.isBlank()) ? "krikbuzz:match:events" : channel.trim();
        }

        public void setChannel(String channel) {
            this.channel = channel;
        }
    }
}
