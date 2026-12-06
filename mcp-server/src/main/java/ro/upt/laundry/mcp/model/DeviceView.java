package ro.upt.laundry.mcp.model;

import java.time.Instant;

public record DeviceView(
        Long machineId,
        Status status,
        Long maintenanceProposalId,
        Instant maintenanceOpenedAt,
        Instant maintenanceClosedAt
) {

    public enum Status {
        AVAILABLE,
        MAINTENANCE
    }
}
