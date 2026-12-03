package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
public class EventSupport {

    private static final Logger log =
            LoggerFactory.getLogger(EventSupport.class);

    private final ObjectMapper mapper;
    private final ReplayProgress progress;

    public EventSupport(ObjectMapper mapper, ReplayProgress progress) {
        this.mapper = mapper;
        this.progress = progress;
    }

    public Optional<EventEnvelope> parse(
            ConsumerRecord<String, String> record, Set<String> supportedTypes) {

        String value = record.value();
        if (value == null || value.isBlank()) {
            skip(record, "Missing or blank Kafka message");
            return Optional.empty();
        }

        try {
            EventEnvelope event =
                    mapper.readValue(value, EventEnvelope.class);

            if (event == null || event.type() == null || event.type().isBlank()) {
                throw new IllegalArgumentException("Missing event type");
            }
            if (!supportedTypes.contains(event.type())) {
                return Optional.empty();
            }
            if (event.eventId() == null
                    || event.occurredAt() == null
                    || event.payload() == null
                    || !event.payload().isObject()) {

                throw new IllegalArgumentException(
                        "Missing or invalid envelope fields");
            }

            String canonicalEventId = UUID.fromString(event.eventId()).toString();
            if (!canonicalEventId.equalsIgnoreCase(event.eventId())) {
                throw new IllegalArgumentException("Invalid eventId");
            }

            if (event.version() != 1) {
                skip(record, "Unsupported event version: "
                        + event.version());
                return Optional.empty();
            }

            return Optional.of(canonicalEventId.equals(event.eventId()) ? event
                    : new EventEnvelope(canonicalEventId, event.type(), event.version(),
                            event.occurredAt(), event.payload()));

        } catch (JacksonException | IllegalArgumentException e) {
            skip(record, "Invalid event envelope (" + e.getClass().getSimpleName() + ")");
            return Optional.empty();
        }
    }

    public <T> Optional<T> payload(
            ConsumerRecord<String, String> record,
            EventEnvelope event,
            Class<T> type) {

        try {
            return Optional.ofNullable(
                    mapper.treeToValue(event.payload(), type));

        } catch (JacksonException | IllegalArgumentException e) {
            skip(record, "Invalid event payload (" + e.getClass().getSimpleName() + ")");
            return Optional.empty();
        }
    }

    public void skip(ConsumerRecord<?, ?> record, String reason) {
        progress.compromise();
        log.warn(
                "Skipping message from {} [partition={}, offset={}]: {}",
                record.topic(),
                record.partition(),
                record.offset(),
                reason
        );
    }
}
