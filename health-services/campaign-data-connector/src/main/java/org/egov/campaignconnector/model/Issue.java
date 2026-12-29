package org.egov.campaignconnector.model;

/** Something that was not sent, or looks wrong, with the reason. */
public record Issue(Severity severity, String reason, String indicator, String boundary, String bucket, String detail) {

    public enum Severity { ERROR, WARN }

    public static Issue error(String reason, AggregateRow row, String detail) {
        return new Issue(Severity.ERROR, reason, row.indicator(), row.boundary(), row.bucket(), detail);
    }
}
