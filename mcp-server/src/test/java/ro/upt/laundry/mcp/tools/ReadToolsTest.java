package ro.upt.laundry.mcp.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ro.upt.laundry.mcp.client.CoreMachineClient;
import ro.upt.laundry.mcp.client.CoreMachineClient.Machine;
import ro.upt.laundry.mcp.client.CoreMachineClient.MachineStatus;
import ro.upt.laundry.mcp.client.CoreMachineClient.MachineType;
import ro.upt.laundry.mcp.kafka.ReplayProgress;
import ro.upt.laundry.mcp.model.BookingView;
import ro.upt.laundry.mcp.model.FaultView;
import ro.upt.laundry.mcp.query.ReadModelQueries;
import ro.upt.laundry.mcp.store.BookingStore;
import ro.upt.laundry.mcp.store.DeviceStore;
import ro.upt.laundry.mcp.store.ProposalStore;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReadToolsTest {

    private static final String SINCE = "2026-11-15T18:00:00Z";
    private static final Instant LIMIT = Instant.parse(SINCE);

    private final ReplayProgress replay = mock(ReplayProgress.class);
    private final CoreMachineClient core = mock(CoreMachineClient.class);
    private final BookingStore bookings = new BookingStore();
    private final DeviceStore devices = new DeviceStore();
    private final ReadTools tools = new ReadTools(
            new ReadModelQueries(bookings, devices, new ProposalStore(), replay), core);

    @BeforeEach
    void ready() {
        when(replay.isReady()).thenReturn(true);
    }

    @Test
    void equivalentOffsetsIncludeTheSameBoundaryBookingAndNoShow() {
        bookings.save(new BookingView(42L, 7L, 3L, LIMIT.minusSeconds(3600), LIMIT.plusSeconds(3600), LIMIT,
                null, null, null, null, BookingView.Status.CREATED));
        bookings.markNoShow(42L, LIMIT);
        bookings.markCancelled(42L, LIMIT.plusSeconds(5), "maintenance");

        assertThat(tools.getBookings("2026-11-15T20:00:00+02:00")).isEqualTo(tools.getBookings(SINCE));
        assertThat(tools.getBookings(SINCE).bookings()).extracting(ReadTools.Booking::bookingId).containsExactly(42L);
        assertThat(tools.getNoShows("2026-11-15T13:00:00-05:00").noShows()).singleElement().satisfies(booking -> {
            assertThat(booking.status()).isEqualTo(BookingView.Status.CANCELLED);
            assertThat(booking.noShowAt()).isEqualTo(LIMIT);
        });
        assertThat(tools.getBookings("2026-11-15T18:00:00.001Z").bookings()).isEmpty();
        assertThat(tools.getNoShows("2026-11-15T18:00:00.001Z").noShows()).isEmpty();
        verifyNoInteractions(core);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "2026-11-15", "2026-11-15T18:00:00", "2026-02-30T00:00:00Z", "private-marker"})
    void rejectsInvalidSinceForAllTools(String since) {
        assertThatIllegalArgumentException().isThrownBy(() -> tools.getBookings(since))
                .withMessageContaining("INVALID_ARGUMENT: since").withMessageNotContaining("private-marker");
        assertThatIllegalArgumentException().isThrownBy(() -> tools.getNoShows(since))
                .withMessageContaining("INVALID_ARGUMENT: since");
        assertThatIllegalArgumentException().isThrownBy(() -> tools.getDeviceErrors(since, "A"))
                .withMessageContaining("INVALID_ARGUMENT: since");
        verifyNoInteractions(core);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    void rejectsBlankBuildingBeforeCallingCore(String building) {
        assertThatIllegalArgumentException().isThrownBy(() -> tools.getDeviceErrors(SINCE, building))
                .withMessageContaining("INVALID_ARGUMENT: building");
        verifyNoInteractions(core);
    }

    @Test
    void usesLocaleNeutralBuildingMatchingAndReturnsTheCoreValue() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            when(core.listMachines()).thenReturn(List.of(machine(3L, "  Wing I  "), machine(4L, "Wing II")));
            devices.recordFault(new FaultView(15L, 3L, 7L, "Boundary fault", LIMIT));
            devices.recordFault(new FaultView(16L, 3L, 7L, "Earlier fault", LIMIT.minusNanos(1)));
            devices.recordFault(new FaultView(17L, 4L, 7L, "Other building", LIMIT));

            assertThat(tools.getDeviceErrors(SINCE, " wing i ").deviceErrors())
                    .containsExactly(new ReadTools.DeviceError(15L, 3L, "Machine 3", "  Wing I  ",
                            7L, "Boundary fault", LIMIT));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "*", "all"})
    void returnsEmptyForAnIdentifierWithoutMatchingMachines(String building) {
        when(core.listMachines()).thenReturn(List.of(machine(3L, "A")));
        devices.recordFault(new FaultView(15L, 3L, 7L, "Reported fault", LIMIT));

        assertThat(tools.getDeviceErrors(SINCE, building).deviceErrors()).isEmpty();
    }

    @Test
    void rejectsAllReadsWhenUnreadyAndAvoidsCallingCore() {
        when(replay.isReady()).thenReturn(false);
        assertThatIllegalStateException().isThrownBy(() -> tools.getBookings(SINCE))
                .withMessageStartingWith("READ_MODEL_NOT_READY:");
        assertThatIllegalStateException().isThrownBy(() -> tools.getNoShows(SINCE))
                .withMessageStartingWith("READ_MODEL_NOT_READY:");
        assertThatIllegalStateException().isThrownBy(() -> tools.getDeviceErrors(SINCE, "A"))
                .withMessageStartingWith("READ_MODEL_NOT_READY:");
        verifyNoInteractions(core);
    }

    @Test
    void rejectsTheResultIfReadinessChangesDuringTheInventoryRequest() {
        when(core.listMachines()).thenAnswer(invocation -> {
            when(replay.isReady()).thenReturn(false);
            return List.of(machine(3L, "A"));
        });
        assertThatIllegalStateException().isThrownBy(() -> tools.getDeviceErrors(SINCE, "A"))
                .withMessageStartingWith("READ_MODEL_NOT_READY:");
    }

    @Test
    void replacesUnexpectedFailuresWithASafeToolError() {
        when(core.listMachines()).thenThrow(new IllegalArgumentException("private-marker"));
        assertThatIllegalStateException().isThrownBy(() -> tools.getDeviceErrors(SINCE, "A"))
                .withMessageStartingWith("INTERNAL_ERROR:").withMessageNotContaining("private-marker").withNoCause();
    }

    private static Machine machine(long id, String building) {
        return new Machine(id, "Machine " + id, MachineType.WASHER, building, MachineStatus.AVAILABLE);
    }
}
