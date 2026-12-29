package org.egov.campaignconnector.dhis2;

import org.egov.campaignconnector.destination.SendResult;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** What DHIS2 said about a send. Older versions put the summary at the top level, newer ones under "response". */
record ImportResult(String status, int imported, int updated, int deleted, int ignored, List<String> conflicts) {

    static boolean isSummary(JsonNode body) {
        return body.has("importCount") || body.path("response").has("importCount");
    }

    static ImportResult of(JsonNode body) {
        JsonNode r = body.has("response") ? body.path("response") : body;
        JsonNode count = r.path("importCount");
        List<String> conflicts = new ArrayList<>();
        for (JsonNode c : r.path("conflicts")) {
            conflicts.add((c.path("object").asString("") + " " + c.path("value").asString("")).strip());
        }
        return new ImportResult(r.path("status").asString(body.path("status").asString("UNKNOWN")), count.path("imported").asInt(0),
                count.path("updated").asInt(0), count.path("deleted").asInt(0), count.path("ignored").asInt(0), conflicts);
    }

    /**
     * Ignored values alone are fine: DHIS2 also counts a value as ignored when it already holds the same one. Any other status
     * is not, because an answer without one may come from a proxy and not from DHIS2.
     */
    boolean isClean() {
        return conflicts.isEmpty() && ("SUCCESS".equals(status) || "OK".equals(status));
    }

    SendResult toSendResult() {
        List<String> problems = isClean() || !conflicts.isEmpty() ? conflicts : List.of("DHIS2 answered " + status);
        return new SendResult(problems, Map.of("imported", imported, "updated", updated, "deleted", deleted, "ignored", ignored));
    }
}
