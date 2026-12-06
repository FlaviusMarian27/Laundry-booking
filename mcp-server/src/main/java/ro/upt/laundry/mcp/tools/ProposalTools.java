package ro.upt.laundry.mcp.tools;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.client.CoreProposalClient;
import ro.upt.laundry.mcp.client.CoreProposalClient.CreateProposal;
import ro.upt.laundry.mcp.client.CoreProposalClient.ProposalException;
import ro.upt.laundry.mcp.model.ProposalView.Kind;
import ro.upt.laundry.mcp.model.ProposalView.Severity;
import ro.upt.laundry.mcp.model.ProposalView.Status;
import ro.upt.laundry.mcp.query.ReadModelQueries;
import ro.upt.laundry.mcp.query.ReadModelQueries.NotReadyException;

import java.math.BigInteger;
import java.time.Instant;

@Component
public class ProposalTools {

    private static final Logger log = LoggerFactory.getLogger(ProposalTools.class);
    private static final String REASON_DESCRIPTION = "Reason for the administrative proposal, up to 500 characters.";

    private final ReadModelQueries queries;
    private final CoreProposalClient core;

    public ProposalTools(ReadModelQueries queries, CoreProposalClient core) {
        this.queries = queries;
        this.core = core;
    }

    @McpTool(name = "propose_maintenance", description = "Create a pending administrative maintenance proposal. "
            + "An administrator must approve it. Creation does not put the machine into maintenance.",
            generateOutputSchema = true)
    public ProposalResult proposeMaintenance(
            @McpToolParam(description = "Positive 64-bit integer ID of the machine.") BigInteger device_id,
            @McpToolParam(description = REASON_DESCRIPTION) String reason,
            @McpToolParam(description = "Maintenance severity: LOW, MEDIUM, or HIGH.") Severity severity) {
        long deviceId = targetId(device_id, "device_id");
        String normalizedReason = normalizeReason(reason);
        if (severity == null) {
            throw new IllegalArgumentException("INVALID_ARGUMENT: severity must be LOW, MEDIUM, or HIGH.");
        }
        return create(new CreateProposal(Kind.MAINTENANCE, deviceId, normalizedReason, severity));
    }

    @McpTool(name = "propose_penalty", description = "Create a pending administrative penalty proposal. "
            + "An administrator must approve it. Creation does not apply the penalty.",
            generateOutputSchema = true)
    public ProposalResult proposePenalty(
            @McpToolParam(description = "Positive 64-bit integer ID of the user.") BigInteger user_id,
            @McpToolParam(description = REASON_DESCRIPTION) String reason) {
        return create(new CreateProposal(Kind.PENALTY, targetId(user_id, "user_id"), normalizeReason(reason), null));
    }

    private ProposalResult create(CreateProposal request) {
        boolean pending;
        try {
            pending = queries.hasPendingProposal(request.kind(), request.targetId());
        } catch (NotReadyException e) {
            throw new IllegalStateException("READ_MODEL_NOT_READY: Local read model is not ready.");
        } catch (RuntimeException e) {
            throw internalError(e);
        }
        if (pending) {
            throw new IllegalStateException("LOCAL_PENDING_PROPOSAL: The local read model shows a pending proposal "
                    + "for this kind and target. No creation request was sent.");
        }

        try {
            var confirmed = core.create(request);
            return new ProposalResult(confirmed.id(), confirmed.kind(), confirmed.targetId(), confirmed.reason(),
                    confirmed.severity(), confirmed.status(), confirmed.createdAt());
        } catch (ProposalException e) {
            throw e;
        } catch (RuntimeException e) {
            throw internalError(e);
        }
    }

    private static IllegalStateException internalError(RuntimeException e) {
        log.error("Unexpected proposal tool failure [exception={}]", e.getClass().getName());
        return new IllegalStateException("INTERNAL_ERROR: The proposal operation could not be confirmed.");
    }

    private static long targetId(BigInteger value, String parameter) {
        if (value == null || value.signum() <= 0 || value.bitLength() > 63) {
            throw new IllegalArgumentException("INVALID_ARGUMENT: " + parameter + " must be a positive 64-bit integer.");
        }
        return value.longValue();
    }

    private static String normalizeReason(String reason) {
        if (reason != null) {
            String normalized = reason.strip();
            if (!normalized.isEmpty() && normalized.length() <= 500) {
                return normalized;
            }
        }
        throw new IllegalArgumentException("INVALID_ARGUMENT: reason must contain 1 to 500 characters after trimming.");
    }

    public record ProposalResult(Long proposalId, Kind kind, Long targetId, String reason, Severity severity,
                                 Status status, Instant createdAt) {}
}
