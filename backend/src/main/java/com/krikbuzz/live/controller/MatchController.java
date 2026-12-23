package com.krikbuzz.live.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.krikbuzz.live.ai.AiClient;
import com.krikbuzz.live.ai.MatchFactSheetService;
import com.krikbuzz.live.cricket.CricketEngine;
import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.model.DeliveryOutcome;
import com.krikbuzz.live.model.MatchRow;
import com.krikbuzz.live.service.AiCommentaryService;
import com.krikbuzz.live.service.MatchService;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches")
public class MatchController {

    private static final Pattern NON_NEG_INT = Pattern.compile("^\\d+$");

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SimulateRequest(DeliveryOutcome outcome) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AskRequest(String question) {}

    private final MatchService matchService;
    private final MatchWebSocketHandler wsHub;
    private final MatchFactSheetService factSheetService;
    private final AiClient aiClient;
    private final AiCommentaryService aiCommentaryService;

    public MatchController(
            MatchService matchService,
            MatchWebSocketHandler wsHub,
            MatchFactSheetService factSheetService,
            AiClient aiClient,
            AiCommentaryService aiCommentaryService
    ) {
        this.matchService = matchService;
        this.wsHub = wsHub;
        this.factSheetService = factSheetService;
        this.aiClient = aiClient;
        this.aiCommentaryService = aiCommentaryService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> listMatches() {
        return ResponseEntity.ok(Map.of("matches", matchService.listMatches()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> getMatch(@PathVariable String id) {
        MatchRow match = matchService.getMatchRow(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Match \"" + id + "\" not found."));
        Map<String, Object> summary = new LinkedHashMap<>(CricketEngine.buildMatchSummary(match));
        summary.put("summaries", aiCommentaryService.getSummaries(id));
        return ResponseEntity.ok(summary);
    }

    @GetMapping("/{id}/balls")
    public ResponseEntity<Map<String, Object>> getBalls(
            @PathVariable String id,
            @RequestParam(value = "since", required = false) String rawSince
    ) {
        int since = 0;
        if (rawSince != null && !rawSince.isEmpty()) {
            String trimmed = rawSince.trim();
            if (!NON_NEG_INT.matcher(trimmed).matches()) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "Query parameter \"since\" must be a non-negative integer."
                );
            }
            since = Integer.parseInt(trimmed);
        }

        if (matchService.getMatchRow(id).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + id + "\" not found.");
        }

        List<BallRecord> balls = matchService.getBallsSince(id, since);
        return ResponseEntity.ok(Map.of("balls", balls));
    }

    @PostMapping("/{id}/simulate")
    public ResponseEntity<Map<String, Object>> simulate(
            @PathVariable String id,
            @RequestBody(required = false) SimulateRequest body
    ) {
        DeliveryOutcome outcome = body != null ? body.outcome() : null;
        Map<String, Object> result = matchService.deliverNextBall(
                id,
                outcome,
                false,
                (ball, match) -> wsHub.broadcastBall(ball)
        );
        return ResponseEntity.ok(result);
    }

    @GetMapping("/{id}/summaries")
    public ResponseEntity<Map<String, Object>> getSummaries(@PathVariable String id) {
        if (matchService.getMatchRow(id).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + id + "\" not found.");
        }
        return ResponseEntity.ok(Map.of("summaries", aiCommentaryService.getSummaries(id)));
    }

    @PostMapping("/{id}/ask")
    public ResponseEntity<Map<String, Object>> askMatch(
            @PathVariable String id,
            @RequestBody(required = false) AskRequest body
    ) {
        String question = body != null && body.question() != null ? body.question().trim() : "";
        if (question.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Field \"question\" is required.");
        }
        if (question.length() > 500) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Question must be at most 500 characters.");
        }

        Map<String, Object> factSheet = factSheetService.buildFactSheet(id);
        String answer = aiClient.askMatch(factSheet, question);
        if (answer == null || answer.isBlank()) {
            answer = MatchFactSheetService.REFUSAL_MESSAGE;
        }
        return ResponseEntity.ok(Map.of("answer", answer));
    }
}
