package org.egov.campaignconnector.destination;

import org.egov.campaignconnector.config.Profile.Code;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Campaign;

/**
 * A total with everything known about where it belongs.
 *
 * @param boundary  the target's code for the boundary
 * @param indicator the target's code for the indicator
 * @param period    e.g. 202606, 2026W24 or 20260610
 * @param value     as plain text, e.g. 90 or 1.5
 */
public record PlacedValue(AggregateRow row, Campaign campaign, Code boundary, Code indicator, String period, String value) {}
