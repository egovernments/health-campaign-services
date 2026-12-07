package org.egov.excelingestion.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.egov.common.contract.request.RequestInfo;
import org.egov.excelingestion.config.ExcelIngestionConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Calls a real local HTTP server standing in for PDI, so the timeout is exercised for real. */
class PopulationServiceTest {

    private static final int TIMEOUT_MS = 500;

    private static final List<String> GROUPS = List.of("total", "under5");

    private HttpServer server;

    private final AtomicReference<String> responseBody = new AtomicReference<>();

    private final AtomicReference<String> requestBody = new AtomicReference<>();

    private final AtomicInteger delayMs = new AtomicInteger();

    private final AtomicInteger calls = new AtomicInteger();

    private ExcelIngestionConfig config;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/population/v1/boundary-population/_search", exchange -> {
            calls.incrementAndGet();
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            try {
                Thread.sleep(delayMs.get());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            } catch (IOException ignored) {
                // the client gave up (timeout test)
            }
        });
        server.start();

        config = mock(ExcelIngestionConfig.class);
        when(config.getPdiTimeoutMs()).thenReturn(TIMEOUT_MS);
        when(config.isPdiEnabled()).thenReturn(true);
        when(config.getPdiBoundaryPopulationSearchUrl()).thenReturn(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/population/v1/boundary-population/_search");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void returnsPopulationPerCode() {
        responseBody.set("{\"BoundaryPopulation\":["
                + "{\"boundaryCode\":\"B1\",\"population\":{\"total\":120,\"under5\":20}},"
                + "{\"boundaryCode\":\"B2\",\"population\":{\"total\":80,\"under5\":null}}]}");

        Map<String, Map<String, Object>> result = service().fetchPopulation(
                "dev", "ADMIN", List.of("B1", "B2", "B3"), GROUPS, new RequestInfo());

        assertEquals(2, result.size());
        assertEquals(120, result.get("B1").get("total"));
        assertEquals(20, result.get("B1").get("under5"));
        assertTrue(requestBody.get().contains("\"hierarchyType\":\"ADMIN\""));
        assertTrue(requestBody.get().contains("\"boundaryCodes\":[\"B1\",\"B2\",\"B3\"]"));
    }

    @Test
    void hungPdiTimesOutAndReturnsEmpty() {
        responseBody.set("{\"BoundaryPopulation\":[]}");
        delayMs.set(TIMEOUT_MS * 4);

        long start = System.currentTimeMillis();
        Map<String, Map<String, Object>> result = service().fetchPopulation(
                "dev", "ADMIN", List.of("B1"), GROUPS, new RequestInfo());
        long elapsed = System.currentTimeMillis() - start;

        assertTrue(result.isEmpty());
        assertTrue(elapsed < TIMEOUT_MS * 3L, "should give up after the timeout, took " + elapsed + " ms");
    }

    @Test
    void pdiDownReturnsEmpty() {
        server.stop(0);

        assertTrue(service().fetchPopulation("dev", "ADMIN", List.of("B1"), GROUPS, new RequestInfo()).isEmpty());
    }

    @Test
    void flagOffDoesNotCallPdi() {
        when(config.isPdiEnabled()).thenReturn(false);

        assertTrue(service().fetchPopulation("dev", "ADMIN", List.of("B1"), GROUPS, new RequestInfo()).isEmpty());
        assertEquals(0, calls.get());
    }

    private PopulationService service() {
        return new PopulationService(config, new ObjectMapper());
    }
}
