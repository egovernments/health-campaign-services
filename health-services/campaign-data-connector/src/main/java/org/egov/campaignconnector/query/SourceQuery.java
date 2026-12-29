package org.egov.campaignconnector.query;

import org.egov.campaignconnector.config.ConfigException;
import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.Bucket;
import org.egov.campaignconnector.config.Profile.Indicator;
import org.egov.campaignconnector.config.Profile.PeriodType;
import org.egov.campaignconnector.config.Profile.Source;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One query per source: a row per boundary and time bucket, a column per indicator.
 * <pre>
 * SELECT boundary, bucket, count() AS row_count, sumIf(...) AS m0, uniqExactIf(...) AS m1 ...
 * FROM table WHERE tenant AND campaign AND scope GROUP BY boundary, bucket
 * </pre>
 */
public record SourceQuery(String sql, Map<String, String> params, List<Indicator> indicators) {

    /** Logical fields every source needs, beside the profile's org unit field. */
    public static final String TENANT = "tenant", CAMPAIGN = "campaign", CYCLE = "cycle", DATE = "date";
    /** Column names of the answer. */
    public static final String BOUNDARY_COLUMN = "out_boundary", BUCKET_COLUMN = "out_bucket", ROWS_COLUMN = "out_rows",
            MEASURE_COLUMN = "m";
    /** Bucket of everything that is not split over time. */
    public static final String WHOLE = "0";

    public static SourceQuery build(Profile profile, Source source, List<Indicator> indicators, String campaignNumber) {
        SqlParams params = new SqlParams();
        FilterCompiler filters = new FilterCompiler(source.fields(), profile.fragments(), params);

        List<String> select = new ArrayList<>();
        select.add("toString(" + FilterCompiler.column(source.fields(), profile.boundaryField()) + ") AS " + BOUNDARY_COLUMN);
        select.add(bucket(profile, source) + " AS " + BUCKET_COLUMN);
        select.add("count() AS " + ROWS_COLUMN);
        for (int i = 0; i < indicators.size(); i++) {
            Indicator indicator = indicators.get(i);
            select.add(measure(source, indicator, filters.compile(indicator.filter())) + " AS " + MEASURE_COLUMN + i);
        }
        String sql = "SELECT " + String.join(",\n  ", select)
                + "\nFROM " + SqlParams.name(source.table()) + (source.latestOnly() ? " FINAL" : "")
                + "\nWHERE " + FilterCompiler.column(source.fields(), TENANT) + " = " + params.add(profile.tenantId())
                + " AND " + FilterCompiler.column(source.fields(), CAMPAIGN) + " = " + params.add(campaignNumber)
                + " AND " + filters.compile(source.scope())
                + "\nGROUP BY " + BOUNDARY_COLUMN + ", " + BUCKET_COLUMN;
        return new SourceQuery(sql, params.values(), indicators);
    }

    private static String measure(Source source, Indicator indicator, String condition) {
        String field = indicator.measure().field();
        return switch (indicator.measure().type()) {
            case COUNT -> "countIf(" + condition + ")";
            case SUM -> "sumIf(" + FilterCompiler.column(source.fields(), field) + ", " + condition + ")";
            case DISTINCT -> "uniqExactIf(" + FilterCompiler.column(source.fields(), field) + ", " + condition + ")";
            case MERGE -> "uniqExactMergeIf(" + FilterCompiler.column(source.fields(), field) + ", " + condition + ")";
        };
    }

    private static String bucket(Profile profile, Source source) {
        Bucket bucket = profile.time().bucket();
        String field = switch (bucket) {
            case WHOLE_CAMPAIGN -> null;
            case BY_CYCLE -> CYCLE;
            case BY_PERIOD -> DATE;
        };
        if (field == null) return "'" + WHOLE + "'";
        if (!source.fields().containsKey(field)) throw new ConfigException(bucket + " needs a '" + field + "' field");
        String column = FilterCompiler.column(source.fields(), field);
        // a cycle may be stored as 1, '1' or '01'
        return bucket == Bucket.BY_CYCLE ? "toString(toUInt32OrZero(toString(" + column + ")))"
                : period(column, profile.time().periodType());
    }

    /** Same text as {@code Periods.of}, which names the periods on the Java side. */
    private static String period(String column, PeriodType type) {
        return switch (type) {
            case DAILY -> "formatDateTime(" + column + ", '%Y%m%d')";
            case WEEKLY -> "concat(toString(toISOYear(" + column + ")), 'W', toString(toISOWeek(" + column + ")))";
            case MONTHLY -> "formatDateTime(" + column + ", '%Y%m')";
            case QUARTERLY -> "concat(toString(toYear(" + column + ")), 'Q', toString(toQuarter(" + column + ")))";
            case YEARLY -> "toString(toYear(" + column + "))";
        };
    }
}
