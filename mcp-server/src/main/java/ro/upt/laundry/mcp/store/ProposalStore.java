package ro.upt.laundry.mcp.store;

import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.ProposalView;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ProposalStore {

    private final Map<Long, ProposalView> proposals =
            new ConcurrentHashMap<>();

    private final Set<String> processedEventIds =
            ConcurrentHashMap.newKeySet();

    public boolean isProcessed(String eventId) {
        return processedEventIds.contains(eventId);
    }

    public void markProcessed(String eventId) {
        processedEventIds.add(eventId);
    }

    public void save(ProposalView proposal) {
        proposals.putIfAbsent(
                proposal.proposalId(),
                proposal
        );
    }

    public boolean decide(
            Long proposalId,
            ProposalView.Status status,
            Long decidedBy,
            Instant decidedAt) {

        return proposals.computeIfPresent(
                proposalId,
                (id, proposal) -> proposal.withDecision(
                        status,
                        decidedBy,
                        decidedAt
                )
        ) != null;
    }

    public Optional<ProposalView> findById(Long proposalId) {
        return Optional.ofNullable(proposals.get(proposalId));
    }

    public List<ProposalView> all() {
        return proposals.values()
                .stream()
                .sorted(Comparator.comparing(ProposalView::proposalId))
                .toList();
    }

    public int size() {
        return proposals.size();
    }
}
