package in.keer.gatekeeper.analytics.event;

import in.keer.gatekeeper.analytics.dto.AccessEventMessage;
import in.keer.gatekeeper.analytics.model.AccessEventDocument;
import in.keer.gatekeeper.analytics.repository.AccessEventRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;

/**
 * Reads access events published by the gateway and stores them in MongoDB.
 */
@Slf4j
@Component
public class AccessEventConsumer {

    private final AccessEventRepository repository;
    private final ObjectMapper objectMapper;

    public AccessEventConsumer(AccessEventRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = "${analytics.kafka.access-topic}", groupId = "${analytics.kafka.group}")
    public void consume(String payload) {
        AccessEventDocument document;

        try {
            AccessEventMessage message = objectMapper.readValue(payload, AccessEventMessage.class);

            document = new AccessEventDocument();
            document.setId(message.getEventId());
            document.setOrganizationId(message.getOrganizationId());
            document.setRouteId(message.getRouteId());
            document.setMethod(message.getMethod());
            document.setPath(message.getPath());
            document.setStatusCode(message.getStatusCode());
            document.setOutcome(message.getOutcome());
            document.setLatencyMs(message.getLatencyMs());
            document.setRateLimited(message.isRateLimited());
            document.setClientIp(message.getClientIp());
            document.setCorrelationId(message.getCorrelationId());
            document.setOccurredAt(Instant.parse(message.getOccurredAt()));
        }
        catch(Exception exception) {
            // A malformed message can never succeed, so skip it instead of retrying forever
            log.warn("Skipping invalid access event: {}", exception.getMessage());
            return;
        }

        // If MongoDB is down this throws, and Kafka retries the message
        repository.save(document);
    }
}