package in.keer.gatekeeper.gateway.service;

import in.keer.gatekeeper.gateway.dto.GatewayRoute;
import in.keer.gatekeeper.gateway.dto.HeaderRule;
import in.keer.gatekeeper.gateway.exception.GatewayPolicyException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Sends the request to the target service of a route.
 * Applies header rules, enforces the route timeout and maps network failures
 * to gateway errors (504 timeout, 502 unreachable).
 */
@Service
public class ProxyService {

    // Headers that must never be copied from the client request to the target.
    private static final Set<String> SKIPPED_REQUEST_HEADERS = Set.of(
            "host", "connection", "content-length", "expect", "upgrade", "keep-alive",
            "proxy-authenticate", "proxy-authorization", "te", "trailer",
            "transfer-encoding", "accept-encoding");

    // Headers that must never be copied from the target response to the client.
    private static final Set<String> SKIPPED_RESPONSE_HEADERS = Set.of(
            "connection", "keep-alive", "transfer-encoding", "content-length",
            "proxy-authenticate", "upgrade", "trailer", "te");

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)     // pass redirects to the client as they are
            .build();

    @Getter
    @AllArgsConstructor
    public static class ProxyResponse {
        private final int status;
        private final HttpHeaders headers;
        private final byte[] body;
    }

    public ProxyResponse forward(GatewayRoute route, HttpServletRequest request,
                                 byte[] body, String correlationId) {

        URI target = buildTargetUri(route, request);

        // 1. Copy client headers (case-insensitive map so rules match any casing)
        Map<String, List<String>> requestHeaders = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
        for(String name : Collections.list(request.getHeaderNames())) {
            if(SKIPPED_REQUEST_HEADERS.contains(name.toLowerCase())) {
                continue;
            }
            requestHeaders.put(name, Collections.list(request.getHeaders(name)));
        }

        requestHeaders.put("X-Correlation-ID", new ArrayList<String>(List.of(correlationId)));
        requestHeaders.put("X-Forwarded-For", new ArrayList<String>(List.of(forwardedFor(request))));

        // 2. Apply REQUEST header rules configured for the route
        for(HeaderRule rule : route.getHeaderRules()) {
            if(!"REQUEST".equalsIgnoreCase(rule.getDirection())) {
                continue;
            }
            if("ADD".equalsIgnoreCase(rule.getAction())) {
                requestHeaders.put(rule.getHeaderName(), new ArrayList<String>(List.of(rule.getHeaderValue())));
            }
            else if("REMOVE".equalsIgnoreCase(rule.getAction())) {
                requestHeaders.remove(rule.getHeaderName());
            }
        }

        // 3. Build and send the request
        HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(route.getResponseTimeoutMs()));

        for(Map.Entry<String, List<String>> header : requestHeaders.entrySet()) {
            for(String value : header.getValue()) {
                builder.header(header.getKey(), value);
            }
        }

        builder.method(request.getMethod(), body.length == 0
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));

        HttpResponse<byte[]> response;

        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        }
        catch(HttpTimeoutException exception) {
            throw new GatewayPolicyException(HttpStatus.GATEWAY_TIMEOUT,
                    "Target service did not respond within " + route.getResponseTimeoutMs() + " ms",
                    "TARGET_TIMEOUT");
        }
        catch(IOException exception) {
            throw new GatewayPolicyException(HttpStatus.BAD_GATEWAY,
                    "Target service is unreachable", "TARGET_UNAVAILABLE");
        }
        catch(InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new GatewayPolicyException(HttpStatus.BAD_GATEWAY,
                    "Request to target service was interrupted", "TARGET_UNAVAILABLE");
        }

        // 4. Copy target response headers, then apply RESPONSE header rules
        HttpHeaders responseHeaders = new HttpHeaders();

        for(Map.Entry<String, List<String>> header : response.headers().map().entrySet()) {
            String name = header.getKey();
            if(name.startsWith(":") || SKIPPED_RESPONSE_HEADERS.contains(name.toLowerCase())) {
                continue;
            }
            for(String value : header.getValue()) {
                responseHeaders.add(name, value);
            }
        }

        for(HeaderRule rule : route.getHeaderRules()) {
            if(!"RESPONSE".equalsIgnoreCase(rule.getDirection())) {
                continue;
            }
            if("ADD".equalsIgnoreCase(rule.getAction())) {
                responseHeaders.set(rule.getHeaderName(), rule.getHeaderValue());
            }
            else if("REMOVE".equalsIgnoreCase(rule.getAction())) {
                responseHeaders.remove(rule.getHeaderName());
            }
        }

        return new ProxyResponse(response.statusCode(), responseHeaders, response.body());
    }

    // targetBaseUrl + targetPathPrefix + (request path after the route's fixed part) + query
    URI buildTargetUri(GatewayRoute route, HttpServletRequest request) {
        String base = trimTrailingSlash(route.getTargetBaseUrl());
        String prefix = trimTrailingSlash(route.getTargetPathPrefix());
        String remainder = remainder(route.getPathPattern(), request.getRequestURI());
        String query = request.getQueryString();

        try {
            return URI.create(base + prefix + remainder + (query == null ? "" : "?" + query));
        }
        catch(IllegalArgumentException exception) {
            throw new GatewayPolicyException(HttpStatus.BAD_REQUEST,
                    "Request URL contains invalid characters", "BAD_REQUEST");
        }
    }

    // "/amazon/orders/**" and "/amazon/orders/42/items"  ->  "/42/items"
    static String remainder(String pathPattern, String requestPath) {
        int wildcard = firstWildcard(pathPattern);
        String fixedPart = wildcard < 0 ? pathPattern : pathPattern.substring(0, wildcard);

        if(fixedPart.endsWith("/")) {
            fixedPart = fixedPart.substring(0, fixedPart.length() - 1);
        }
        if(requestPath.startsWith(fixedPart)) {
            return requestPath.substring(fixedPart.length());
        }
        return "";
    }

    private static int firstWildcard(String pattern) {
        int star = pattern.indexOf('*');
        int brace = pattern.indexOf('{');

        if(star < 0) {
            return brace;
        }
        if(brace < 0) {
            return star;
        }
        return Math.min(star, brace);
    }

    private static String trimTrailingSlash(String value) {
        if(value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private String forwardedFor(HttpServletRequest request) {
        String existing = request.getHeader("X-Forwarded-For");
        return existing == null || existing.trim().isEmpty()
                ? request.getRemoteAddr()
                : existing + ", " + request.getRemoteAddr();
    }
}