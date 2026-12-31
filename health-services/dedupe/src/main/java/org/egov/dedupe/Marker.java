package org.egov.dedupe;

import java.util.Iterator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Reads and writes the extra field that makes a record dormant. The phone app reads the same field. */
final class Marker {
    static final String KEY = "mergedInto";

    private Marker() {
    }

    static String get(JsonNode record) {
        for (JsonNode field : record.path("additionalFields").path("fields")) {
            if (KEY.equals(field.path("key").asText())) {
                return field.path("value").asText(null);
            }
        }
        return null;
    }

    /** A null value removes the marker. All other extra fields stay. */
    static void set(ObjectNode record, String schema, String value) {
        ObjectNode extra = record.path("additionalFields") instanceof ObjectNode present
                ? present : record.putObject("additionalFields").put("schema", schema).put("version", 1);
        ArrayNode fields = extra.path("fields") instanceof ArrayNode present ? present : extra.putArray("fields");
        for (Iterator<JsonNode> all = fields.iterator(); all.hasNext(); ) {
            if (KEY.equals(all.next().path("key").asText())) {
                all.remove();
            }
        }
        if (value != null) {
            fields.addObject().put("key", KEY).put("value", value);
        }
    }
}
