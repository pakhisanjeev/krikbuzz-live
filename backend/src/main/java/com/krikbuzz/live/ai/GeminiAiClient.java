package com.krikbuzz.live.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.model.ModerationResult;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Gemini REST API implementation of AiClient using Java 21 HttpClient.
 * Hardened for Render 512 MB Free Tier:
 * - Default model: gemini-3.5-flash-lite (overridable via GEMINI_MODEL)
 * - No unsupported frequencyPenalty / presencePenalty fields
 * - Strict 3s connect timeout & max 5s request timeout
 * - Per-minute sliding-window quota cap
 * - Lightweight circuit breaker: 3 consecutive failures -> open for 30s -> auto-closes
 * - Logs concise non-2xx body snippet without ever logging API keys
 */
@Component
public class GeminiAiClient implements AiClient {

    public static final int CIRCUIT_FAILURE_THRESHOLD = 3;
    public static final long CIRCUIT_OPEN_DURATION_MS = 30_000L;
    private static final long WINDOW_MS = 60_000L;
    private static final long MAX_REQUEST_TIMEOUT_MS = 5_000L;
    private static final int MAX_ERROR_SNIPPET_LEN = 200;
    private static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/";

    private static final Logger log = LoggerFactory.getLogger(GeminiAiClient.class);

    private final AppProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String baseUrl;
    private final LongSupplier clockMs;
    private final Deque<Long> callTimestamps = new ArrayDeque<>();
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicLong circuitOpenUntilEpochMs = new AtomicLong(0L);

