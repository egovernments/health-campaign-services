package org.egov.campaignconnector.config;

import org.egov.campaignconnector.model.Campaign;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * Everything the service knows about sending one campaign to one system: the pack's files with the campaign's own on top.
 *
 * @param boundaryField logical field holding the boundary the totals are reported at; every source must map it to a column
 * @param cycles        cycle dates, for a campaign whose data has none
 * @param indicators    only the chosen ones (those in the mapping file) and what their rules need
 * @param codes         the target's codes by indicator and bucket
 */
public record Profile(String id, boolean enabled, String tenantId, String campaignNumber, String boundaryField,
                      ZoneId timeZone, Time time, Destination target, Schedule schedule, Checks checks,
                      Map<Integer, Campaign.Window> cycles,
                      Map<String, Source> sources, Map<String, Object> fragments, Map<String, Indicator> indicators,
                      List<Rule> rules, Map<String, Code> boundaries, Map<String, Map<String, List<Code>>> codes) {

    /** How rows are split over time. */
    public enum Bucket { BY_CYCLE, BY_PERIOD, WHOLE_CAMPAIGN }

    public enum PeriodType { DAILY, WEEKLY, MONTHLY, QUARTERLY, YEARLY }

    public enum When { DAILY, CYCLE_END, CAMPAIGN_END, MANUAL }

    public enum OnConflict { STOP, SKIP_BAD_VALUES }

    public enum MeasureType { COUNT, SUM, DISTINCT, MERGE }

    public enum RuleType { SUM_EQUALS, AT_MOST }

    public record Time(Bucket bucket, PeriodType periodType) {}

    /**
     * Where the totals go.
     *
     * @param type        which outside system it is, the name of a TargetFactory
     * @param credentials prefix of the environment variables holding the login, e.g. X for X_USERNAME, X_PASSWORD, X_TOKEN
     * @param options     settings only that type knows
     */
    public record Destination(String type, String baseUrl, String credentials, int chunkSize, OnConflict onConflict, Map<String, Object> options) {}

    public record Schedule(When when, int graceDays) {}

    /** @param maxDataAgeHours refuse to send when a source was refreshed longer ago than this; null = no check */
    public record Checks(boolean blockOnError, boolean zeroFill, Integer maxDataAgeHours) {}

    /**
     * @param latestOnly  the table keeps several versions of a record: read only the latest
     * @param fields      logical name -> column
     */
    public record Source(String table, boolean latestOnly, Map<String, String> fields, Object scope) {}

    /** @param cumulative running total over the buckets */
    public record Indicator(String key, String name, String source, Object filter, Measure measure, boolean cumulative) {}

    public record Measure(MeasureType type, String field) {}

    public record Rule(String id, RuleType type, List<String> left, List<String> right, boolean error, double tolerancePct) {}

    /** The target's own code for a boundary or an indicator, with the other filled-in columns of its mapping row. */
    public record Code(String code, Map<String, String> extra) {}

    /** Whether the indicator is sent; the others are only there for the rules. */
    public boolean isChosen(String indicator) {
        return codes.containsKey(indicator);
    }

    /** Codes of an indicator in a bucket. A row for that bucket wins over the "*" row. */
    public List<Code> codes(String indicator, String bucket) {
        Map<String, List<Code>> byBucket = codes.getOrDefault(indicator, Map.of());
        return byBucket.getOrDefault(bucket, byBucket.getOrDefault("*", List.of()));
    }
}
