package ro.upt.laundry.mcp.store;

import org.springframework.stereotype.Component;
import ro.upt.laundry.mcp.model.BookingView;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class BookingStore {

    private final Map<Long, BookingView> bookings =
            new ConcurrentHashMap<>();

    private final Set<String> processedEventIds =
            ConcurrentHashMap.newKeySet();

    public boolean isProcessed(String eventId) {
        return processedEventIds.contains(eventId);
    }

    public void markProcessed(String eventId) {
        processedEventIds.add(eventId);
    }

    public void save(BookingView booking) {
        bookings.put(booking.bookingId(), booking);
    }

    public Optional<BookingView> findById(Long bookingId) {
        return Optional.ofNullable(bookings.get(bookingId));
    }

    public boolean markStarted(
            Long bookingId, Instant startedAt) {

        return bookings.computeIfPresent(
                bookingId,
                (id, booking) -> booking.withStarted(startedAt)
        ) != null;
    }

    public boolean markCancelled(
            Long bookingId,
            Instant cancelledAt,
            String reason) {

        return bookings.computeIfPresent(
                bookingId,
                (id, booking) ->
                        booking.withCancelled(cancelledAt, reason)
        ) != null;
    }

    public boolean markNoShow(
            Long bookingId, Instant noShowAt) {

        return bookings.computeIfPresent(
                bookingId,
                (id, booking) -> booking.withNoShow(noShowAt)
        ) != null;
    }

    public List<BookingView> all() {
        return bookings.values()
                .stream()
                .sorted(Comparator.comparing(BookingView::bookingId))
                .toList();
    }

    public int size() {
        return bookings.size();
    }
}
