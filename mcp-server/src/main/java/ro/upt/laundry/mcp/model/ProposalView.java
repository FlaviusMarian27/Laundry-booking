package ro.upt.laundry.mcp.model;

import java.time.Instant;

public record ProposalView(
        Long proposalId,
        Kind kind,
        Long targetId,
        String reason,
        Severity severity,
        Status status,
        Instant createdAt,
        Long decidedBy,
        Instant decidedAt
) {

    public enum Kind {
        MAINTENANCE,
        PENALTY
    }

    public enum Severity {
        LOW,
        MEDIUM,
        HIGH
    }

    public enum Status {
        PENDING,
        APPROVED,
        REJECTED
    }

    public ProposalView withDecision(
            Status status,
            Long decidedBy,
            Instant decidedAt) {

        return new ProposalView(
                proposalId,
                kind,
                targetId,
                reason,
                severity,
                status,
                createdAt,
                decidedBy,
                decidedAt
        );
    }
}
