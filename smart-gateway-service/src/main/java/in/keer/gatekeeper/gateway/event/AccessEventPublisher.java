package in.keer.gatekeeper.gateway.event;

import in.keer.gatekeeper.gateway.model.AccessEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Publishes access events without slowing down or breaking the request.
 * If Kafka is down the event is dropped and a warning is logged.
 */
@Slf4j
@Component
public class AccessEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;

    public AccessEventPublisher(KafkaTemplate<String, String> kafkaTemplate,
                                ObjectMapper objectMapper,
                                @Value("${gateway.kafka.access-topic}") String topic) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.topic = topic;
    }

    @Async
    public void publish(AccessEvent event) {
        try {
            String key = event.getOrganizationId() == null ? "unknown" : event.getOrganizationId().toString();
            kafkaTemplate.send(topic, key, objectMapper.writeValueAsString(event));
        }
        catch(Exception exception) {
            log.warn("Could not publish access event: {}", exception.getMessage());
        }
    }
}