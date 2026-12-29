package org.egov.campaignconnector;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A system with its own JSON format, nothing like DHIS2. */
class PretendRest {

    private static final JsonMapper JSON = new JsonMapper();

    final Map<String, String> stored = new TreeMap<>();
    final List<String> requests = new ArrayList<>();
    String rejected = "";
    private final HttpServer server;

    PretendRest() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    synchronized void reset() {
        stored.clear();
        requests.clear();
        rejected = "";
    }

    private synchronized void handle(HttpExchange x) throws IOException {
        requests.add(x.getRequestMethod() + " " + x.getRequestURI());
        JsonNode body = JSON.readTree(x.getRequestBody().readAllBytes());
        List<String> errors = new ArrayList<>();
        int status = "secret".equals(x.getRequestHeaders().getFirst("X-Api-Key")) ? 200 : 401;
        if (status == 200) {
            for (JsonNode r : body.path("reports")) {
                String key = String.join("|", r.at("/where/site").asString(), r.at("/where/region").asString(), r.path("what").asString(),
                        r.path("from").asString(), r.path("to").asString(), r.path("campaign").asString(), body.path("source").asString());
                if (!r.path("count").isNumber()) errors.add("count is not a number");
                else if (r.path("what").asString().equals(rejected)) errors.add("unknown " + rejected);
                else if (x.getRequestMethod().equals("PUT")) stored.put(key, r.path("count").asString());
                else if (x.getRequestMethod().equals("DELETE")) stored.remove(key);
            }
        }
        byte[] answer = JSON.writeValueAsBytes(Map.of("result", Map.of("status", errors.isEmpty() ? "OK" : "PARTLY", "errors", errors)));
        x.sendResponseHeaders(status, answer.length);
        x.getResponseBody().write(answer);
        x.close();
    }
}
