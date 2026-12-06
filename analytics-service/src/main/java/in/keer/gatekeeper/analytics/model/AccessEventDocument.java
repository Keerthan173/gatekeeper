package in.keer.gatekeeper.analytics.model;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One request that passed through the gateway, stored in MongoDB.
 */
@Getter
@Setter
@NoArgsConstructor
@Document(collection = "access_events")
public class AccessEventDocument {

    @Id
    private String id;              // the event id, so a re-delivered Kafka message just overwrites itself

    private Long organizationId;    // null when no route matched
    private String routeId;         // null when no route matched
    private String method;
    private String path;
    private int statusCode;
    private String outcome;
    private long latencyMs;
    private boolean rateLimited;
    private String clientIp;
    private String correlationId;
    private Instant occurredAt;
}