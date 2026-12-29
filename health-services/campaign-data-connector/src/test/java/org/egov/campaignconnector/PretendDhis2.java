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

/** Stores values like DHIS2 does, and can be told to fail. Like the real one, it counts an unchanged value as ignored. */
class PretendDhis2 {

    private static final JsonMapper JSON = new JsonMapper();

    /** data element|period|org unit, and |attribute option combo when one was sent -> value */
    final Map<String, String> stored = new TreeMap<>();
    private final Map<String, String> combos = new TreeMap<>();
    final List<String> posts = new ArrayList<>();
    int failFromLivePost = Integer.MAX_VALUE;
    int failWith = 500;
    String rejectedOrgUnit = "";
    boolean refusesDeletes;
    final HttpServer server;

    PretendDhis2() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/dataValueSets", this::values);
        server.createContext("/api/categoryOptionCombos", x -> answer(x, 200, Map.of("categoryOptionCombos", List.of(Map.of("id", "default")))));
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    synchronized void reset() {
        stored.clear();
        posts.clear();
        failFromLivePost = Integer.MAX_VALUE;
        failWith = 500;
        rejectedOrgUnit = "";
        refusesDeletes = false;
    }

    private synchronized void values(HttpExchange x) throws IOException {
        String query = x.getRequestURI().getQuery();
        if (!"Basic dTpw".equals(x.getRequestHeaders().getFirst("Authorization"))) {
            answer(x, 401, Map.of());
        } else if (x.getRequestMethod().equals("GET")) {
            answer(x, 200, Map.of("dataValues", stored.entrySet().stream().filter(e -> {
                String[] key = e.getKey().split("\\|");
                return query.contains("dataElement=" + key[0]) && query.contains("period=" + key[1]) && query.contains("orgUnit=" + key[2]);
            }).map(e -> {
                String[] key = e.getKey().split("\\|");
                return Map.of("dataElement", key[0], "period", key[1], "orgUnit", key[2], "value", e.getValue(),
                        "categoryOptionCombo", combos.get(e.getKey()), "attributeOptionCombo", key.length > 3 ? key[3] : "default");
            }).toList()));
        } else {
            boolean test = query.contains("dryRun=true"), delete = query.contains("DELETE");
            posts.add(test ? "test" : delete ? "delete" : "send");
            if (!test && posts.stream().filter(p -> !p.equals("test")).count() >= failFromLivePost) {
                answer(x, failWith, Map.of());
                return;
            }
            int accepted = 0, unchanged = 0;
            List<Map<String, String>> conflicts = new ArrayList<>();
            for (JsonNode v : JSON.readTree(x.getRequestBody().readAllBytes()).path("dataValues")) {
                String orgUnit = v.path("orgUnit").asString();
                String key = v.path("dataElement").asString() + "|" + v.path("period").asString() + "|" + orgUnit
                        + (v.has("attributeOptionCombo") ? "|" + v.path("attributeOptionCombo").asString() : "");
                if (orgUnit.equals(rejectedOrgUnit) || delete && refusesDeletes) {
                    conflicts.add(Map.of("object", orgUnit, "value", "Organisation unit not found or not accessible"));
                    continue;
                }
                if (!delete && v.path("value").asString().equals(stored.get(key))) {
                    unchanged++;
                    continue;
                }
                accepted++;
                if (delete) stored.remove(key);
                else if (!test) {
                    stored.put(key, v.path("value").asString());
                    combos.put(key, v.path("categoryOptionCombo").asString("default"));
                }
            }
            answer(x, conflicts.isEmpty() ? 200 : 409, Map.of("response", Map.of("status", conflicts.isEmpty() ? "SUCCESS" : "WARNING",
                    "conflicts", conflicts, "importCount", Map.of("imported", delete ? 0 : accepted, "updated", 0,
                            "deleted", delete ? accepted : 0, "ignored", conflicts.size() + unchanged))));
        }
    }

    private static void answer(HttpExchange x, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }
}
