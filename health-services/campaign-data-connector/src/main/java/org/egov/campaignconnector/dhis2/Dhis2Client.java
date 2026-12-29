package org.egov.campaignconnector.dhis2;

import org.egov.campaignconnector.destination.TargetException;
import org.egov.campaignconnector.destination.TargetHttp;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

/** The DHIS2 calls for one server and login. Repeating any of them is safe, so failures on the way are retried. */
final class Dhis2Client {

    /** Keeps read-back addresses below the length web servers accept. */
    private static final int IDS_PER_READ = 100;

    private final TargetHttp target;
    private final RestClient http;

    Dhis2Client(TargetHttp target) {
        this.target = target;
        this.http = target.client();
    }

    String version() {
        return call(() -> http.get().uri("/api/system/info").retrieve().body(JsonNode.class)).path("version").asString("?");
    }

    String username() {
        return call(() -> http.get().uri("/api/me?fields=username").retrieve().body(JsonNode.class)).path("username").asString("?");
    }

    /** Id of the option combo DHIS2 uses when none is sent; null = it doesn't say. */
    String defaultCombo() {
        return call(() -> http.get().uri("/api/categoryOptionCombos.json?filter=name:eq:default&fields=id&paging=false").retrieve().body(JsonNode.class))
                .path("categoryOptionCombos").path(0).path("id").asString(null);
    }

    /** @param test DHIS2 checks everything and saves nothing */
    ImportResult send(List<DataValue> values, boolean test) {
        return post(values, test, "CREATE_AND_UPDATE");
    }

    /** Removes the values from DHIS2. */
    ImportResult delete(List<DataValue> values) {
        return post(values, false, "DELETE");
    }

    private ImportResult post(List<DataValue> values, boolean test, String strategy) {
        return ImportResult.of(call(() -> {
            try {
                return http.post().uri(u -> u.path("/api/dataValueSets").queryParam("dryRun", test)
                                .queryParam("importStrategy", strategy).build())
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                        .body(Map.of("dataValues", values)).retrieve().body(JsonNode.class);
            } catch (RestClientResponseException e) {
                // 409 with counts = some values were not accepted, and the body says which. Without them nothing was imported
                JsonNode body = e.getStatusCode().value() == 409 ? e.getResponseBodyAs(JsonNode.class) : null;
                if (body == null || !ImportResult.isSummary(body)) throw e;
                return body;
            }
        }));
    }

    /** What DHIS2 holds now for the places these values were sent to. */
    List<DataValue> read(Collection<DataValue> sent) {
        List<DataValue> found = new ArrayList<>();
        for (List<String> periods : split(distinct(sent, DataValue::period))) {
            for (List<String> orgUnits : split(distinct(sent, DataValue::orgUnit))) {
                for (List<String> elements : split(distinct(sent, DataValue::dataElement))) found.addAll(read(elements, periods, orgUnits));
            }
        }
        return found;
    }

    private List<DataValue> read(List<String> elements, List<String> periods, List<String> orgUnits) {
        // ".json" because some versions answer this request in XML otherwise
        JsonNode body = call(() -> http.get().uri(u -> u.path("/api/dataValueSets.json").queryParam("dataElement", elements)
                .queryParam("period", periods).queryParam("orgUnit", orgUnits).build()).accept(MediaType.APPLICATION_JSON).retrieve().body(JsonNode.class));
        List<DataValue> found = new ArrayList<>();
        for (JsonNode v : body.path("dataValues")) {
            found.add(new DataValue(v.path("dataElement").asString(), v.path("period").asString(), v.path("orgUnit").asString(),
                    v.path(DataValue.CATEGORY).asString(null), v.path(DataValue.ATTRIBUTE).asString(null), v.path("value").asString(), null));
        }
        return found;
    }

    private JsonNode call(Supplier<JsonNode> request) {
        JsonNode body = target.call(request);
        if (body == null) throw new TargetException("DHIS2 gave an empty answer, usually a redirect to its login page", true, null);
        return body;
    }

    private static List<String> distinct(Collection<DataValue> values, Function<DataValue, String> part) {
        return List.copyOf(new TreeSet<>(values.stream().map(part).toList()));
    }

    private static List<List<String>> split(List<String> ids) {
        List<List<String>> parts = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += IDS_PER_READ) parts.add(ids.subList(i, Math.min(ids.size(), i + IDS_PER_READ)));
        return parts;
    }
}
