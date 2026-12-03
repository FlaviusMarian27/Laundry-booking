package ro.upt.laundry.mcp.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

public final class CoreInventoryStub implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService requestsExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicInteger requests = new AtomicInteger();
    private final ConcurrentLinkedQueue<String> proposalRequests = new ConcurrentLinkedQueue<>();
    private volatile Response response = new Response(200, "[]");
    private volatile Function<String, Response> createProposal = body -> new Response(503, "{}");

    public CoreInventoryStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/machines", exchange -> {
            try (exchange) {
                if (!exchange.getRequestMethod().equals("GET") || !exchange.getRequestURI().toString().equals("/machines")) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                requests.incrementAndGet();
                Response current = response;
                respond(exchange, current);
            }
        });
        server.createContext("/proposals", exchange -> {
            try (exchange) {
                if (!exchange.getRequestMethod().equals("POST")
                        || !exchange.getRequestURI().toString().equals("/proposals")) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                proposalRequests.add(body);
                respond(exchange, createProposal.apply(body));
            }
        });
        server.setExecutor(requestsExecutor);
        server.start();
    }

    public void respond(int status, String body) {
        response = new Response(status, body);
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public int requests() {
        return requests.get();
    }

    public void respondToProposals(Function<String, Response> handler) {
        createProposal = handler;
    }

    public List<String> proposalRequests() {
        return List.copyOf(proposalRequests);
    }

    private static void respond(HttpExchange exchange, Response response) throws IOException {
        byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(response.status(), body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        server.stop(0);
        requestsExecutor.close();
    }

    public record Response(int status, String body) {}
}
