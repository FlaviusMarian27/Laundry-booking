package ro.upt.laundry.mcp.model;

import java.time.Instant;

public record FaultView(
        Long faultId,
        Long machineId,
        Long reportedBy,
        String description,
        Instant reportedAt
) {
}
