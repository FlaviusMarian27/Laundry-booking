package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.BookingView;
import ro.upt.laundry.mcp.store.BookingStore;

import java.util.Set;

@Component
public class BookingEventsListener {

    private static final Logger log =
            LoggerFactory.getLogger(BookingEventsListener.class);

    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "booking.created", "booking.started", "booking.cancelled", "booking.noshow"
    );

    private final EventSupport events;
    private final BookingStore store;

    public BookingEventsListener(
            EventSupport events,
            BookingStore store) {

        this.events = events;
        this.store = store;
    }

    @KafkaListener(
            topics = "${mcp.kafka.namespace:}bookings.events",
            groupId = "${mcp.kafka.namespace:}mcp-server-bookings",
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

        BookingPayload payload = events.payload(
                record, event, BookingPayload.class
        ).orElse(null);

        if (payload == null) {
            return;
        }

        if (payload.bookingId() == null
                || payload.userId() == null
                || payload.machineId() == null) {
            events.skip(record, "Missing bookingId, userId or machineId");
            return;
        }

        boolean applied;

        switch (event.type()) {

            case "booking.created" -> {

                if (payload.startTime() == null
                        || payload.endTime() == null
                        || !payload.endTime().isAfter(payload.startTime())) {

                    events.skip(record, "Invalid booking.created payload");
                    return;
                }

                store.save(new BookingView(
                        payload.bookingId(),
                        payload.userId(),
                        payload.machineId(),
                        payload.startTime(),
                        payload.endTime(),
                        event.occurredAt(),
                        null,
                        null,
                        null,
                        null,
                        BookingView.Status.CREATED
                ));

                applied = true;
            }

            case "booking.started" -> {

                if (payload.startedAt() == null) {
                    events.skip(record, "Missing startedAt");
                    return;
                }

                applied = store.markStarted(
                        payload.bookingId(),
                        payload.startedAt()
                );
            }

            case "booking.cancelled" -> {

                if (!"user_cancelled".equals(payload.reason())
                        && !"maintenance".equals(payload.reason())) {

                    events.skip(record, "Invalid cancellation reason");
                    return;
                }

                applied = store.markCancelled(
                        payload.bookingId(),
                        event.occurredAt(),
                        payload.reason()
                );
            }

            case "booking.noshow" -> {

                if (payload.startTime() == null) {
                    events.skip(record, "Missing startTime");
                    return;
                }

                applied = store.markNoShow(
                        payload.bookingId(),
                        event.occurredAt()
                );
            }

            default -> {
                return;
            }
        }

        if (!applied) {
            events.skip(record, "Booking missing from local read model for " + event.type());
            return;
        }

        store.markProcessed(event.eventId());

        log.info(
                "Applied {} for booking {}. Total bookings: {}",
                event.type(),
                payload.bookingId(),
                store.size()
        );
    }
}
