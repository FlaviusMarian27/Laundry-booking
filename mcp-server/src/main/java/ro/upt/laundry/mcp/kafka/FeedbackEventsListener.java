
package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.FeedbackView;
import ro.upt.laundry.mcp.store.FeedbackStore;

import java.util.Set;


@Component
public class FeedbackEventsListener {

    private static final Logger log =
            LoggerFactory.getLogger(FeedbackEventsListener.class);

    private static final Set<String> SUPPORTED_TYPES = Set.of("feedback.submitted");

    private final EventSupport events;
    private final FeedbackStore store;

    public FeedbackEventsListener(
            EventSupport events,
            FeedbackStore store) {

        this.events = events;
        this.store = store;
    }

    @KafkaListener(
            topics = "${mcp.kafka.namespace:}feedback.events",
            groupId = "${mcp.kafka.namespace:}mcp-server-feedback",
            concurrency = "1"
    )
    public void onMessage(ConsumerRecord<String, String> record) {

        EventEnvelope event = events.parse(record, SUPPORTED_TYPES).orElse(null);

        if (event == null) {
            return;
        }

        if (store.isProcessed(event.eventId())) {
            log.debug("Duplicate event {} ignored", event.eventId());
            return;
        }

        FeedbackPayload payload = events.payload(
                record,
                event,
                FeedbackPayload.class
        ).orElse(null);

        if (payload == null) {
            return;
        }

        if (payload.feedbackId() == null
                || payload.userId() == null
                || payload.message() == null
                || payload.message().isBlank()
                || payload.submittedAt() == null) {

            events.skip(record, "Invalid feedback.submitted payload");
            return;
        }

        store.save(new FeedbackView(
                payload.feedbackId(),
                payload.userId(),
                payload.message(),
                payload.submittedAt()
        ));

        store.markProcessed(event.eventId());

        log.info(
                "Applied {} for feedback {}. Total feedbacks: {}",
                event.type(),
                payload.feedbackId(),
                store.size()
        );
    }
}
