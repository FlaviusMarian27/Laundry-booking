package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.event.ConsumerStoppingEvent;
import org.springframework.kafka.event.ListenerContainerPartitionIdleEvent;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Component
class KafkaReplayListener implements ConsumerAwareRebalanceListener, RecordInterceptor<Object, Object> {

    private static final Duration METADATA_TIMEOUT = Duration.ofSeconds(5);

    private final ReplayProgress progress;

    KafkaReplayListener(ReplayProgress progress) {
        this.progress = progress;
    }

    @Override
    public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        String topic = consumer.subscription().iterator().next();
        progress.assigning(topic);
        Set<TopicPartition> expected = consumer.partitionsFor(topic, METADATA_TIMEOUT).stream()
                .map(info -> new TopicPartition(info.topic(), info.partition()))
                .collect(Collectors.toSet());
        Map<TopicPartition, Long> beginnings = consumer.beginningOffsets(partitions, METADATA_TIMEOUT);
        Map<TopicPartition, Long> ends = consumer.endOffsets(partitions, METADATA_TIMEOUT);
        progress.assigned(topic, expected, beginnings, ends).forEach(consumer::seek);
        progress.assignmentComplete(topic);
    }

    @Override
    public void onPartitionsRevokedBeforeCommit(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        progress.revoked(partitions);
    }

    @Override
    public void onPartitionsLost(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        progress.revoked(partitions);
    }

    @EventListener
    void consumerStopping(ConsumerStoppingEvent event) {
        if (event.getPartitions() != null) {
            progress.revoked(event.getPartitions());
        }
    }

    @Override
    public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                    Consumer<Object, Object> consumer) {
        return record;
    }

    @Override
    public void success(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        progress.advance(new TopicPartition(record.topic(), record.partition()), record.offset() + 1);
    }

    @EventListener
    void partitionIdle(ListenerContainerPartitionIdleEvent event) {
        TopicPartition partition = event.getTopicPartition();
        Consumer<?, ?> consumer = event.getConsumer();
        if (progress.awaitingProgress(partition) && !event.isPaused() && !consumer.paused().contains(partition)) {
            // The synchronous idle event follows dispatch of the current poll. This also covers
            // offset gaps at the end of replay, where there is no record to advance the checkpoint.
            progress.advance(partition, consumer.position(partition, METADATA_TIMEOUT));
        }
    }
}
