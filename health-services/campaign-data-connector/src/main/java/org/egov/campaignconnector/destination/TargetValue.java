package org.egov.campaignconnector.destination;

import org.egov.campaignconnector.model.AggregateRow;

import java.util.Map;

/** @param payload the value the way the outside system wants it. Kept in the audit, so a retry sends exactly the same. */
public record TargetValue(AggregateRow row, Map<String, Object> payload) {}