    @Autowired
    public GeminiAiClient(AppProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, DEFAULT_BASE_URL, System::currentTimeMillis);
    }

    GeminiAiClient(
            AppProperties properties,
            ObjectMapper objectMapper,
            String baseUrl,
            LongSupplier clockMs
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    public boolean isCircuitOpen() {
        return clockMs.getAsLong() < circuitOpenUntilEpochMs.get();
    }

    public int getConsecutiveFailures() {
        return consecutiveFailures.get();
    }

    @Override
    public String generateCommentary(Map<String, Object> ballContext) {
        String fallback = buildFallbackCommentary(ballContext);
        if (!canInvokeGemini()) {
            return fallback;
        }
        try {
            String contextJson = objectMapper.writeValueAsString(ballContext);
            String system = "You are a crisp T20 cricket commentator. Write ONE vivid sentence (max 22 words) "
                    + "strictly describing the provided ball event JSON. Do not invent facts or players.";
            String result = callGemini(system, "Ball event JSON:\n" + contextJson,
                    properties.getAi().getCommentaryTimeoutMs(), 60);
            if (result != null && !result.isBlank()) {
                return cleanSingleLine(result);
            }
        } catch (Exception ex) {
            recordFailure();
            log.warn("[ai] Commentary generation fell back: {}", ex.getClass().getSimpleName());
        }
        return fallback;
    }

    @Override
    public List<String> generateInningsSummary(Map<String, Object> factSheet, int innings) {
        List<String> fallback = MatchFactSheetService.buildFallbackSummary(factSheet, innings);
        if (!canInvokeGemini()) {
            return fallback;
        }
        try {
            String sheetJson = objectMapper.writeValueAsString(factSheet);
            String system = "You are a cricket analyst. Return EXACTLY 3 concise bullet highlights (one per line, "
                    + "no numbering or markdown bullets) summarizing innings " + innings
                    + " using ONLY facts and numbers in the JSON. Never invent stats.";
            String result = callGemini(system, "Match Fact Sheet JSON:\n" + sheetJson,
                    properties.getAi().getAskTimeoutMs(), 180);
            if (result != null && !result.isBlank()) {
                List<String> bullets = result.lines()
                        .map(line -> line.replaceFirst("^[\\s•*\\-\\d.]+", "").trim())
                        .filter(line -> !line.isEmpty())
                        .limit(3)
                        .toList();
                if (bullets.size() == 3) {
                    return bullets;
                }
            }
        } catch (Exception ex) {
            recordFailure();
            log.warn("[ai] Innings summary generation fell back: {}", ex.getClass().getSimpleName());
        }
        return fallback;
    }

    @Override
    public ModerationResult moderateMessage(String text) {
        if (!canInvokeGemini()) {
            return ModerationResult.allow();
        }
        try {
            String system = "You are a strict chat safety moderator for a live sports app. "
                    + "Reply with ONLY 'ALLOW' or 'BLOCK' (no explanation). "
                    + "Reply BLOCK if the message contains harassment, hate speech, slurs, profanity, "
                    + "threats, doxxing, or severe abuse in English, Hindi, or Hinglish. "
                    + "Friendly banter and cricket cheering must be ALLOW.";
            String result = callGemini(system, "Message: " + text,
                    properties.getAi().getModerationTimeoutMs(), 8);
            if (result != null && result.trim().toUpperCase(Locale.ROOT).startsWith("BLOCK")) {
                return ModerationResult.block("moderation");
            }
        } catch (Exception ex) {
            recordFailure();
            log.warn("[ai] Moderation check failed open: {}", ex.getClass().getSimpleName());
        }
        return ModerationResult.allow();
    }

    @Override
    public String askMatch(Map<String, Object> factSheet, String question) {
        String fallback = MatchFactSheetService.buildFallbackAnswer(factSheet, question);
        if (!canInvokeGemini()) {
            return fallback;
        }
        try {
            String sheetJson = objectMapper.writeValueAsString(factSheet);
            String system = "You are Krikbuzz Live's strictly grounded match assistant. "
                    + "Answer the user's question concisely (1-2 sentences) using ONLY facts and numbers "
                    + "explicitly present in the provided Match Fact Sheet JSON. "
                    + "NEVER invent, guess, or extrapolate numbers or outcomes. "
                    + "If the question asks about anything NOT present in the Fact Sheet JSON "
                    + "(such as weather, pitch report, players not listed, historical matches, records, "
                    + "or predicting future results), explicitly refuse by saying: "
                    + "\"That information is not available in the stored match data.\"";
            String userPrompt = "Match Fact Sheet JSON:\n" + sheetJson + "\n\nQuestion: " + question;
            String result = callGemini(system, userPrompt, properties.getAi().getAskTimeoutMs(), 180);
            if (result != null && !result.isBlank()) {
                return result.trim();
            }
        } catch (Exception ex) {
            recordFailure();
            log.warn("[ai] Ask-the-match fell back: {}", ex.getClass().getSimpleName());
        }
        return fallback;
    }

    public static String buildFallbackCommentary(Map<String, Object> ctx) {
        String batter = String.valueOf(ctx.getOrDefault("batter", "Batter"));
        String bowler = String.valueOf(ctx.getOrDefault("bowler", "Bowler"));
        String overDisplay = String.valueOf(ctx.getOrDefault("overDisplay", "0.0"));
        String eventTag = String.valueOf(ctx.getOrDefault("eventTag", "DOT"));
        int runsTotal = asInt(ctx.get("runsTotal"));
        String wicketType = ctx.get("wicketType") != null ? String.valueOf(ctx.get("wicketType")) : "out";

        return switch (eventTag) {
            case "SIX" -> overDisplay + " " + bowler + " to " + batter + ": MASSIVE SIX! Clean strike for 6 runs.";
            case "FOUR" -> overDisplay + " " + bowler + " to " + batter + ": FOUR! Timed crisply to the boundary.";
            case "WICKET" -> overDisplay + " " + bowler + " to " + batter + ": WICKET (" + wicketType + ")! Big breakthrough.";
            case "WIDE" -> overDisplay + " " + bowler + ": Wide ball, " + runsTotal + " extra run(s) added.";
            case "NO_BALL" -> overDisplay + " " + bowler + " to " + batter + ": No ball! " + runsTotal + " total run(s) off it.";
            case "BYE" -> overDisplay + " " + bowler + " to " + batter + ": " + runsTotal + " bye(s) sneaked through.";
            case "LEG_BYE" -> overDisplay + " " + bowler + " to " + batter + ": " + runsTotal + " leg bye(s) off the pad.";
            case "DOT" -> overDisplay + " " + bowler + " to " + batter + ": Tight dot ball, no run scored.";
            default -> overDisplay + " " + bowler + " to " + batter + ": " + runsTotal + " run(s) added to the total.";
        };
    }

    private boolean canInvokeGemini() {
        AppProperties.Ai ai = properties.getAi();
        if (!ai.isEnabled() || ai.getApiKey().isEmpty()) {
            return false;
        }
        if (isCircuitOpen()) {
            return false;
        }
        return tryAcquireQuotaSlot(ai.getMaxCallsPerMinute());
    }

    private void recordSuccess() {
        consecutiveFailures.set(0);
        circuitOpenUntilEpochMs.set(0L);
    }

    private void recordFailure() {
        int count = consecutiveFailures.incrementAndGet();
        if (count >= CIRCUIT_FAILURE_THRESHOLD) {
            circuitOpenUntilEpochMs.set(clockMs.getAsLong() + CIRCUIT_OPEN_DURATION_MS);
            log.warn("[ai] Gemini circuit breaker OPEN for {}s after {} consecutive failures",
                    CIRCUIT_OPEN_DURATION_MS / 1000L, count);
        }
    }

    private synchronized boolean tryAcquireQuotaSlot(int maxPerMinute) {
        long now = clockMs.getAsLong();
        long cutoff = now - WINDOW_MS;
        while (!callTimestamps.isEmpty() && callTimestamps.peekFirst() <= cutoff) {
            callTimestamps.pollFirst();
        }
        if (callTimestamps.size() >= maxPerMinute) {
            return false;
        }
        callTimestamps.addLast(now);
        return true;
    }

    private String callGemini(String systemInstruction, String userContent, long timeoutMs, int maxOutputTokens)
            throws Exception {
        AppProperties.Ai ai = properties.getAi();
        String apiKey = ai.getApiKey();
        String model = ai.getModel();
        String encodedModel = URLEncoder.encode(model, StandardCharsets.UTF_8);
        String encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
        URI uri = URI.create(baseUrl + encodedModel + ":generateContent?key=" + encodedKey);

        Map<String, Object> sysMap = new LinkedHashMap<>();
        sysMap.put("parts", List.of(Map.of("text", systemInstruction)));

        Map<String, Object> contentMap = new LinkedHashMap<>();
        contentMap.put("role", "user");
        contentMap.put("parts", List.of(Map.of("text", userContent)));

        // Deliberately omit frequencyPenalty and presencePenalty (unsupported on gemini-3.5-flash-lite)
        Map<String, Object> genConfig = new LinkedHashMap<>();
        genConfig.put("temperature", 0.2);
        genConfig.put("maxOutputTokens", maxOutputTokens);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("systemInstruction", sysMap);
        payload.put("contents", List.of(contentMap));
        payload.put("generationConfig", genConfig);

        long boundedTimeoutMs = Math.max(500L, Math.min(MAX_REQUEST_TIMEOUT_MS, timeoutMs));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(boundedTimeoutMs))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            recordFailure();
            log.warn("[ai] Gemini HTTP status {} model={} body={}",
                    response.statusCode(), model, sanitizeErrorSnippet(response.body(), apiKey));
            return null;
        }

        recordSuccess();

        JsonNode root = objectMapper.readTree(response.body());
        JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
        if (!parts.isArray() || parts.isEmpty()) {
            return null;
        }
        List<String> texts = new ArrayList<>();
        for (JsonNode part : parts) {
            String t = part.path("text").asText("");
            if (!t.isEmpty()) {
                texts.add(t);
            }
        }
        return String.join(" ", texts).trim();
    }

    private static String sanitizeErrorSnippet(String body, String apiKey) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String sanitized = body.replaceAll("[\\r\\n]+", " ").trim();
        if (apiKey != null && !apiKey.isEmpty()) {
            sanitized = sanitized.replace(apiKey, "[REDACTED]");
        }
        if (sanitized.length() > MAX_ERROR_SNIPPET_LEN) {
            return sanitized.substring(0, MAX_ERROR_SNIPPET_LEN) + "...";
        }
        return sanitized;
    }

    private static String cleanSingleLine(String text) {
        String single = text.replaceAll("\\s+", " ").trim();
        if (single.length() > 240) {
            return single.substring(0, 237) + "...";
        }
        return single;
    }

    private static int asInt(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}
