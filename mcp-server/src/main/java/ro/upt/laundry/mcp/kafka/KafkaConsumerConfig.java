package ro.upt.laundry.mcp.kafka;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
class KafkaConsumerConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConsumerConfig.class);

    @Bean
    DefaultErrorHandler kafkaErrorHandler(ReplayProgress progress) {
        return new DefaultErrorHandler((record, exception) -> {
            progress.compromise();
            log.error("Skipping unrecoverable Kafka record [topic={}, partition={}, offset={}, exception={}]. "
                                + "The local read model may be incomplete.",
                        record.topic(), record.partition(), record.offset(),
                        NestedExceptionUtils.getMostSpecificCause(exception).getClass().getName());
        }, new FixedBackOff(1000L, 3L));
    }
}
