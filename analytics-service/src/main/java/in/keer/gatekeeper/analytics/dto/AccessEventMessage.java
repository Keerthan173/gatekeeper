package in.keer.gatekeeper.analytics.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * The JSON sent by the gateway on the access-events Kafka topic.
 */
@Getter
@Setter
@NoArgsConstructor
public class AccessEventMessage {

    private String eventId;
    private Long organizationId;
    private String routeId;
    private String method;
    private String path;
    private int statusCode;
    private String outcome;
    private long latencyMs;
    private boolean rateLimited;
    private String clientIp;
    private String correlationId;
    private String occurredAt;
}