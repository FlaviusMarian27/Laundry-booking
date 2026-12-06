package ro.upt.laundry.mcp.store;

import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.DeviceView;
import ro.upt.laundry.mcp.model.FaultView;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class DeviceStore {

    private final Map<Long, DeviceView> devices =
            new ConcurrentHashMap<>();

    private final Map<Long, FaultView> faults =
            new ConcurrentHashMap<>();

    private final Set<String> processedEventIds =
            ConcurrentHashMap.newKeySet();

    public boolean isProcessed(String eventId) {
        return processedEventIds.contains(eventId);
    }

    public void markProcessed(String eventId) {
        processedEventIds.add(eventId);
    }

    public void recordFault(FaultView fault) {
        faults.putIfAbsent(fault.faultId(), fault);
    }

    public void openMaintenance(
            Long machineId,
            Long proposalId,
            Instant openedAt) {

        devices.put(machineId, new DeviceView(
                machineId,
                DeviceView.Status.MAINTENANCE,
                proposalId,
                openedAt,
                null
        ));
    }

    public void closeMaintenance(
            Long machineId,
            Instant closedAt) {

        devices.compute(machineId, (id, previous) ->
                new DeviceView(
                        machineId,
                        DeviceView.Status.AVAILABLE,
                        previous == null
                                ? null
                                : previous.maintenanceProposalId(),
                        previous == null
                                ? null
                                : previous.maintenanceOpenedAt(),
                        closedAt
                )
        );
    }

    public Optional<DeviceView> findById(Long machineId) {
        return Optional.ofNullable(devices.get(machineId));
    }

    public List<DeviceView> allDevices() {
        return devices.values()
                .stream()
                .sorted(Comparator.comparing(DeviceView::machineId))
                .toList();
    }

    public List<FaultView> allFaults() {
        return faults.values()
                .stream()
                .sorted(Comparator.comparing(FaultView::reportedAt))
                .toList();
    }

    public int faultCount() {
        return faults.size();
    }

    public int deviceCount() {
        return devices.size();
    }
}
