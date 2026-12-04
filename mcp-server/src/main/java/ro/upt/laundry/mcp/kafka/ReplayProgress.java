package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class ReplayProgress {

    private static final Logger log = LoggerFactory.getLogger(ReplayProgress.class);
    private static final int COMPLETE = 0b1111;
    private static final int COMPROMISED = 0b10000;

    private final AtomicInteger status = new AtomicInteger();
    private final Map<String, TopicProgress> topics;

    ReplayProgress(@Value("${mcp.kafka.namespace:}") String namespace) {
        topics = Map.of(
                namespace + "bookings.events", new TopicProgress(1),
                namespace + "devices.events", new TopicProgress(2),
                namespace + "feedback.events", new TopicProgress(4),
                namespace + "proposals.events", new TopicProgress(8)
        );
    }

    public boolean isReady() {
        return status.get() == COMPLETE;
    }

    void compromise() {
        status.getAndUpdate(value -> value | COMPROMISED);
    }

    void assigning(String topic) {
        topics.get(topic).assigning();
    }

    Map<TopicPartition, Long> assigned(String topic, Set<TopicPartition> expected,
                                     Map<TopicPartition, Long> beginnings, Map<TopicPartition, Long> ends) {
        return topics.get(topic).assigned(expected, beginnings, ends);
    }

    void assignmentComplete(String topic) {
        topics.get(topic).assignmentComplete();
    }

    void revoked(Collection<TopicPartition> partitions) {
        partitions.forEach(partition -> topics.get(partition.topic()).revoke(partition));
    }

    void advance(TopicPartition partition, long nextOffset) {
        topics.get(partition.topic()).advance(partition, nextOffset);
    }

    boolean awaitingProgress(TopicPartition partition) {
        return topics.get(partition.topic()).awaitingProgress(partition);
    }

    private static final class PartitionProgress {
        private final long target;
        private long nextOffset;
        private boolean assigned;

        private PartitionProgress(long target, long nextOffset) {
            this.target = target;
            this.nextOffset = nextOffset;
        }
    }

    // Each topic has its own monitor. The readiness bits are published in one atomic word.
    private final class TopicProgress {
        private final int readyBit;
        private final Map<TopicPartition, PartitionProgress> partitions = new HashMap<>();
        private Set<TopicPartition> expected = Set.of();

        private TopicProgress(int readyBit) {
            this.readyBit = readyBit;
        }

        private synchronized void assigning() {
            status.getAndUpdate(value -> value & ~readyBit);
        }

        private synchronized Map<TopicPartition, Long> assigned(
                Set<TopicPartition> expectedPartitions, Map<TopicPartition, Long> beginnings,
                Map<TopicPartition, Long> ends) {
            expected = Set.copyOf(expectedPartitions);
            Map<TopicPartition, Long> seeks = new HashMap<>();
            beginnings.forEach((partition, beginning) -> {
                long end = ends.get(partition);
                PartitionProgress progress = partitions.computeIfAbsent(partition,
                        ignored -> new PartitionProgress(end, beginning));
                if (!progress.assigned) {
                    if (progress.nextOffset < beginning || progress.nextOffset > end) {
                        log.error("Replay checkpoint {} for {} is outside the available range [{}, {}]. "
                                        + "The local read model may be incomplete.",
                                progress.nextOffset, partition, beginning, end);
                        compromise();
                        progress.nextOffset = beginning;
                    }
                    seeks.put(partition, progress.nextOffset);
                    progress.assigned = true;
                }
            });
            return seeks;
        }

        private synchronized void assignmentComplete() {
            publishReadiness();
        }

        private synchronized void revoke(TopicPartition partition) {
            PartitionProgress progress = partitions.get(partition);
            if (progress != null) {
                progress.assigned = false;
                status.getAndUpdate(value -> value & ~readyBit);
            }
        }

        private synchronized void advance(TopicPartition partition, long nextOffset) {
            PartitionProgress progress = partitions.get(partition);
            if (progress == null || !progress.assigned || nextOffset <= progress.nextOffset) {
                return;
            }
            boolean reachedTarget = progress.nextOffset < progress.target && nextOffset >= progress.target;
            progress.nextOffset = nextOffset;
            if (reachedTarget) {
                publishReadiness();
            }
        }

        private synchronized boolean awaitingProgress(TopicPartition partition) {
            PartitionProgress progress = partitions.get(partition);
            return progress != null && progress.assigned && progress.nextOffset < progress.target;
        }

        private void publishReadiness() {
            boolean ready = !expected.isEmpty() && expected.stream().allMatch(partition -> {
                PartitionProgress progress = partitions.get(partition);
                return progress != null && progress.assigned && progress.nextOffset >= progress.target;
            });
            status.getAndUpdate(value -> ready ? value | readyBit : value & ~readyBit);
        }
    }
}
