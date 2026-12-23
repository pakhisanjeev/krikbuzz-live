package com.krikbuzz.live.ai;

import com.krikbuzz.live.model.ModerationResult;
import java.util.List;
import java.util.Map;

/**
 * Clean abstraction over the LLM provider (Gemini) so tests can mock/swap it deterministically.
 */
public interface AiClient {

    String generateCommentary(Map<String, Object> ballContext);

    List<String> generateInningsSummary(Map<String, Object> factSheet, int innings);

    ModerationResult moderateMessage(String text);

    String askMatch(Map<String, Object> factSheet, String question);
}
