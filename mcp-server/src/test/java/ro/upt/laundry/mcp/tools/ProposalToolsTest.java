package ro.upt.laundry.mcp.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import ro.upt.laundry.mcp.client.CoreProposalClient;
import ro.upt.laundry.mcp.client.CoreProposalClient.CreateProposal;
import ro.upt.laundry.mcp.client.CoreProposalClient.ProposalResponse;
import ro.upt.laundry.mcp.kafka.ReplayProgress;
import ro.upt.laundry.mcp.model.ProposalView;
import ro.upt.laundry.mcp.model.ProposalView.Kind;
import ro.upt.laundry.mcp.model.ProposalView.Severity;
import ro.upt.laundry.mcp.model.ProposalView.Status;
import ro.upt.laundry.mcp.query.ReadModelQueries;
import ro.upt.laundry.mcp.store.BookingStore;
import ro.upt.laundry.mcp.store.DeviceStore;
import ro.upt.laundry.mcp.store.ProposalStore;

import java.math.BigInteger;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProposalToolsTest {

    private static final BigInteger TARGET = BigInteger.valueOf(3);
    private static final Instant CREATED = Instant.parse("2026-11-15T18:00:00Z");

    private final ReplayProgress replay = mock(ReplayProgress.class);
    private final ProposalStore store = new ProposalStore();
    private final CoreProposalClient core = mock(CoreProposalClient.class);
    private final ProposalTools tools = new ProposalTools(
            new ReadModelQueries(new BookingStore(), new DeviceStore(), store, replay), core);

    @BeforeEach
    void setReady() {
        when(replay.isReady()).thenReturn(true);
    }

    @ParameterizedTest
    @EnumSource(Severity.class)
    void acceptsEverySeverityAndAReasonAtTheTrimmedLimit(Severity severity) {
        String reason = "x".repeat(500);
        var request = new CreateProposal(Kind.MAINTENANCE, Long.MAX_VALUE, reason, severity);
        when(core.create(request)).thenReturn(new ProposalResponse(
                9L, Kind.MAINTENANCE, Long.MAX_VALUE, reason, severity, Status.PENDING, CREATED, null, null));
        assertThat(tools.proposeMaintenance(BigInteger.valueOf(Long.MAX_VALUE), "  " + reason + " ", severity))
                .isEqualTo(new ProposalTools.ProposalResult(9L, Kind.MAINTENANCE, Long.MAX_VALUE, reason,
                        severity, Status.PENDING, CREATED));
        assertThat(store.size()).isZero();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "-1", "9223372036854775808"})
    void rejectsMissingNonPositiveAndOutOfRangeTargets(String target) {
        BigInteger id = target == null ? null : new BigInteger(target);
        assertThatIllegalArgumentException().isThrownBy(() -> tools.proposeMaintenance(id, "Fault", Severity.LOW))
                .withMessageContaining("device_id");
        assertThatIllegalArgumentException().isThrownBy(() -> tools.proposePenalty(id, "No-show"))
                .withMessageContaining("user_id");
        verifyNoInteractions(core);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t\n"})
    void rejectsBlankReasons(String reason) {
        assertThatIllegalArgumentException().isThrownBy(() -> tools.proposePenalty(TARGET, reason))
                .withMessageContaining("reason");
        assertThatIllegalArgumentException().isThrownBy(() -> tools.proposeMaintenance(TARGET, reason, Severity.HIGH))
                .withMessageContaining("reason");
        verifyNoInteractions(core);
    }

    @Test
    void rejectsOversizeReasonAndMissingSeverity() {
        assertThatIllegalArgumentException().isThrownBy(() -> tools.proposePenalty(TARGET, "x".repeat(501)))
                .withMessageContaining("500");
        assertThatIllegalArgumentException().isThrownBy(() -> tools.proposeMaintenance(TARGET, "Fault", null))
                .withMessageContaining("severity");
        verifyNoInteractions(core);
    }

    @Test
    void skipsPostForLocalPendingProposalAndForUnreadyProjection() {
        store.save(new ProposalView(9L, Kind.MAINTENANCE, 3L, "Fault", Severity.LOW,
                Status.PENDING, CREATED, null, null));
        assertThatIllegalStateException().isThrownBy(() -> tools.proposeMaintenance(TARGET, "Fault", Severity.LOW))
                .withMessageStartingWith("LOCAL_PENDING_PROPOSAL:");
        when(replay.isReady()).thenReturn(false);
        assertThatIllegalStateException().isThrownBy(() -> tools.proposePenalty(TARGET, "No-show"))
                .withMessageStartingWith("READ_MODEL_NOT_READY:");
        verifyNoInteractions(core);
    }

    @Test
    void keepsConfirmedCoreResponseEvenIfReadinessChangesDuringThePost() {
        var request = new CreateProposal(Kind.PENALTY, 3L, "No-show", null);
        when(core.create(request)).thenAnswer(invocation -> {
            when(replay.isReady()).thenReturn(false);
            return new ProposalResponse(10L, Kind.PENALTY, 3L, "No-show", Severity.MEDIUM,
                    Status.PENDING, CREATED, null, null);
        });
        assertThat(tools.proposePenalty(TARGET, " No-show ")).isEqualTo(
                new ProposalTools.ProposalResult(10L, Kind.PENALTY, 3L, "No-show", Severity.MEDIUM,
                        Status.PENDING, CREATED));
        assertThat(store.size()).isZero();
    }
}
