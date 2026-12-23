package com.krikbuzz.live.controller;

import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.config.WebConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Ensures GET / serves the built frontend index.html on the same origin.
 * Nested SPA routes are handled by PathResourceResolver in WebConfig.
 */
@Controller
public class SpaFallbackController {

    private final AppProperties properties;

    public SpaFallbackController(AppProperties properties) {
        this.properties = properties;
    }

    @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> index() throws IOException {
        Path distDir = WebConfig.resolveFrontendDist(properties.getFrontendDist());
        if (distDir != null) {
            Path indexFile = distDir.resolve("index.html");
            if (Files.isRegularFile(indexFile)) {
                return ResponseEntity.ok()
                        .contentType(MediaType.TEXT_HTML)
                        .body(Files.readString(indexFile, StandardCharsets.UTF_8));
            }
        }

        ClassPathResource classpathIndex = new ClassPathResource("static/index.html");
        if (classpathIndex.exists()) {
            try (InputStream in = classpathIndex.getInputStream()) {
                return ResponseEntity.ok()
                        .contentType(MediaType.TEXT_HTML)
                        .body(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body("<h1>Krikbuzz Live API</h1><p>Frontend build not found yet. Run <code>node frontend/build.js</code>.</p>");
    }
}
