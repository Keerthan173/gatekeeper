package in.keer.gatekeeper.gateway.service;

import in.keer.gatekeeper.gateway.dto.GatewayRoute;
import in.keer.gatekeeper.gateway.exception.GatewayPolicyException;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Makes POST requests safe to retry.
 *
 * First request with a key  -> claims the key in Redis, request goes to the target.
 * Same key, same request    -> stored response is replayed, target is not called again.
 * Same key, different body  -> rejected (422).
 * Same key while first one is still running -> rejected (409).
 */
@Slf4j
@Service
public class IdempotencyService {

    private static final Duration IN_PROGRESS_TTL = Duration.ofMinutes(2);
    private static final Duration COMPLETED_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public IdempotencyService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public enum Type { PROCEED, REPLAY, IN_PROGRESS, KEY_REUSED }

    @Getter
    @AllArgsConstructor
    public static class Decision {
        private final Type type;
        private final StoredResponse stored;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class StoredResponse {
        private String state;           // IN_PROGRESS or COMPLETED
        private String fingerprint;
        private int status;
        private Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>();
        private String bodyBase64;

        public byte[] bodyBytes() {
            return bodyBase64 == null ? new byte[0] : Base64.getDecoder().decode(bodyBase64);
        }
    }

    public String redisKey(GatewayRoute route, String clientKey) {
        return "gateway:idem:" + route.getOrganizationId() + ":" + route.getRouteId() + ":" + clientKey;
    }

    // Same method + URL + body => same fingerprint
    public String fingerprint(String method, String path, String query, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((method + "|" + path + "|" + (query == null ? "" : query) + "|")
                    .getBytes(StandardCharsets.UTF_8));
            digest.update(body);
            return HexFormat.of().formatHex(digest.digest());
        }
        catch(Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public Decision begin(String key, String fingerprint) {
        try {
            StoredResponse pending = new StoredResponse();
            pending.setState("IN_PROGRESS");
            pending.setFingerprint(fingerprint);

            // Atomic "set if absent": only one concurrent request can claim the key
            Boolean claimed = redisTemplate.opsForValue()
                    .setIfAbsent(key, objectMapper.writeValueAsString(pending), IN_PROGRESS_TTL);

            if(Boolean.TRUE.equals(claimed)) {
                return new Decision(Type.PROCEED, null);
            }

            String existing = redisTemplate.opsForValue().get(key);

            if(existing == null) {
                // Key expired between the two calls. Treat as busy; client can retry.
                return new Decision(Type.IN_PROGRESS, null);
            }

            StoredResponse stored = objectMapper.readValue(existing, StoredResponse.class);

            if(!fingerprint.equals(stored.getFingerprint())) {
                return new Decision(Type.KEY_REUSED, null);
            }
            if("COMPLETED".equals(stored.getState())) {
                return new Decision(Type.REPLAY, stored);
            }
            return new Decision(Type.IN_PROGRESS, null);
        }
        catch(Exception exception) {
            log.error("Idempotency check failed", exception);
            throw new GatewayPolicyException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Idempotency check is temporarily unavailable", "POLICY_UNAVAILABLE");
        }
    }

    // Save the target's response so the same key can replay it
    public void complete(String key, String fingerprint, int status, HttpHeaders headers, byte[] body) {
        try {
            StoredResponse stored = new StoredResponse();
            stored.setState("COMPLETED");
            stored.setFingerprint(fingerprint);
            stored.setStatus(status);

            Map<String, List<String>> copiedHeaders = new LinkedHashMap<String, List<String>>();
            headers.forEach((name, values) -> copiedHeaders.put(name, new ArrayList<String>(values)));
            stored.setHeaders(copiedHeaders);
            stored.setBodyBase64(Base64.getEncoder().encodeToString(body));

            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(stored), COMPLETED_TTL);
        }
        catch(Exception exception) {
            // The request already ran. Do not fail it; just allow a later retry to run again.
            log.error("Could not store idempotent response", exception);
            release(key);
        }
    }

    // Used when the request failed (timeout, 5xx) so the client may retry with the same key
    public void release(String key) {
        try {
            redisTemplate.delete(key);
        }
        catch(Exception exception) {
            log.error("Could not release idempotency key", exception);
        }
    }
}