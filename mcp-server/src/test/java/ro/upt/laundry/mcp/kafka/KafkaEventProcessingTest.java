package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.errors.SerializationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import ro.upt.laundry.mcp.model.BookingView;
import ro.upt.laundry.mcp.store.BookingStore;
import ro.upt.laundry.mcp.store.DeviceStore;
import ro.upt.laundry.mcp.store.FeedbackStore;
import ro.upt.laundry.mcp.store.ProposalStore;
import tools.jackson.databind.json.JsonMapper;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

@ExtendWith(OutputCaptureExtension.class)
class KafkaEventProcessingTest {

    private static final String EVENT_ID = "7f1c2a9e-3b4d-4c51-9a0e-2d6f8b1c0e11";
    private static final String SECOND_EVENT_ID = "8313dd3f-64ac-43f6-8d61-b9718e893277";
    private static final String CREATE_PAYLOAD = """
            {"bookingId":42,"userId":7,"machineId":3,
             "startTime":"2026-11-15T18:00:00Z","endTime":"2026-11-15T19:30:00Z",
             "futureField":true}
            """;

    private final ReplayProgress progress = new ReplayProgress("");
    private final EventSupport events = new EventSupport(JsonMapper.builder().build(), progress);
    private final BookingStore bookings = new BookingStore();
    private final BookingEventsListener bookingListener = new BookingEventsListener(events, bookings);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \t\n"})
    void skipsMissingAndBlankMessages(String value, CapturedOutput output) {
        assertThat(events.parse(record("bookings.events", value), Set.of("booking.created"))).isEmpty();
        assertThat(output).contains("Missing or blank Kafka message", "partition=1", "offset=23");
    }

    @Test
    void omitsRawEnvelopeAndPayloadErrorsFromLogs(CapturedOutput output) {
        assertThat(events.parse(record("bookings.events", "{privateEnvelopeMarker}"), Set.of("booking.created"))).isEmpty();
        bookingListener.onMessage(event("bookings.events", EVENT_ID, "booking.created", 1,
                """
                {"bookingId":"privatePayloadMarker","userId":7,"machineId":3}
                """));

        assertThat(bookings.size()).isZero();
        assertThat(output).contains("Invalid event envelope", "Invalid event payload")
                .doesNotContain("privateEnvelopeMarker", "privatePayloadMarker");
    }

    @Test
    void ignoresUnknownTypesBeforeMappingTheirPayloads() {
        EventSupport observedEvents = spy(events);
        new BookingEventsListener(observedEvents, bookings).onMessage(
                event("bookings.events", EVENT_ID, "booking.future", 1, "{}"));
        new DeviceEventsListener(observedEvents, new DeviceStore()).onMessage(
                event("devices.events", EVENT_ID, "device.future", 1, "{}"));
        new FeedbackEventsListener(observedEvents, new FeedbackStore()).onMessage(
                event("feedback.events", EVENT_ID, "feedback.future", 1, "{}"));
        new ProposalEventsListener(observedEvents, new ProposalStore()).onMessage(
                event("proposals.events", EVENT_ID, "proposal.future", 1, "{}"));

        verify(observedEvents, never()).payload(any(), any(), any());
    }

    @Test
    void skipsUnsupportedVersionAndAcceptsAdditionalFields(CapturedOutput output) {
        bookingListener.onMessage(event("bookings.events", EVENT_ID, "booking.created", 2, CREATE_PAYLOAD));
        assertThat(bookings.size()).isZero();
        assertThat(bookings.isProcessed(EVENT_ID)).isFalse();
        assertThat(output).contains("Unsupported event version: 2");

        bookingListener.onMessage(event("bookings.events", EVENT_ID, "booking.created", 1, CREATE_PAYLOAD));
        assertThat(bookings.size()).isEqualTo(1);
        assertThat(bookings.isProcessed(EVENT_ID)).isTrue();
    }

    @Test
    void rejectedBookingTransitionsDoNotConsumeEventIdAndDuplicatesDoNotReapply() {
        bookingListener.onMessage(event("bookings.events", EVENT_ID, "booking.created", 1, CREATE_PAYLOAD));
        sendTransition("booking.started", """
                {"bookingId":42,"startedAt":"2026-11-15T18:04:00Z"}
                """);
        sendTransition("booking.noshow", """
                {"bookingId":42,"userId":7,"machineId":3}
                """);
        sendTransition("booking.cancelled", """
                {"bookingId":42,"userId":7,"machineId":3,"reason":"invalid"}
                """);

        assertThat(bookings.isProcessed(SECOND_EVENT_ID)).isFalse();
        assertThat(bookings.findById(42L)).get().extracting(BookingView::status)
                .isEqualTo(BookingView.Status.CREATED);

        sendTransition("booking.cancelled", """
                {"bookingId":42,"userId":7,"machineId":3,"reason":"maintenance"}
                """);
        BookingView cancelled = bookings.findById(42L).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(BookingView.Status.CANCELLED);
        assertThat(bookings.isProcessed(SECOND_EVENT_ID)).isTrue();

        sendTransition("booking.cancelled", """
                {"bookingId":42,"userId":7,"machineId":3,"reason":"user_cancelled"}
                """);
        assertThat(bookings.findById(42L)).contains(cancelled);
    }

    @Test
    void recoveryLogsOnlyRecordMetadataAndExceptionType(CapturedOutput output) {
        var handler = new KafkaConsumerConfig().kafkaErrorHandler(progress);
        handler.addNotRetryableExceptions(SerializationException.class);
        var failure = new ListenerExecutionFailedException("privateWrapperMarker",
                new SerializationException("privateExceptionMarker"));

        boolean recovered = handler.handleOne(failure,
                record("bookings.events", "privateRecordMarker"), null, null);

        assertThat(recovered).isTrue();
        assertThat(output).contains("topic=bookings.events", "partition=1", "offset=23",
                        "exception=" + SerializationException.class.getName(), "read model may be incomplete")
                .doesNotContain("privateWrapperMarker", "privateExceptionMarker", "privateRecordMarker");
    }

    private void sendTransition(String type, String payload) {
        bookingListener.onMessage(event("bookings.events", SECOND_EVENT_ID, type, 1, payload));
    }

    private static ConsumerRecord<String, String> event(
            String topic, String id, String type, int version, String payload) {
        return record(topic, """
                {"eventId":"%s","type":"%s","version":%d,"occurredAt":"2026-11-15T18:00:00Z",
                 "additionalEnvelopeField":true,"payload":%s}
                """.formatted(id, type, version, payload));
    }

    private static ConsumerRecord<String, String> record(String topic, String value) {
        return new ConsumerRecord<>(topic, 1, 23L, "42", value);
    }
}
