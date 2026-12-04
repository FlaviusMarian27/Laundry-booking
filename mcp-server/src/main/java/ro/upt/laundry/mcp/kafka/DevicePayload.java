package ro.upt.laundry.mcp.kafka;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record DevicePayload(
        Long machineId,
        Long faultId,
        Long reportedBy,
        String description,
        Instant reportedAt,
        Long proposalId,
        Instant openedAt,
        Instant closedAt
) {
}
