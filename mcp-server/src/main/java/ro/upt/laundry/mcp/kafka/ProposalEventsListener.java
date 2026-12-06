package ro.upt.laundry.mcp.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.ProposalView;
import ro.upt.laundry.mcp.store.ProposalStore;

import java.util.Set;

@Component
public class ProposalEventsListener {

    private static final Logger log =
            LoggerFactory.getLogger(ProposalEventsListener.class);

    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "proposal.created", "proposal.approved", "proposal.rejected"
    );

    private final EventSupport events;
    private final ProposalStore store;

    public ProposalEventsListener(
            EventSupport events,
            ProposalStore store) {

        this.events = events;
        this.store = store;
    }

    @KafkaListener(
            topics = "${mcp.kafka.namespace:}proposals.events",
            groupId = "${mcp.kafka.namespace:}mcp-server-proposals",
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

        ProposalPayload payload = events.payload(
                record,
                event,
                ProposalPayload.class
        ).orElse(null);

        if (payload == null) {
            return;
        }

        if (payload.proposalId() == null) {
            events.skip(record, "Missing proposalId");
            return;
        }

        boolean applied;

        switch (event.type()) {

            case "proposal.created" -> {

                if (payload.kind() == null
                        || payload.targetId() == null
                        || payload.reason() == null
                        || payload.reason().isBlank()
                        || payload.severity() == null
                        || !"PENDING".equals(payload.status())) {

                    events.skip(
                            record,
                            "Invalid proposal.created payload"
                    );
                    return;
                }

                ProposalView.Kind kind;
                ProposalView.Severity severity;

                try {
                    kind = ProposalView.Kind.valueOf(payload.kind());
                    severity = ProposalView.Severity.valueOf(
                            payload.severity()
                    );
                } catch (IllegalArgumentException e) {
                    events.skip(record, "Invalid proposal kind or severity");
                    return;
                }

                store.save(new ProposalView(
                        payload.proposalId(),
                        kind,
                        payload.targetId(),
                        payload.reason(),
                        severity,
                        ProposalView.Status.PENDING,
                        event.occurredAt(),
                        null,
                        null
                ));

                applied = true;
            }

            case "proposal.approved", "proposal.rejected" -> {

                if (payload.decidedBy() == null
                        || payload.decidedAt() == null) {

                    events.skip(record, "Missing decision fields");
                    return;
                }

                ProposalView.Status status =
                        "proposal.approved".equals(event.type())
                                ? ProposalView.Status.APPROVED
                                : ProposalView.Status.REJECTED;

                applied = store.decide(
                        payload.proposalId(),
                        status,
                        payload.decidedBy(),
                        payload.decidedAt()
                );
            }

            default -> {
                return;
            }
        }

        if (!applied) {
            events.skip(record, "Proposal missing from local read model for " + event.type());
            return;
        }

        store.markProcessed(event.eventId());

        log.info(
                "Applied {} for proposal {}. Total proposals: {}",
                event.type(),
                payload.proposalId(),
                store.size()
        );
    }
}
