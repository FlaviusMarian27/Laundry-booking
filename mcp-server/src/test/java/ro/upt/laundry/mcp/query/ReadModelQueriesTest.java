package ro.upt.laundry.mcp.query;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ro.upt.laundry.mcp.kafka.ReplayProgress;
import ro.upt.laundry.mcp.model.BookingView;
import ro.upt.laundry.mcp.model.FaultView;
import ro.upt.laundry.mcp.model.ProposalView;
import ro.upt.laundry.mcp.store.BookingStore;
import ro.upt.laundry.mcp.store.DeviceStore;
import ro.upt.laundry.mcp.store.ProposalStore;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReadModelQueriesTest {

    private static final Instant SINCE = Instant.parse("2026-11-15T18:00:00Z");
    private static final Instant BEFORE = SINCE.minusNanos(1);
    private static final Instant AFTER = SINCE.plusNanos(1);

    private final BookingStore bookings = new BookingStore();
    private final DeviceStore devices = new DeviceStore();
    private final ProposalStore proposals = new ProposalStore();
    private final ReplayProgress replay = mock(ReplayProgress.class);
    private final ReadModelQueries queries = new ReadModelQueries(bookings, devices, proposals, replay);

    @BeforeEach
    void setReady() {
        when(replay.isReady()).thenReturn(true);
    }

    @Test
    void filtersBookingsByCreationTimeAndIncludesEveryStatus() {
        bookings.save(booking(1, BEFORE, AFTER));
        bookings.save(booking(2, AFTER, BEFORE));
        bookings.save(booking(9, SINCE, SINCE));
        bookings.save(booking(7, SINCE, SINCE));
        bookings.save(booking(5, SINCE, SINCE));
        bookings.markStarted(9L, AFTER);
        bookings.markCancelled(7L, AFTER, "maintenance");
        bookings.markNoShow(5L, AFTER);

        var result = queries.bookingsSince(SINCE);
        assertThat(result).extracting(BookingView::bookingId).containsExactly(5L, 7L, 9L, 2L);
        assertThat(result).extracting(BookingView::status).containsExactly(
                BookingView.Status.NO_SHOW, BookingView.Status.CANCELLED,
                BookingView.Status.STARTED, BookingView.Status.CREATED);
    }

    @Test
    void usesRecordedNoShowTimeEvenWhenBookingStatusChanges() {
        for (long id : new long[]{1, 2, 3, 5, 9}) {
            bookings.save(booking(id, BEFORE, BEFORE));
        }
        bookings.markNoShow(1L, BEFORE);
        bookings.markNoShow(2L, AFTER);
        bookings.markNoShow(9L, SINCE);
        bookings.markNoShow(5L, SINCE);
        bookings.markCancelled(9L, AFTER, "maintenance");
        bookings.markStarted(5L, AFTER);

        var result = queries.noShowsSince(SINCE);
        assertThat(result).extracting(BookingView::bookingId).containsExactly(5L, 9L, 2L);
        assertThat(result).extracting(BookingView::status).containsExactly(
                BookingView.Status.STARTED, BookingView.Status.CANCELLED, BookingView.Status.NO_SHOW);
    }

    @Test
    void filtersFaultsByReportTimeAndMachineIdsWithExplicitEmptyFilter() {
        devices.recordFault(fault(1, 3, BEFORE));
        devices.recordFault(fault(2, 3, AFTER));
        devices.recordFault(fault(9, 3, SINCE));
        devices.recordFault(fault(5, 4, SINCE));
        devices.recordFault(fault(7, 3, SINCE));

        assertThat(queries.faultsSince(SINCE)).extracting(FaultView::faultId)
                .containsExactly(5L, 7L, 9L, 2L);
        assertThat(queries.faultsSince(SINCE, Set.of(3L))).extracting(FaultView::faultId)
                .containsExactly(7L, 9L, 2L);
        assertThat(queries.faultsSince(SINCE, Set.of())).isEmpty();
        assertThat(queries.faultsSince(SINCE, Set.of(99L))).isEmpty();
    }

    @Test
    void returnsEmptyResultsForAnEmptyProjection() {
        assertThat(queries.bookingsSince(SINCE)).isEmpty();
        assertThat(queries.noShowsSince(SINCE)).isEmpty();
        assertThat(queries.faultsSince(SINCE)).isEmpty();
        assertThat(queries.hasPendingProposal(ProposalView.Kind.PENALTY, 7L)).isFalse();
    }

    @Test
    void findsOnlyPendingProposalsForTheRequestedKindAndTarget() {
        proposals.save(new ProposalView(1L, ProposalView.Kind.MAINTENANCE, 7L, "Faults reported",
                ProposalView.Severity.HIGH, ProposalView.Status.PENDING, SINCE, null, null));
        proposals.save(new ProposalView(2L, ProposalView.Kind.PENALTY, 7L, "No-shows recorded",
                ProposalView.Severity.MEDIUM, ProposalView.Status.PENDING, SINCE, null, null));
        proposals.decide(2L, ProposalView.Status.APPROVED, 1L, AFTER);

        assertThat(queries.hasPendingProposal(ProposalView.Kind.MAINTENANCE, 7L)).isTrue();
        assertThat(queries.hasPendingProposal(ProposalView.Kind.PENALTY, 7L)).isFalse();
        assertThat(queries.hasPendingProposal(ProposalView.Kind.MAINTENANCE, 8L)).isFalse();
    }

    @Test
    void returnedListsAreUnmodifiableAndRetainTheCollectedValues() {
        bookings.save(booking(1, SINCE, SINCE));
        bookings.markNoShow(1L, SINCE);
        devices.recordFault(fault(1, 3, SINCE));

        var bookingResults = queries.bookingsSince(SINCE);
        var noShowResults = queries.noShowsSince(SINCE);
        var faults = queries.faultsSince(SINCE, Set.of(3L));
        assertThatThrownBy(bookingResults::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(noShowResults::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(faults::clear).isInstanceOf(UnsupportedOperationException.class);

        bookings.markCancelled(1L, AFTER, "maintenance");
        devices.recordFault(fault(2, 3, AFTER));
        assertThat(bookingResults).extracting(BookingView::status).containsExactly(BookingView.Status.NO_SHOW);
        assertThat(noShowResults).extracting(BookingView::status).containsExactly(BookingView.Status.NO_SHOW);
        assertThat(faults).extracting(FaultView::faultId).containsExactly(1L);
    }

    @Test
    void rejectsQueriesBeforeReadingStoresWhenProjectionIsUnready() {
        var bookingStore = mock(BookingStore.class);
        var deviceStore = mock(DeviceStore.class);
        var proposalStore = mock(ProposalStore.class);
        var guarded = new ReadModelQueries(bookingStore, deviceStore, proposalStore, replay);
        when(replay.isReady()).thenReturn(false);

        assertThatIllegalStateException().isThrownBy(() -> guarded.bookingsSince(SINCE));
        assertThatIllegalStateException().isThrownBy(() -> guarded.noShowsSince(SINCE));
        assertThatIllegalStateException().isThrownBy(() -> guarded.faultsSince(SINCE));
        assertThatIllegalStateException().isThrownBy(() -> guarded.faultsSince(SINCE, Set.of()));
        assertThatIllegalStateException().isThrownBy(
                () -> guarded.hasPendingProposal(ProposalView.Kind.PENALTY, 7L));
        verifyNoInteractions(bookingStore, deviceStore, proposalStore);
    }

    @Test
    void discardsCollectedResultsWhenProjectionBecomesUnready() {
        var bookingStore = mock(BookingStore.class);
        when(bookingStore.all()).thenReturn(List.of(booking(1, SINCE, SINCE)));
        when(replay.isReady()).thenReturn(true, false);
        var guarded = new ReadModelQueries(bookingStore, devices, proposals, replay);

        assertThatIllegalStateException().isThrownBy(() -> guarded.bookingsSince(SINCE))
                .withMessage("Local read model is not ready");
        verify(bookingStore).all();
    }

    @Test
    void readsAndSortsWhileAnotherThreadUpdatesBookings() throws Exception {
        var ids = LongStream.rangeClosed(1, 50).boxed().toList();
        ids.forEach(id -> bookings.save(booking(id, SINCE, SINCE)));
        var startRound = new CyclicBarrier(2);
        try (var workers = Executors.newSingleThreadExecutor()) {
            var writer = workers.submit(() -> {
                for (int round = 0; round < 10; round++) {
                    startRound.await(5, TimeUnit.SECONDS);
                    for (long id : ids) {
                        bookings.markNoShow(id, AFTER);
                        bookings.markCancelled(id, AFTER, "maintenance");
                    }
                }
                return null;
            });
            for (int round = 0; round < 10; round++) {
                startRound.await(5, TimeUnit.SECONDS);
                assertThat(queries.bookingsSince(SINCE)).extracting(BookingView::bookingId)
                        .containsExactlyElementsOf(ids);
                assertThat(queries.noShowsSince(SINCE)).allSatisfy(
                        booking -> assertThat(booking.noShowAt()).isEqualTo(AFTER));
            }
            writer.get(5, TimeUnit.SECONDS);
        }
        assertThat(queries.noShowsSince(SINCE)).extracting(BookingView::bookingId)
                .containsExactlyElementsOf(ids);
    }

    private static BookingView booking(long id, Instant createdAt, Instant startTime) {
        return new BookingView(id, 7L, 3L, startTime, startTime.plusSeconds(3600), createdAt,
                null, null, null, null, BookingView.Status.CREATED);
    }

    private static FaultView fault(long id, long machineId, Instant reportedAt) {
        return new FaultView(id, machineId, 7L, "Water does not drain", reportedAt);
    }
}
