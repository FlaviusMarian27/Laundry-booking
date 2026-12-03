package ro.upt.laundry.mcp.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component
public class CoreMachineClient {

    private static final ParameterizedTypeReference<List<Machine>> MACHINE_LIST =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;

    public CoreMachineClient(@Value("${core-service.base-url}") String baseUrl,
                             @Value("${core-service.connect-timeout}") Duration connectTimeout,
                             @Value("${core-service.read-timeout}") Duration readTimeout) {
        var httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    public List<Machine> listMachines() {
        List<Machine> machines;
        try {
            machines = restClient.get().uri("/machines").accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw new InventoryException("CORE_SERVICE_UNAVAILABLE: Machine inventory request failed.");
                    })
                    .body(MACHINE_LIST);
        } catch (ResourceAccessException e) {
            throw new InventoryException("CORE_SERVICE_UNAVAILABLE: Machine inventory could not be reached.");
        } catch (RestClientException e) {
            throw invalidInventory();
        }

        if (machines == null) {
            throw invalidInventory();
        }
        Set<Long> ids = new HashSet<>();
        for (Machine machine : machines) {
            if (machine == null || machine.id() == null || machine.id() <= 0 || !ids.add(machine.id())
                    || machine.name() == null || machine.name().isBlank()
                    || machine.building() == null || machine.building().isBlank()
                    || machine.type() == null || machine.status() == null) {
                throw invalidInventory();
            }
        }
        return List.copyOf(machines);
    }

    private static InventoryException invalidInventory() {
        return new InventoryException("CORE_SERVICE_INVALID_RESPONSE: Machine inventory response is invalid.");
    }

    public record Machine(Long id, String name, MachineType type, String building, MachineStatus status) {}

    public enum MachineType { WASHER, DRYER }

    public enum MachineStatus { AVAILABLE, MAINTENANCE }

    public static final class InventoryException extends RuntimeException {
        private InventoryException(String message) {
            super(message);
        }
    }
}
