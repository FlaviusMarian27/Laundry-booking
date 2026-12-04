package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.kafka.event.ConsumerStoppingEvent;
import org.springframework.kafka.event.ListenerContainerPartitionIdleEvent;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReplayProgressTest {

    private static final TopicPartition BOOKINGS = new TopicPartition("bookings.events", 0);
    private static final TopicPartition DEVICES = new TopicPartition("devices.events", 0);
    private static final TopicPartition FEEDBACK = new TopicPartition("feedback.events", 0);
    private static final TopicPartition PROPOSALS = new TopicPartition("proposals.events", 0);
    private static final List<TopicPartition> PARTITIONS = List.of(BOOKINGS, DEVICES, FEEDBACK, PROPOSALS);

    private final ReplayProgress progress = new ReplayProgress("");
    private final KafkaReplayListener listener = new KafkaReplayListener(progress);
    private final ReadModelHealthIndicator health = new ReadModelHealthIndicator(progress);

    @Test
    void waitsForAllTopicsAndEveryExpectedPartition() {
        assertThat(health.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assign(DEVICES, 8, 8);
        assign(FEEDBACK, 2, 2);
        assign(PROPOSALS, 5, 5);
        assertThat(progress.isReady()).isFalse();

        TopicPartition empty = new TopicPartition(BOOKINGS.topic(), 1);
        progress.assigning(BOOKINGS.topic());
        assertThat(progress.assigned(BOOKINGS.topic(), Set.of(BOOKINGS, empty),
                Map.of(BOOKINGS, 10L), Map.of(BOOKINGS, 15L))).containsEntry(BOOKINGS, 10L);
        progress.assignmentComplete(BOOKINGS.topic());
        progress.advance(BOOKINGS, 14);
        assertThat(progress.isReady()).isFalse();
        progress.advance(BOOKINGS, 15);
        assertThat(progress.isReady()).isFalse();

        progress.assigning(BOOKINGS.topic());
        assertThat(progress.assigned(BOOKINGS.topic(), Set.of(BOOKINGS, empty),
                Map.of(BOOKINGS, 10L, empty, 3L), Map.of(BOOKINGS, 20L, empty, 3L)))
                .containsExactlyEntriesOf(Map.of(empty, 3L));
        assertThat(progress.isReady()).isFalse();
        progress.assignmentComplete(BOOKINGS.topic());
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    void restoresAllEmptyPartitionsAtNonzeroOffsets() {
        PARTITIONS.forEach(partition -> assign(partition, 20, 20));
        assertThat(progress.isReady()).isTrue();
    }

    @Test
    void resumesPartialReplayAfterRevocationAndKeepsTheOriginalTarget() {
        assign(DEVICES, 0, 0);
        assign(FEEDBACK, 0, 0);
        assign(PROPOSALS, 0, 0);
        Consumer<Object, Object> consumer = bookingConsumer(10, 15);
        listener.onPartitionsAssigned(consumer, List.of(BOOKINGS));
        verify(consumer).seek(BOOKINGS, 10L);
        listener.success(record(12), consumer);
        assertThat(progress.isReady()).isFalse();

        listener.onPartitionsRevokedBeforeCommit(consumer, List.of(BOOKINGS));
        listener.success(record(14), consumer);
        when(consumer.endOffsets(eq(List.of(BOOKINGS)), any(Duration.class))).thenReturn(Map.of(BOOKINGS, 30L));
        listener.onPartitionsAssigned(consumer, List.of(BOOKINGS));
        verify(consumer).seek(BOOKINGS, 13L);
        assertThat(progress.isReady()).isFalse();
        listener.success(record(14), consumer);
        assertThat(progress.isReady()).isTrue();

        listener.success(record(32), consumer);
        listener.onPartitionsLost(consumer, List.of(BOOKINGS));
        assertThat(progress.isReady()).isFalse();
        when(consumer.endOffsets(eq(List.of(BOOKINGS)), any(Duration.class))).thenReturn(Map.of(BOOKINGS, 40L));
        listener.onPartitionsAssigned(consumer, List.of(BOOKINGS));
        verify(consumer).seek(BOOKINGS, 33L);
        assertThat(progress.isReady()).isTrue();
        listener.consumerStopping(new ConsumerStoppingEvent(this, this, consumer, List.of(BOOKINGS)));
        assertThat(progress.isReady()).isFalse();
    }

    @Test
    void idlePartitionPositionCompletesReplayAcrossTrailingOffsetGaps() {
        assign(DEVICES, 0, 0);
        assign(FEEDBACK, 0, 0);
        assign(PROPOSALS, 0, 0);
        Consumer<Object, Object> consumer = bookingConsumer(10, 15);
        listener.onPartitionsAssigned(consumer, List.of(BOOKINGS));
        listener.success(record(11), consumer);

        listener.partitionIdle(idle(consumer, true));
        verify(consumer, never()).position(eq(BOOKINGS), any(Duration.class));
        assertThat(progress.isReady()).isFalse();

        when(consumer.paused()).thenReturn(Set.of());
        when(consumer.position(eq(BOOKINGS), any(Duration.class))).thenReturn(15L);
        listener.partitionIdle(idle(consumer, false));
        assertThat(progress.isReady()).isTrue();
    }

    @Test
    void losingUnprocessedHistoryKeepsReadinessDownAfterReassignment() {
        PARTITIONS.forEach(partition -> assign(partition, 0, 5));
        progress.revoked(List.of(BOOKINGS));
        assertThat(assign(BOOKINGS, 2, 5)).containsEntry(BOOKINGS, 2L);
        PARTITIONS.forEach(partition -> progress.advance(partition, 5));
        assertThat(progress.isReady()).isFalse();
    }

    @Test
    void publishesConcurrentCompletionsWithoutLosingTopicUpdates() throws Exception {
        PARTITIONS.forEach(partition -> assign(partition, 0, 10));
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(PARTITIONS.size())) {
            List<Future<?>> results = new ArrayList<>();
            for (TopicPartition partition : PARTITIONS) {
                results.add(workers.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Start signal timed out");
                    }
                    for (int offset = 1; offset <= 10; offset++) {
                        progress.advance(partition, offset);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(5, TimeUnit.SECONDS);
            }
        }
        assertThat(progress.isReady()).isTrue();
    }

    @Test
    void recoveryKeepsReadinessDownEvenAfterReachingAllTargets() {
        PARTITIONS.forEach(partition -> assign(partition, 0, 1));
        var handler = new KafkaConsumerConfig().kafkaErrorHandler(progress);
        handler.addNotRetryableExceptions(IllegalStateException.class);
        assertThat(handler.handleOne(new IllegalStateException(), record(0), null, null)).isTrue();
        PARTITIONS.forEach(partition -> progress.advance(partition, 1));
        assertThat(health.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
    }

    @Test
    void onlySkipsThatCanAffectTheModelInvalidateReadiness() {
        PARTITIONS.forEach(partition -> assign(partition, 0, 0));
        var events = new EventSupport(JsonMapper.builder().build(), progress);
        var supportedTypes = Set.of("booking.created");
        var unknown = new ConsumerRecord<>(BOOKINGS.topic(), 0, 0L, "42",
                "{\"type\":\"booking.future\",\"version\":2,\"payload\":[]}");
        assertThat(events.parse(unknown, supportedTypes)).isEmpty();
        assertThat(progress.isReady()).isTrue();

        events.skip(unknown, "Malformed supported event");
        assertThat(progress.isReady()).isFalse();
    }

    private Map<TopicPartition, Long> assign(TopicPartition partition, long beginning, long end) {
        progress.assigning(partition.topic());
        var seeks = progress.assigned(partition.topic(), Set.of(partition),
                Map.of(partition, beginning), Map.of(partition, end));
        progress.assignmentComplete(partition.topic());
        return seeks;
    }

    @SuppressWarnings("unchecked")
    private static Consumer<Object, Object> bookingConsumer(long beginning, long end) {
        Consumer<Object, Object> consumer = mock(Consumer.class);
        when(consumer.subscription()).thenReturn(Set.of(BOOKINGS.topic()));
        when(consumer.partitionsFor(eq(BOOKINGS.topic()), any(Duration.class))).thenReturn(
                List.of(new PartitionInfo(BOOKINGS.topic(), 0, null, new Node[0], new Node[0])));
        when(consumer.beginningOffsets(eq(List.of(BOOKINGS)), any(Duration.class)))
                .thenReturn(Map.of(BOOKINGS, beginning));
        when(consumer.endOffsets(eq(List.of(BOOKINGS)), any(Duration.class)))
                .thenReturn(Map.of(BOOKINGS, end));
        return consumer;
    }

    private ListenerContainerPartitionIdleEvent idle(Consumer<?, ?> consumer, boolean paused) {
        return new ListenerContainerPartitionIdleEvent(this, this, 1000L,
                "mcp-server-bookings", BOOKINGS, consumer, paused);
    }

    private static ConsumerRecord<Object, Object> record(long offset) {
        return new ConsumerRecord<>(BOOKINGS.topic(), BOOKINGS.partition(), offset, "42", "");
    }
}
