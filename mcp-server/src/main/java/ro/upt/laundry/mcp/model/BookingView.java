package ro.upt.laundry.mcp.model;

import java.time.Instant;

public record BookingView(
        Long bookingId,
        Long userId,
        Long machineId,
        Instant startTime,
        Instant endTime,
        Instant createdAt,
        Instant startedAt,
        Instant cancelledAt,
        Instant noShowAt,
        String cancellationReason,
        Status status
) {

    public enum Status {
        CREATED,
        STARTED,
        CANCELLED,
        NO_SHOW
    }

    public BookingView withStarted(Instant startedAt) {
        return new BookingView(
                bookingId, userId, machineId,
                startTime, endTime, createdAt,
                startedAt, cancelledAt, noShowAt,
                cancellationReason, Status.STARTED
        );
    }

    public BookingView withCancelled(
            Instant cancelledAt, String reason) {

        return new BookingView(
                bookingId, userId, machineId,
                startTime, endTime, createdAt,
                startedAt, cancelledAt, noShowAt,
                reason, Status.CANCELLED
        );
    }

    public BookingView withNoShow(Instant noShowAt) {
        return new BookingView(
                bookingId, userId, machineId,
                startTime, endTime, createdAt,
                startedAt, cancelledAt, noShowAt,
                cancellationReason, Status.NO_SHOW
        );
    }
}
