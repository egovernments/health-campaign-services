package org.egov.campaignconnector.config;

/**
 * campaigns.yml: where campaigns and their dates are found.
 *
 * @param dates      EPOCH_MILLIS or DATE, how start and end are stored
 * @param cyclesPath dot path to the cycle list inside the {@code details} JSON column; optional
 */
public record CampaignTable(String table, boolean latestOnly, Fields fields, Dates dates, String cyclesPath) {

    public enum Dates { EPOCH_MILLIS, DATE }

    public record Fields(String tenant, String campaign, String projectType, String start, String end, String details) {}
}
