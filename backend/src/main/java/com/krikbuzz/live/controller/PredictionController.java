package com.krikbuzz.live.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.LeaderboardEntry;
import com.krikbuzz.live.model.PredictionRecord;
import com.krikbuzz.live.model.UserRecord;
import com.krikbuzz.live.service.MatchService;
import com.krikbuzz.live.service.PredictionService;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches/{id}")
public class PredictionController {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreatePredictionRequest(Integer innings, Integer over, String bucket) {}

    private final PredictionService predictionService;
    private final MatchService matchService;

    public PredictionController(PredictionService predictionService, MatchService matchService) {
        this.predictionService = predictionService;
        this.matchService = matchService;
    }

    @PostMapping("/predictions")
    public ResponseEntity<PredictionRecord> createPrediction(
            @PathVariable String id,
            @RequestBody(required = false) CreatePredictionRequest body,
            Authentication authentication
    ) {
        UserRecord user = requireUser(authentication);
        if (body == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Prediction request body is required.");
        }
        PredictionRecord created = predictionService.createPrediction(
                id,
                user.id(),
                body.innings(),
                body.over(),
                body.bucket()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/predictions/me")
    public ResponseEntity<Map<String, Object>> getMyPredictions(
            @PathVariable String id,
            Authentication authentication
    ) {
        UserRecord user = requireUser(authentication);
        if (matchService.getMatchRow(id).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + id + "\" not found.");
        }
        List<PredictionRecord> predictions = predictionService.getUserPredictions(id, user.id());
        return ResponseEntity.ok(Map.of("predictions", predictions));
    }

    @GetMapping("/leaderboard")
    public ResponseEntity<Map<String, Object>> getLeaderboard(@PathVariable String id) {
        if (matchService.getMatchRow(id).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + id + "\" not found.");
        }
        List<LeaderboardEntry> leaderboard = predictionService.getLeaderboard(id);
        return ResponseEntity.ok(Map.of("leaderboard", leaderboard));
    }

    private static UserRecord requireUser(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof UserRecord user)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Authentication required.");
        }
        return user;
    }
}
