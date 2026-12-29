package org.egov.campaignconnector.model;

import java.math.BigDecimal;

/** One indicator for one boundary in one time bucket. */
public record AggregateRow(String indicator, String boundary, String bucket, BigDecimal value) {}
