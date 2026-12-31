package org.egov.dedupe;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** HCM over HTTP with invented children. As in HCM, an update is accepted at once and saved later. */
class FakeHcm {
    static final String TENANT = "demo";
    static final String PROJECT = "project-1";

    final ObjectMapper mapper = new ObjectMapper();
    final Map<String, ObjectNode> saved = new TreeMap<>();
    final List<Runnable> waiting = new ArrayList<>();
    boolean down;
    int updates;
    private final HttpServer server;

    FakeHcm() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void saveUpdates() {
        waiting.forEach(Runnable::run);
        waiting.clear();
    }

    void loseUpdates() {
        waiting.clear();
    }

    ObjectNode put(Entity entity, String ref, Map<String, Object> values) {
        ObjectNode record = mapper.valueToTree(values);
        record.put("id", "id-" + ref).put("clientReferenceId", ref).put("tenantId", TENANT).put("rowVersion", 1)
                .put("isDeleted", false).put("fieldUnknownToDedupe", "stays");
        saved.put(entity + "/" + ref, record);
        return record;
    }

    ObjectNode get(Entity entity, String ref) {
        return saved.get(entity + "/" + ref);
    }

    void child(String ref, String given, String family, String birthDate, long registeredAt) {
        put(Entity.INDIVIDUAL, ref, Map.of("name", Map.of("givenName", given, "familyName", family),
                "dateOfBirth", birthDate, "gender", "FEMALE"));
        put(Entity.HOUSEHOLD, "h-" + ref, Map.of("address", Map.of("locality", Map.of("code", "AREA_1"))));
        put(Entity.MEMBER, "m-" + ref, Map.of("individualClientReferenceId", ref, "householdClientReferenceId", "h-" + ref,
                "isHeadOfHousehold", true));
        put(Entity.BENEFICIARY, "b-" + ref, Map.of("beneficiaryId", "id-" + ref, "beneficiaryClientReferenceId", ref,
                "projectId", PROJECT, "dateOfRegistration", registeredAt,
                "additionalFields", Map.of("schema", "ProjectBeneficiary", "version", 1,
                        "fields", List.of(Map.of("key", "own", "value", "kept")))));
    }

    void dose(String ref, String childRef, int cycle, int dose) {
        put(Entity.TASK, ref, Map.of("projectBeneficiaryId", "id-b-" + childRef,
                "projectBeneficiaryClientReferenceId", "b-" + childRef, "status", "ADMINISTRATION_SUCCESS",
                "additionalFields", Map.of("fields", List.of(Map.of("key", "cycleIndex", "value", "0" + cycle),
                        Map.of("key", "doseIndex", "value", "0" + dose)))));
    }

    private void answer(HttpExchange exchange) throws IOException {
        JsonNode body = mapper.readTree(exchange.getRequestBody());
        String path = exchange.getRequestURI().getPath();
        ObjectNode reply = mapper.createObjectNode();
        int status = 200;
        if (down) {
            status = 503;
        } else if (path.equals("/project/v1/_search")) {
            reply.putArray("Project").addObject().put("id", PROJECT).put("projectHierarchy", "country.state." + PROJECT);
        } else {
            Entity entity = List.of(Entity.values()).stream()
                    .filter(e -> path.equals(e.path + "/_search") || path.equals(e.path + "/_update")).findFirst().orElseThrow();
            JsonNode sent = body.path(entity.requestKey);
            if (path.endsWith("_search")) {
                String field = sent.fieldNames().next();
                boolean firstPage = exchange.getRequestURI().getQuery().contains("offset=0");
                var list = reply.putArray(entity.responseKey);
                saved.forEach((key, record) -> {
                    if (firstPage && key.startsWith(entity + "/")) {
                        sent.path(field).forEach(v -> {
                            if (v.asText().equals(record.path(field).asText(null))) {
                                list.add(record.deepCopy());
                            }
                        });
                    }
                });
            } else {
                String key = entity + "/" + sent.path("clientReferenceId").asText();
                if (saved.get(key).path("rowVersion").asInt() != sent.path("rowVersion").asInt()) {
                    status = 400;
                    reply.putArray("Errors").addObject().put("code", "MISMATCHED_ROW_VERSION").put("message", "Ada Secret");
                } else {
                    updates++;
                    waiting.add(() -> saved.put(key, ((ObjectNode) sent.deepCopy()).put("rowVersion", sent.path("rowVersion").asInt() + 1)));
                }
            }
        }
        byte[] bytes = reply.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
