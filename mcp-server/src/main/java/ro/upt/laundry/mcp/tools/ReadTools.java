package ro.upt.laundry.mcp.tools;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.client.CoreMachineClient;
import ro.upt.laundry.mcp.client.CoreMachineClient.InventoryException;
import ro.upt.laundry.mcp.client.CoreMachineClient.Machine;
import ro.upt.laundry.mcp.model.BookingView;
import ro.upt.laundry.mcp.model.FaultView;
import ro.upt.laundry.mcp.query.ReadModelQueries;
import ro.upt.laundry.mcp.query.ReadModelQueries.NotReadyException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Component
public class ReadTools {

    private static final Logger log = LoggerFactory.getLogger(ReadTools.class);
    private static final String SINCE_DESCRIPTION =
            "Inclusive lower bound as an ISO 8601 timestamp with an explicit UTC offset or Z.";

    private final ReadModelQueries queries;
    private final CoreMachineClient machines;

    public ReadTools(ReadModelQueries queries, CoreMachineClient machines) {
        this.queries = queries;
        this.machines = machines;
    }

    @McpTool(name = "get_bookings", description = "List bookings created at or after since, in any current status.",
            generateOutputSchema = true)
    public BookingsResult getBookings(@McpToolParam(description = SINCE_DESCRIPTION) String since) {
        Instant cutoff = parseSince(since);
        return read(() -> new BookingsResult(queries.bookingsSince(cutoff).stream()
                .map(Booking::from).toList()));
    }

    @McpTool(name = "get_noshows", description = "List bookings with a no-show recorded at or after since. "
            + "A later status change does not remove a recorded no-show.", generateOutputSchema = true)
    public NoShowsResult getNoShows(@McpToolParam(description = SINCE_DESCRIPTION) String since) {
        Instant cutoff = parseSince(since);
        return read(() -> new NoShowsResult(queries.noShowsSince(cutoff).stream()
                .map(Booking::from).toList()));
    }

    @McpTool(name = "get_device_errors", description = "List faults reported at or after since for machines "
            + "currently assigned to the specified building in Core Service.", generateOutputSchema = true)
    public DeviceErrorsResult getDeviceErrors(
            @McpToolParam(description = SINCE_DESCRIPTION) String since,
            @McpToolParam(required = true, description = "Non-blank building identifier from Core Service. "
                    + "Matches the whole identifier, ignoring case and surrounding whitespace.") String building) {
        Instant cutoff = parseSince(since);
        if (building == null || building.isBlank()) {
            throw new IllegalArgumentException("INVALID_ARGUMENT: building must be a non-blank string.");
        }
        String normalized = normalizeBuilding(building);

        return read(() -> {
            queries.requireReady();
            var matchingMachines = machines.listMachines().stream()
                    .filter(machine -> normalizeBuilding(machine.building()).equals(normalized))
                    .collect(Collectors.toMap(Machine::id, Function.identity()));
            return new DeviceErrorsResult(queries.faultsSince(cutoff, matchingMachines.keySet()).stream()
                    .map(fault -> DeviceError.from(fault, matchingMachines.get(fault.machineId())))
                    .toList());
        });
    }

    private static Instant parseSince(String since) {
        if (since != null) {
            try {
                return OffsetDateTime.parse(since).toInstant();
            } catch (DateTimeParseException ignored) {
                // Return the same client error without echoing the supplied value.
            }
        }
        throw new IllegalArgumentException(
                "INVALID_ARGUMENT: since must be an ISO 8601 timestamp with an explicit UTC offset or Z.");
    }

    private static String normalizeBuilding(String building) {
        return building.strip().toLowerCase(Locale.ROOT);
    }

    private static <T> T read(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (NotReadyException e) {
            throw new IllegalStateException("READ_MODEL_NOT_READY: Local read model is not ready.");
        } catch (InventoryException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("Unexpected read tool failure [exception={}]", e.getClass().getName());
            throw new IllegalStateException("INTERNAL_ERROR: The read operation failed.");
        }
    }

    public record BookingsResult(List<Booking> bookings) {}

    public record NoShowsResult(List<Booking> noShows) {}

    public record DeviceErrorsResult(List<DeviceError> deviceErrors) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Booking(Long bookingId, Long userId, Long machineId, Instant startTime, Instant endTime,
                          Instant createdAt, @Nullable Instant startedAt, @Nullable Instant cancelledAt,
                          @Nullable Instant noShowAt, @Nullable String cancellationReason, BookingView.Status status) {
        static Booking from(BookingView booking) {
            return new Booking(booking.bookingId(), booking.userId(), booking.machineId(),
                    booking.startTime(), booking.endTime(), booking.createdAt(), booking.startedAt(),
                    booking.cancelledAt(), booking.noShowAt(), booking.cancellationReason(), booking.status());
        }
    }

    public record DeviceError(Long faultId, Long machineId, String machineName, String building,
                              Long reportedBy, String description, Instant reportedAt) {
        static DeviceError from(FaultView fault, Machine machine) {
            return new DeviceError(fault.faultId(), fault.machineId(), machine.name(), machine.building(),
                    fault.reportedBy(), fault.description(), fault.reportedAt());
        }
    }
}
