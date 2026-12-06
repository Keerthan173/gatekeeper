package in.keer.gatekeeper.gateway.service;

import in.keer.gatekeeper.gateway.dto.GatewayErrorResponse;
import in.keer.gatekeeper.gateway.dto.GatewayRoute;
import in.keer.gatekeeper.gateway.event.AccessEventPublisher;
import in.keer.gatekeeper.gateway.exception.GatewayPolicyException;
import in.keer.gatekeeper.gateway.model.AccessEvent;
import in.keer.gatekeeper.gateway.model.CompiledRoute;
import in.keer.gatekeeper.gateway.model.RateLimitResult;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * The data plane. For every request it runs, in order:
 * route match -> allowed method -> rate limit -> idempotency -> forward to target.
 * Every request, successful or not, is published as an access event for Analytics.
 */
@Slf4j
@Service
public class GatewayService {

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final RouteRegistry routeRegistry;
    private final ObjectMapper objectMapper;
    private final RateLimitService rateLimitService;
    private final IdempotencyService idempotencyService;
    private final ProxyService proxyService;
    private final AccessEventPublisher accessEventPublisher;

    public GatewayService(RouteRegistry routeRegistry, ObjectMapper objectMapper,
                          RateLimitService rateLimitService, IdempotencyService idempotencyService,
                          ProxyService proxyService, AccessEventPublisher accessEventPublisher) {
        this.routeRegistry = routeRegistry;
        this.objectMapper = objectMapper;
        this.rateLimitService = rateLimitService;
        this.idempotencyService = idempotencyService;
        this.proxyService = proxyService;
        this.accessEventPublisher = accessEventPublisher;
    }

    // What happened to the request, collected for the access event
    private static class Trace {
        private GatewayRoute route;
        private String outcome = "PROXIED";
        private boolean rateLimited;
    }

