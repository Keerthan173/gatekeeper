package in.keer.gatekeeper.gateway.model;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One record per request handled by the gateway. Sent to Kafka for the Analytics service.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class AccessEvent {

    private String eventId;
    private Long organizationId;        // null when no route matched
    private String routeId;             // null when no route matched
    private String method;
    private String path;
    private int statusCode;
    private String outcome;
    private long latencyMs;
    private boolean rateLimited;
    private String clientIp;
    private String correlationId;
    private String occurredAt;          // ISO-8601 instant
}