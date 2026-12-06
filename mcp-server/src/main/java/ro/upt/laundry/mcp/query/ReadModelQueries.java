package ro.upt.laundry.mcp.query;

import org.springframework.stereotype.Service;
import ro.upt.laundry.mcp.kafka.ReplayProgress;
import ro.upt.laundry.mcp.model.BookingView;
import ro.upt.laundry.mcp.model.FaultView;
import ro.upt.laundry.mcp.model.ProposalView;
import ro.upt.laundry.mcp.store.BookingStore;
import ro.upt.laundry.mcp.store.DeviceStore;
import ro.upt.laundry.mcp.store.ProposalStore;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

@Service
public class ReadModelQueries {

    private final BookingStore bookings;
    private final DeviceStore devices;
    private final ProposalStore proposals;
    private final ReplayProgress replay;

    public ReadModelQueries(BookingStore bookings, DeviceStore devices, ProposalStore proposals,
                            ReplayProgress replay) {
        this.bookings = bookings;
        this.devices = devices;
        this.proposals = proposals;
        this.replay = replay;
    }

    public List<BookingView> bookingsSince(Instant since) {
        Objects.requireNonNull(since, "since");
        return readWhenReady(() -> bookings.all().stream()
                .filter(booking -> !booking.createdAt().isBefore(since))
                .sorted(Comparator.comparing(BookingView::createdAt).thenComparing(BookingView::bookingId))
                .toList());
    }

    public List<BookingView> noShowsSince(Instant since) {
        Objects.requireNonNull(since, "since");
        return readWhenReady(() -> bookings.all().stream()
                .filter(booking -> booking.noShowAt() != null && !booking.noShowAt().isBefore(since))
                .sorted(Comparator.comparing(BookingView::noShowAt).thenComparing(BookingView::bookingId))
                .toList());
    }

    public List<FaultView> faultsSince(Instant since) {
        return faultsSince(since, fault -> true);
    }

    public List<FaultView> faultsSince(Instant since, Set<Long> machineIds) {
        Set<Long> ids = Set.copyOf(machineIds);
        return faultsSince(since, fault -> ids.contains(fault.machineId()));
    }

    private List<FaultView> faultsSince(Instant since, Predicate<FaultView> matchesMachine) {
        Objects.requireNonNull(since, "since");
        return readWhenReady(() -> devices.allFaults().stream()
                .filter(fault -> !fault.reportedAt().isBefore(since) && matchesMachine.test(fault))
                .sorted(Comparator.comparing(FaultView::reportedAt).thenComparing(FaultView::faultId))
                .toList());
    }

    /**
     * Advisory lookup in the local projection. Core Service enforces uniqueness when creating a proposal.
     */
    public boolean hasPendingProposal(ProposalView.Kind kind, Long targetId) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(targetId, "targetId");
        return readWhenReady(() -> proposals.all().stream()
                .anyMatch(proposal -> proposal.status() == ProposalView.Status.PENDING
                        && proposal.kind() == kind && targetId.equals(proposal.targetId())));
    }

    private <T> T readWhenReady(Supplier<T> read) {
        requireReady();
        T result = read.get();
        requireReady();
        return result;
    }

    public void requireReady() {
        if (!replay.isReady()) {
            throw new NotReadyException();
        }
    }

    public static final class NotReadyException extends IllegalStateException {
        private NotReadyException() {
            super("Local read model is not ready");
        }
    }
}
