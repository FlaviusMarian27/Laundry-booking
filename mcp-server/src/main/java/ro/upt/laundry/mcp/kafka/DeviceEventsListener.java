
package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.FaultView;
import ro.upt.laundry.mcp.store.DeviceStore;

import java.util.Set;

@Component
public class DeviceEventsListener {

    private static final Logger log =
            LoggerFactory.getLogger(DeviceEventsListener.class);

    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "fault.reported", "maintenance.opened", "maintenance.closed"
    );

    private final EventSupport events;
    private final DeviceStore store;

    public DeviceEventsListener(
            EventSupport events,
            DeviceStore store) {

        this.events = events;
        this.store = store;
    }

    @KafkaListener(
            topics = "${mcp.kafka.namespace:}devices.events",
            groupId = "${mcp.kafka.namespace:}mcp-server-devices",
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

        DevicePayload payload = events.payload(
                record,
                event,
                DevicePayload.class
        ).orElse(null);

        if (payload == null) {
            return;
        }

        if (payload.machineId() == null) {
            events.skip(record, "Missing machineId");
            return;
        }

        switch (event.type()) {

            case "fault.reported" -> {

                if (payload.faultId() == null
                        || payload.reportedBy() == null
                        || payload.description() == null
                        || payload.description().isBlank()
                        || payload.reportedAt() == null) {

                    events.skip(record, "Invalid fault.reported payload");
                    return;
                }

                store.recordFault(new FaultView(
                        payload.faultId(),
                        payload.machineId(),
                        payload.reportedBy(),
                        payload.description(),
                        payload.reportedAt()
                ));
            }

            case "maintenance.opened" -> {

                if (payload.proposalId() == null
                        || payload.openedAt() == null) {

                    events.skip(
                            record,
                            "Invalid maintenance.opened payload"
                    );
                    return;
                }

                store.openMaintenance(
                        payload.machineId(),
                        payload.proposalId(),
                        payload.openedAt()
                );
            }

            case "maintenance.closed" -> {

                if (payload.closedAt() == null) {
                    events.skip(record, "Missing closedAt");
                    return;
                }

                store.closeMaintenance(
                        payload.machineId(),
                        payload.closedAt()
                );
            }

            default -> {
                return;
            }
        }

        store.markProcessed(event.eventId());

        log.info(
                "Applied {} for machine {}. Total faults: {}. Tracked devices: {}",
                event.type(),
                payload.machineId(),
                store.faultCount(),
                store.deviceCount()
        );
    }
}
