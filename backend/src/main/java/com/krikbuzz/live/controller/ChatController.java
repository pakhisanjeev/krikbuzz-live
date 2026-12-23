package com.krikbuzz.live.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.ChatMessageRecord;
import com.krikbuzz.live.model.UserRecord;
import com.krikbuzz.live.service.ChatService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches/{id}/chat")
public class ChatController {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PostChatRequest(String text) {}

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping
    public ResponseEntity<ChatMessageRecord> postMessage(
            @PathVariable String id,
            @RequestBody(required = false) PostChatRequest body,
            Authentication authentication
    ) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UserRecord user)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Authentication required.");
        }
        String text = body != null ? body.text() : null;
        ChatMessageRecord saved = chatService.postMessage(id, user, text);
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> getMessages(
            @PathVariable String id,
            @RequestParam(value = "limit", defaultValue = "50") int limit
    ) {
        List<ChatMessageRecord> messages = chatService.getRecentMessages(id, limit);
        return ResponseEntity.ok(Map.of("messages", messages));
    }
}
