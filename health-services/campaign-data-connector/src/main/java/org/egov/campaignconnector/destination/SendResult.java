package org.egov.campaignconnector.destination;

import java.util.List;
import java.util.Map;

/**
 * @param problems values the system did not accept, in its own words; empty = all were accepted
 * @param counts   what the system says it did, for the audit
 */
public record SendResult(List<String> problems, Map<String, Integer> counts) {

    public static final SendResult NOTHING = new SendResult(List.of(), Map.of());
}
