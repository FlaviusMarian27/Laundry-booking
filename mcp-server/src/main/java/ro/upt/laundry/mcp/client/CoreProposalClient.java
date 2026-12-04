package ro.upt.laundry.mcp.client;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import ro.upt.laundry.mcp.model.ProposalView.Kind;
import ro.upt.laundry.mcp.model.ProposalView.Severity;
import ro.upt.laundry.mcp.model.ProposalView.Status;

import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Instant;

@Component
public class CoreProposalClient {

    private final RestClient restClient;

    public CoreProposalClient(@Qualifier("coreRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public ProposalResponse create(CreateProposal request) {
        ProposalResponse response;
        try {
            response = restClient.post().uri("/proposals")
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(status -> status.value() != 201, (httpRequest, httpResponse) -> {
                        throw rejected(httpResponse.getStatusCode().value(), request.kind());
                    })
                    .body(ProposalResponse.class);
        } catch (ResourceAccessException e) {
            if (e.contains(ConnectException.class) || e.contains(HttpConnectTimeoutException.class)
                    || e.contains(UnknownHostException.class) || e.contains(UnresolvedAddressException.class)) {
                throw new ProposalException("CORE_SERVICE_UNAVAILABLE: Could not connect to Core Service.");
            }
            throw uncertainOutcome();
        } catch (RestClientException e) {
            if (NestedExceptionUtils.getMostSpecificCause(e) instanceof IOException) {
                throw uncertainOutcome();
            }
            throw invalidResponse();
        }

        Severity expectedSeverity = request.severity() == null ? Severity.MEDIUM : request.severity();
        if (response == null || response.id() == null || response.id() <= 0
                || response.kind() != request.kind() || !request.targetId().equals(response.targetId())
                || !request.reason().equals(response.reason()) || response.severity() != expectedSeverity
                || response.status() != Status.PENDING || response.createdAt() == null
                || response.decidedBy() != null || response.decidedAt() != null) {
            throw invalidResponse();
        }
        return response;
    }

    private static ProposalException rejected(int status, Kind kind) {
        return switch (status) {
            case 404 -> new ProposalException(kind == Kind.MAINTENANCE
                    ? "TARGET_NOT_FOUND: Core Service could not find the machine."
                    : "TARGET_NOT_FOUND: Core Service could not find the user.");
            case 409 -> new ProposalException(kind == Kind.MAINTENANCE
                    ? "PROPOSAL_CONFLICT: A pending proposal may already exist or the machine may already be under maintenance."
                    : "PROPOSAL_CONFLICT: Core Service reported a conflict for the user.");
            case 408, 500, 502, 504 -> uncertainOutcome();
            case 503 -> new ProposalException(
                    "CORE_SERVICE_UNAVAILABLE: Core Service did not confirm proposal creation.");
            default -> status >= 400 && status < 500
                    ? new ProposalException("CORE_REQUEST_REJECTED: Core Service rejected the proposal request.")
                    : invalidResponse();
        };
    }

    private static ProposalException uncertainOutcome() {
        return new ProposalException("PROPOSAL_OUTCOME_UNCERTAIN: Core Service may have created the proposal. "
                + "Verify its status before trying again.");
    }

    private static ProposalException invalidResponse() {
        return new ProposalException("CORE_SERVICE_INVALID_RESPONSE: Core Service did not send a valid "
                + "proposal confirmation. Verify its status before trying again.");
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CreateProposal(Kind kind, Long targetId, String reason, @Nullable Severity severity) {}

    public record ProposalResponse(Long id, Kind kind, Long targetId, String reason, Severity severity,
                                   Status status, Instant createdAt, @Nullable Long decidedBy,
                                   @Nullable Instant decidedAt) {}

    public static final class ProposalException extends RuntimeException {
        private ProposalException(String message) {
            super(message);
        }
    }
}
