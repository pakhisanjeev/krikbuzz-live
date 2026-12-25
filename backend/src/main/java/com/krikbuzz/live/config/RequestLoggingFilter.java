package com.krikbuzz.live.config;

import com.krikbuzz.live.service.DemoSimulator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Logs one concise structured line per /api/** request (skipping /api/health to reduce noise)
 * and updates DemoSimulator match activity ONLY on /api/matches/** traffic.
 */
@Component
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    private final DemoSimulator demoSimulator;

    public RequestLoggingFilter(DemoSimulator demoSimulator) {
        this.demoSimulator = demoSimulator;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean isApi = path != null && path.startsWith("/api/");
        boolean isHealth = "/api/health".equals(path);

        if (isMatchActivityPath(path)) {
            demoSimulator.recordMatchActivity();
        }

        if (!isApi || isHealth) {
            filterChain.doFilter(request, response);
            return;
        }

        long startNs = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            log.info("req method={} path={} status={} durationMs={}",
                    request.getMethod(), path, response.getStatus(), durationMs);
        }
    }

    static boolean isMatchActivityPath(String path) {
        return "/api/matches".equals(path) || (path != null && path.startsWith("/api/matches/"));
    }
}