    public ResponseEntity<byte[]> handle(HttpServletRequest request) {
        long startedAt = System.nanoTime();
        String correlationId = correlationId(request);
        Trace trace = new Trace();
        ResponseEntity<byte[]> response;

        try {
            response = process(request, correlationId, trace);
        }
        catch(GatewayPolicyException exception) {
            trace.outcome = exception.getOutcome();
            response = error(exception.getStatus(), exception.getMessage(), correlationId, null);
        }
        catch(Exception exception) {
            log.error("Gateway failed to process request", exception);
            trace.outcome = "GATEWAY_ERROR";
            response = error(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Gateway failed to process the request", correlationId, null);
        }

        long latencyMs = (System.nanoTime() - startedAt) / 1_000_000;

        accessEventPublisher.publish(new AccessEvent(
                UUID.randomUUID().toString(),
                trace.route == null ? null : trace.route.getOrganizationId(),
                trace.route == null ? null : trace.route.getRouteId(),
                request.getMethod(),
                request.getRequestURI(),
                response.getStatusCode().value(),
                trace.outcome,
                latencyMs,
                trace.rateLimited,
                request.getRemoteAddr(),
                correlationId,
                Instant.now().toString()));

        return response;
    }

    private ResponseEntity<byte[]> process(HttpServletRequest request, String correlationId, Trace trace) {

        // 1. Route matching
        Optional<CompiledRoute> matchedRoute = routeRegistry.find(request.getRequestURI());

        if(!matchedRoute.isPresent()) {
            trace.outcome = "ROUTE_NOT_FOUND";
            return error(HttpStatus.NOT_FOUND, "No active route matches this request", correlationId, null);
        }

        GatewayRoute route = matchedRoute.get().getGatewayRoute();
        trace.route = route;
        String method = request.getMethod();

        // 2. Allowed methods
        if(!route.getAllowedMethods().contains(method)) {
            trace.outcome = "METHOD_NOT_ALLOWED";

            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.ALLOW, String.join(", ", route.getAllowedMethods()));

            return error(HttpStatus.METHOD_NOT_ALLOWED, "HTTP method is not allowed for this route",
                    correlationId, headers);
        }

        // 3. Rate limiting
        RateLimitResult rateLimit = rateLimitService.check(route, request.getRemoteAddr());
        HttpHeaders policyHeaders = rateLimitHeaders(rateLimit);

        if(!rateLimit.isAllowed()) {
            trace.rateLimited = true;
            trace.outcome = "RATE_LIMITED";
            policyHeaders.set(HttpHeaders.RETRY_AFTER, String.valueOf(rateLimit.getRetryAfterSeconds()));

            return error(HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded", correlationId, policyHeaders);
        }

        byte[] body = readBody(request);

        // 4. Idempotency (only for POST on routes where it is enabled)
        boolean idempotent = route.isIdempotencyEnabled() && "POST".equals(method);
        String idempotencyKey = null;
        String fingerprint = null;

        if(idempotent) {
            String clientKey = request.getHeader(IDEMPOTENCY_HEADER);

            if(clientKey == null || clientKey.trim().isEmpty()) {
                trace.outcome = "IDEMPOTENCY_KEY_MISSING";
                return error(HttpStatus.BAD_REQUEST, "Idempotency-Key header is required for this route",
                        correlationId, policyHeaders);
            }

            idempotencyKey = idempotencyService.redisKey(route, clientKey.trim());
            fingerprint = idempotencyService.fingerprint(method, request.getRequestURI(),
                    request.getQueryString(), body);

            IdempotencyService.Decision decision = idempotencyService.begin(idempotencyKey, fingerprint);

            if(decision.getType() == IdempotencyService.Type.REPLAY) {
                trace.outcome = "IDEMPOTENT_REPLAY";

                HttpHeaders replayHeaders = new HttpHeaders();
                decision.getStored().getHeaders().forEach((name, values) -> {
                    for(String value : values) {
                        replayHeaders.add(name, value);
                    }
                });
                replayHeaders.set("Idempotent-Replayed", "true");

                return build(decision.getStored().getStatus(), replayHeaders, decision.getStored().bodyBytes(),
                        correlationId, policyHeaders);
            }

            if(decision.getType() == IdempotencyService.Type.IN_PROGRESS) {
                trace.outcome = "IDEMPOTENCY_IN_PROGRESS";
                return error(HttpStatus.CONFLICT, "A request with this Idempotency-Key is still being processed",
                        correlationId, policyHeaders);
            }

            if(decision.getType() == IdempotencyService.Type.KEY_REUSED) {
                trace.outcome = "IDEMPOTENCY_KEY_REUSED";
                return error(HttpStatus.UNPROCESSABLE_ENTITY,
                        "This Idempotency-Key was already used with a different request",
                        correlationId, policyHeaders);
            }
        }

        // 5. Forward to the target service
        ProxyService.ProxyResponse proxied;

        try {
            proxied = proxyService.forward(route, request, body, correlationId);
        }
        catch(RuntimeException exception) {
            if(idempotent) {
                idempotencyService.release(idempotencyKey);     // let the client retry with the same key
            }
            throw exception;
        }

        if(idempotent) {
            if(proxied.getStatus() < 500) {
                idempotencyService.complete(idempotencyKey, fingerprint, proxied.getStatus(),
                        proxied.getHeaders(), proxied.getBody());
            }
            else {
                idempotencyService.release(idempotencyKey);
            }
        }

        trace.outcome = proxied.getStatus() >= 500 ? "TARGET_ERROR" : "PROXIED";

        return build(proxied.getStatus(), proxied.getHeaders(), proxied.getBody(), correlationId, policyHeaders);
    }

    private byte[] readBody(HttpServletRequest request) {
        try {
            return request.getInputStream().readAllBytes();
        }
        catch(IOException exception) {
            throw new GatewayPolicyException(HttpStatus.BAD_REQUEST,
                    "Could not read request body", "BAD_REQUEST");
        }
    }

    private String correlationId(HttpServletRequest request) {
        String correlationId = request.getHeader("X-Correlation-ID");

        if(correlationId == null || correlationId.trim().isEmpty()) {
            return UUID.randomUUID().toString();
        }
        return correlationId;
    }

    private HttpHeaders rateLimitHeaders(RateLimitResult result) {
        HttpHeaders headers = new HttpHeaders();
        if(result.getLimit() > 0) {
            headers.set("X-RateLimit-Limit", String.valueOf(result.getLimit()));
            headers.set("X-RateLimit-Remaining", String.valueOf(result.getRemaining()));
        }
        return headers;
    }

    // Response coming from the target (or from an idempotent replay)
    private ResponseEntity<byte[]> build(int status, HttpHeaders targetHeaders, byte[] body,
                                         String correlationId, HttpHeaders policyHeaders) {
        HttpHeaders headers = new HttpHeaders();

        targetHeaders.forEach((name, values) -> {
            for(String value : values) {
                headers.add(name, value);
            }
        });
        policyHeaders.forEach((name, values) -> {
            for(String value : values) {
                headers.set(name, value);
            }
        });
        headers.set("X-Correlation-ID", correlationId);

        return ResponseEntity.status(status).headers(headers).body(body);
    }

    // Error generated by the gateway itself
    private ResponseEntity<byte[]> error(HttpStatus status, String message,
                                         String correlationId, HttpHeaders additionalHeaders) {

        GatewayErrorResponse response = new GatewayErrorResponse(status.value(), message,
                correlationId, LocalDateTime.now());

        HttpHeaders headers = new HttpHeaders();

        if(additionalHeaders != null) {
            additionalHeaders.forEach((name, values) -> {
                for(String value : values) {
                    headers.add(name, value);
                }
            });
        }

        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Correlation-ID", correlationId);

        return ResponseEntity.status(status).headers(headers)
                .body(objectMapper.writeValueAsString(response).getBytes(StandardCharsets.UTF_8));
    }
}