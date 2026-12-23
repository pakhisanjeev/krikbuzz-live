package com.krikbuzz.live.service;

import com.krikbuzz.live.ai.AiClient;
import com.krikbuzz.live.model.ModerationResult;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Two-tier abuse moderation for fan chat:
 * - Tier 1: Fast deterministic regex blocklist (English + Hindi/Hinglish slurs, profanity, threats, hate speech)
 * - Tier 2: Gemini AI moderation check for subtle harassment/toxicity
 */
@Service
public class ChatModerationService {

    private static final Pattern TIER1_BLOCKLIST = Pattern.compile(
            "\\b("
                    // English profanity / slurs / harassment
                    + "f[u@*!_]ck(?:ing|er|ed|s)?|shit(?:ty)?|bitch(?:es)?|asshole|bastard|dickhead|motherfucker|"
                    + "cunt|nigger|nigga|faggot|retard(?:ed)?|slut|whore|"
                    // Violent threats
                    + "kill\\s+yourself|kys|i\\s+will\\s+kill\\s+you|die\\s+bitch|bomb\\s+the\\s+stadium|"
                    // Common Hindi / Hinglish abusive slurs
                    + "madarchod|behenchod|bhenchod|bhosdike|bsdk|chutiya|chutiye|harami|kamina|"
                    + "gandu|gaandu|randi|lodu|laude|mc\\s+bc|bkl"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private final AiClient aiClient;

    public ChatModerationService(AiClient aiClient) {
        this.aiClient = aiClient;
    }

    public ModerationResult check(String text) {
        if (text == null || text.isBlank()) {
            return ModerationResult.allow();
        }
        String normalized = text.toLowerCase(Locale.ROOT)
                .replace('@', 'a')
                .replace('0', 'o')
                .replace('1', 'i')
                .replace('3', 'e')
                .replace('$', 's');

        if (TIER1_BLOCKLIST.matcher(text).find() || TIER1_BLOCKLIST.matcher(normalized).find()) {
            return ModerationResult.block("moderation");
        }

        return aiClient.moderateMessage(text);
    }
}
