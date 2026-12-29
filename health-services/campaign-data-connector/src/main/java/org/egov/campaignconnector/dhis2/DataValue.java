package org.egov.campaignconnector.dhis2;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.egov.campaignconnector.destination.PlacedValue;

import java.util.LinkedHashMap;
import java.util.Map;

/** One entry of a DHIS2 dataValueSets payload. {@code comment} names the indicator, so DHIS2 users can trace it. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record DataValue(String dataElement, String period, String orgUnit, String categoryOptionCombo,
                        String attributeOptionCombo, String value, String comment) {

    static final String CATEGORY = "categoryOptionCombo", ATTRIBUTE = "attributeOptionCombo";

    static DataValue of(Map<String, Object> payload) {
        return new DataValue(text(payload, "dataElement"), text(payload, "period"), text(payload, "orgUnit"), text(payload, CATEGORY),
                text(payload, ATTRIBUTE), text(payload, "value"), text(payload, "comment"));
    }

    /** @param campaignCombo attribute option combo of the whole campaign, unless the mapping row has its own; may be null */
    static DataValue of(PlacedValue v, String campaignCombo) {
        return new DataValue(v.indicator().code(), v.period(), v.boundary().code(), v.indicator().extra().get(CATEGORY),
                v.indicator().extra().getOrDefault(ATTRIBUTE, campaignCombo), v.value(), v.row().indicator());
    }

    private static String text(Map<String, Object> payload, String field) {
        return (String) payload.get(field);
    }

    Map<String, Object> payload() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dataElement", dataElement);
        out.put("period", period);
        out.put("orgUnit", orgUnit);
        out.put(CATEGORY, categoryOptionCombo);
        out.put(ATTRIBUTE, attributeOptionCombo);
        out.put("value", value);
        out.put("comment", comment);
        out.values().removeIf(v -> v == null);
        return out;
    }

    /** What DHIS2 uses to tell two values apart. */
    @JsonIgnore
    public String key() {
        return String.join("|", place(), nullToEmpty(categoryOptionCombo), nullToEmpty(attributeOptionCombo));
    }

    /** The key without the option combos, which DHIS2 fills in with defaults when they are left out. */
    @JsonIgnore
    public String place() {
        return String.join("|", dataElement, period, orgUnit);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
