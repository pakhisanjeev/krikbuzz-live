package com.krikbuzz.live.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.model.UserRecord;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/**
 * Standard RFC 7519 HS256 JWT service using JCA HmacSHA256.
 * Accepts secrets of any non-empty length (RFC 2104 compliant, matching Node jsonwebtoken)
 * so existing .env secrets work without modification.
 */
@Service
public class JwtService {

    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final String HMAC_ALG = "HmacSHA256";
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final byte[] secretBytes;
    private final long ttlSeconds;
    private final ObjectMapper objectMapper;

    public JwtService(AppProperties properties, ObjectMapper objectMapper) {
        String secret = properties.getJwt().getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("Missing required environment variable: JWT_SECRET");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = Math.max(60L, properties.getJwt().resolveTtl().toSeconds());
        this.objectMapper = objectMapper;
    }

    public String sign(UserRecord user) {
        try {
            long now = Instant.now().getEpochSecond();
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("sub", user.id());
            claims.put("email", user.email());
            claims.put("name", user.name());
            claims.put("role", user.role());
            claims.put("iat", now);
            claims.put("exp", now + ttlSeconds);

            String headerB64 = URL_ENCODER.encodeToString(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
            String payloadB64 = URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(claims));
            String signingInput = headerB64 + "." + payloadB64;
            byte[] signature = hmacSha256(signingInput.getBytes(StandardCharsets.UTF_8));
            return signingInput + "." + URL_ENCODER.encodeToString(signature);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign JWT token.", ex);
        }
    }

    public UserRecord verify(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Empty token.");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw new IllegalArgumentException("Malformed JWT.");
        }
        try {
            Map<String, Object> header = objectMapper.readValue(URL_DECODER.decode(parts[0]), MAP_TYPE);
            if (!"HS256".equals(header.get("alg"))) {
                throw new IllegalArgumentException("Unsupported JWT algorithm.");
            }

            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput.getBytes(StandardCharsets.UTF_8));
            byte[] actualSig = URL_DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                throw new IllegalArgumentException("Invalid JWT signature.");
            }

            Map<String, Object> claims = objectMapper.readValue(URL_DECODER.decode(parts[1]), MAP_TYPE);
            Object expObj = claims.get("exp");
            if (expObj instanceof Number expNum) {
                if (Instant.now().getEpochSecond() >= expNum.longValue()) {
                    throw new IllegalArgumentException("JWT expired.");
                }
            }

            String id = asString(claims.get("sub"));
            String email = asString(claims.get("email"));
            String name = asString(claims.get("name"));
            String role = asString(claims.get("role"));
            if (id == null || role == null) {
                throw new IllegalArgumentException("JWT missing required claims.");
            }
            return new UserRecord(id, email, name, role);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid JWT token.", ex);
        }
    }

    private byte[] hmacSha256(byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance(HMAC_ALG);
        mac.init(new SecretKeySpec(secretBytes, HMAC_ALG));
        return mac.doFinal(data);
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : null;
    }
}
