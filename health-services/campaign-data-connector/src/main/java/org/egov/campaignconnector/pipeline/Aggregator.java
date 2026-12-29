package org.egov.campaignconnector.pipeline;

import org.egov.campaignconnector.config.Profile.Indicator;
import org.egov.campaignconnector.model.AggregateRow;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Fills in zeros and running totals. */
public final class Aggregator {

    /** Period names by year first, then by length and text like cycle numbers: 2 before 10, 2026W9 before 2026W10 before 2027W1. */
    private static final Comparator<String> IN_TIME = Comparator.comparing((String b) -> b.length() > 4 ? b.substring(0, 4) : "").thenComparingInt(String::length).thenComparing(Comparator.naturalOrder());

    private Aggregator() {}

    /**
     * @param buckets  buckets wanted; empty = all. Running totals still include the earlier ones.
     * @param zeroFill a boundary with any activity in a bucket gets 0 for the indicators that found nothing there
     */
    public static List<AggregateRow> finish(List<AggregateRow> rows, Collection<Indicator> indicators, Set<String> buckets,
                                            boolean zeroFill) {
        Map<String, TreeSet<String>> active = new TreeMap<>();
        Map<String, BigDecimal> values = new HashMap<>();
        for (AggregateRow r : rows) {
            active.computeIfAbsent(r.boundary(), k -> new TreeSet<>(IN_TIME)).add(r.bucket());
            values.merge(key(r.indicator(), r.boundary(), r.bucket()), r.value(), BigDecimal::add);
        }
        List<AggregateRow> out = new ArrayList<>();
        for (Indicator indicator : indicators) {
            active.forEach((boundary, activeBuckets) -> {
                BigDecimal running = BigDecimal.ZERO;
                for (String bucket : activeBuckets) {
                    BigDecimal value = values.getOrDefault(key(indicator.key(), boundary, bucket), BigDecimal.ZERO);
                    running = running.add(value);
                    BigDecimal result = indicator.cumulative() ? running : value;
                    if ((buckets.isEmpty() || buckets.contains(bucket)) && (zeroFill || result.signum() != 0)) {
                        out.add(new AggregateRow(indicator.key(), boundary, bucket, result));
                    }
                }
            });
        }
        return out;
    }

    private static String key(String... parts) {
        return String.join("\u0000", parts);
    }
}
