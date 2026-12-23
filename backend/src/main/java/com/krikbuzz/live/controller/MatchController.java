package com.krikbuzz.live.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.model.DeliveryOutcome;
import com.krikbuzz.live.service.MatchService;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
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

    private final MatchService matchService;
    private final MatchWebSocketHandler wsHub;

    public MatchController(MatchService matchService, MatchWebSocketHandler wsHub) {
        this.matchService = matchService;
        this.wsHub = wsHub;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> listMatches() {
        return ResponseEntity.ok(Map.of("matches", matchService.listMatches()));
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
                (ball, match) -> wsHub.broadcastBall(ball)
        );
        return ResponseEntity.ok(result);
    }
}
