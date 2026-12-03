package ro.upt.laundry.mcp.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ro.upt.laundry.mcp.client.CoreInventoryStub.Response;
import ro.upt.laundry.mcp.client.CoreProposalClient.CreateProposal;
import ro.upt.laundry.mcp.model.ProposalView.Kind;
import ro.upt.laundry.mcp.model.ProposalView.Severity;
import ro.upt.laundry.mcp.model.ProposalView.Status;
import tools.jackson.databind.json.JsonMapper;

import java.io.UncheckedIOException;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CoreProposalClientTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final CreateProposal MAINTENANCE = new CreateProposal(Kind.MAINTENANCE, 3L, "Faults", Severity.HIGH);
    private static final String PENDING = """
            {"id":9,"kind":"MAINTENANCE","targetId":3,"reason":"Faults","severity":"HIGH","status":"PENDING",
             "createdAt":"2026-11-15T18:00:00Z","decidedBy":null,"decidedAt":null}
            """;

    @Test
    void postsTypedMaintenancePayloadAndReturnsConfirmedProposal() throws Exception {
        try (var core = new CoreInventoryStub()) {
            core.respondToProposals(body -> new Response(201, PENDING));
            var response = client(core).create(MAINTENANCE);
            assertThat(response.id()).isEqualTo(9L);
            assertThat(response.status()).isEqualTo(Status.PENDING);
            assertThat(response.createdAt()).isEqualTo(Instant.parse("2026-11-15T18:00:00Z"));
            assertThat(core.proposalRequests()).singleElement().satisfies(body ->
                    assertThat(JSON.readTree(body)).isEqualTo(JSON.readTree("""
                            {"kind":"MAINTENANCE","targetId":3,"reason":"Faults","severity":"HIGH"}
                            """)));
        }
    }

    @Test
    void omitsPenaltySeverityAndReturnsTheCoreDefault() throws Exception {
        try (var core = new CoreInventoryStub()) {
            core.respondToProposals(body -> new Response(201, """
                    {"id":10,"kind":"PENALTY","targetId":7,"reason":"No-shows","severity":"MEDIUM",
                     "status":"PENDING","createdAt":"2026-11-15T18:00:00Z"}
                    """));
            var response = client(core).create(new CreateProposal(Kind.PENALTY, 7L, "No-shows", null));
            assertThat(response.severity()).isEqualTo(Severity.MEDIUM);
            assertThat(core.proposalRequests()).singleElement().satisfies(body ->
                    assertThat(JSON.readTree(body)).isEqualTo(JSON.readTree("""
                            {"kind":"PENALTY","targetId":7,"reason":"No-shows"}
                            """)));
        }
    }

    @ParameterizedTest
    @CsvSource({"400, CORE_REQUEST_REJECTED", "404, TARGET_NOT_FOUND", "409, PROPOSAL_CONFLICT",
            "503, CORE_SERVICE_UNAVAILABLE", "502, PROPOSAL_OUTCOME_UNCERTAIN",
            "504, PROPOSAL_OUTCOME_UNCERTAIN", "200, CORE_SERVICE_INVALID_RESPONSE"})
    void handlesStatusesWithoutEchoingTheErrorBodyOrRetrying(int status, String classification) throws Exception {
        try (var core = new CoreInventoryStub()) {
            core.respondToProposals(body -> new Response(status, "private-response-marker"));
            assertThatThrownBy(() -> client(core).create(MAINTENANCE))
                    .isInstanceOf(CoreProposalClient.ProposalException.class)
                    .hasMessageStartingWith(classification + ":")
                    .hasMessageNotContaining("private-response-marker")
                    .hasMessageNotContaining("127.0.0.1")
                    .hasNoCause();
            assertThat(core.proposalRequests()).hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null", "{malformed", """
            {"id":9,"kind":"MAINTENANCE","targetId":3,"reason":"Faults","severity":"HIGH","status":"APPROVED",
             "createdAt":"2026-11-15T18:00:00Z"}
            """, """
            {"id":9,"kind":"MAINTENANCE","targetId":4,"reason":"Faults","severity":"HIGH","status":"PENDING",
             "createdAt":"2026-11-15T18:00:00Z"}
            """})
    void rejectsUnconfirmedOrInconsistentCreationResponses(String body) throws Exception {
        try (var core = new CoreInventoryStub()) {
            core.respondToProposals(request -> new Response(201, body));
            assertThatThrownBy(() -> client(core).create(MAINTENANCE))
                    .hasMessageStartingWith("CORE_SERVICE_INVALID_RESPONSE:")
                    .hasMessageContaining("Verify its status");
            assertThat(core.proposalRequests()).hasSize(1);
        }
    }

    @Test
    void distinguishesAConnectionFailureFromAnUncertainOutcome() throws Exception {
        CoreProposalClient client;
        try (var core = new CoreInventoryStub()) {
            client = client(core);
        }
        assertThatThrownBy(() -> client.create(MAINTENANCE))
                .hasMessageStartingWith("CORE_SERVICE_UNAVAILABLE:")
                .hasMessageNotContaining("127.0.0.1");
    }

    @Test
    void timesOutAfterCoreReceivedTheRequestWithoutRetryingThePost() throws Exception {
        var release = new CountDownLatch(1);
        try (var core = new CoreInventoryStub()) {
            core.respondToProposals(body -> {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new Response(201, PENDING);
            });
            try {
                var client = new CoreProposalClient(new CoreRestConfiguration().coreRestClient(
                        core.baseUrl(), Duration.ofSeconds(2), Duration.ofMillis(500)));
                assertThatThrownBy(() -> client.create(MAINTENANCE))
                        .hasMessageStartingWith("PROPOSAL_OUTCOME_UNCERTAIN:")
                        .hasMessageContaining("may have created");
                assertThat(core.proposalRequests()).hasSize(1);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void interruptedResponseAfterThePostIsUncertainAndIsNotRetried() throws Exception {
        try (var core = new CoreInventoryStub()) {
            core.respondToProposals(body -> {
                throw new UncheckedIOException(new IOException("private-marker"));
            });
            assertThatThrownBy(() -> client(core).create(MAINTENANCE))
                    .hasMessageStartingWith("PROPOSAL_OUTCOME_UNCERTAIN:")
                    .hasMessageNotContaining("private-marker");
            assertThat(core.proposalRequests()).hasSize(1);
        }
    }

    private static CoreProposalClient client(CoreInventoryStub core) {
        return new CoreProposalClient(new CoreRestConfiguration().coreRestClient(
                core.baseUrl(), Duration.ofSeconds(2), Duration.ofSeconds(2)));
    }
}
