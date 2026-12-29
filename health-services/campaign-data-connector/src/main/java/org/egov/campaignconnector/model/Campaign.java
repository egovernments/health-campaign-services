package org.egov.campaignconnector.model;

import java.time.LocalDate;
import java.util.Map;

/** A campaign as found in the data. {@code cycles} is empty when the data carries no cycle dates. */
public record Campaign(String tenantId, String number, String projectType, LocalDate start, LocalDate end,
                       Map<Integer, Window> cycles) {

    /** First and last day, both included. {@code end} may be null when unknown. */
    public record Window(LocalDate start, LocalDate end) {}
}
