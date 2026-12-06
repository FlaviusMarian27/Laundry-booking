package ro.upt.laundry.mcp.kafka;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ProposalPayload(
        Long proposalId,
        String kind,
        Long targetId,
        String reason,
        String severity,
        String status,
        Long decidedBy,
        Instant decidedAt
) {
}
