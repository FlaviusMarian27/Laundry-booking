package ro.upt.laundry.mcp.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CoreMachineClientTest {

    @Test
    void readsTypedInventoryAndAcceptsAnEmptyArray() throws Exception {
        try (var core = new CoreInventoryStub()) {
            CoreMachineClient client = client(core.baseUrl());
            assertThat(client.listMachines()).isEmpty();
            core.respond(200, """
                    [{"id":3,"name":"Washer 03","building":"B","type":"WASHER","status":"AVAILABLE","extra":true}]
                    """);
            assertThat(client.listMachines()).containsExactly(new CoreMachineClient.Machine(
                    3L, "Washer 03", CoreMachineClient.MachineType.WASHER,
                    "B", CoreMachineClient.MachineStatus.AVAILABLE));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{}", "{invalid", "[null]", "[{\"id\":3}]", """
            [{"id":3,"name":"Washer","building":" ","type":"WASHER","status":"AVAILABLE"}]
            """, """
            [{"id":3,"name":"Washer","building":"A","type":"INVALID","status":"AVAILABLE"}]
            """, """
            [{"id":3,"name":"Washer","building":"A","type":"WASHER","status":"AVAILABLE"},
             {"id":3,"name":"Washer","building":"B","type":"WASHER","status":"AVAILABLE"}]
            """})
    void rejectsMalformedOrInconsistentInventory(String body) throws Exception {
        try (var core = new CoreInventoryStub()) {
            core.respond(200, body);
            assertThatThrownBy(client(core.baseUrl())::listMachines)
                    .isInstanceOf(CoreMachineClient.InventoryException.class)
                    .hasMessageStartingWith("CORE_SERVICE_INVALID_RESPONSE:");
        }
    }

    @Test
    void reportsHttpFailuresAndConnectionLossWithoutForwardingDetails() throws Exception {
        CoreMachineClient client;
        try (var core = new CoreInventoryStub()) {
            client = client(core.baseUrl());
            core.respond(503, "{\"message\":\"private-marker\"}");
            assertThatThrownBy(client::listMachines)
                    .isInstanceOf(CoreMachineClient.InventoryException.class)
                    .hasMessageStartingWith("CORE_SERVICE_UNAVAILABLE:")
                    .hasMessageNotContaining("private-marker")
                    .hasNoCause();
        }
        assertThatThrownBy(client::listMachines)
                .isInstanceOf(CoreMachineClient.InventoryException.class)
                .hasMessageStartingWith("CORE_SERVICE_UNAVAILABLE:")
                .hasMessageNotContaining("127.0.0.1")
                .hasNoCause();
    }

    @Test
    void appliesTheConfiguredReadTimeout() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/machines", exchange -> {
            try (exchange) {
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var client = new CoreMachineClient(new CoreRestConfiguration().coreRestClient(
                    "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(2), Duration.ofMillis(500)));
            assertThatThrownBy(client::listMachines)
                    .isInstanceOf(CoreMachineClient.InventoryException.class)
                    .hasMessageStartingWith("CORE_SERVICE_UNAVAILABLE:");
            assertThat(entered.getCount()).isZero();
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    private static CoreMachineClient client(String baseUrl) {
        return new CoreMachineClient(new CoreRestConfiguration()
                .coreRestClient(baseUrl, Duration.ofSeconds(1), Duration.ofSeconds(2)));
    }
}
