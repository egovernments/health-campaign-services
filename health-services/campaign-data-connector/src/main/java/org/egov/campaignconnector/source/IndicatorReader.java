package org.egov.campaignconnector.source;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.Indicator;
import org.egov.campaignconnector.config.Profile.Source;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Issue;
import org.egov.campaignconnector.query.SourceQuery;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Counts every indicator of a profile for one campaign. */
@Component
public class IndicatorReader {

    private final ClickHouseClient clickHouse;

    public IndicatorReader(ClickHouseClient clickHouse) {
        this.clickHouse = clickHouse;
    }

    /** @param sources per source: what was run and how many rows it covered */
    public record Reading(List<AggregateRow> rows, List<Issue> issues, Map<String, Object> sources) {}

    public Reading read(Profile profile, String campaignNumber) {
        List<AggregateRow> rows = new ArrayList<>();
        List<Issue> issues = new ArrayList<>();
        Map<String, Object> stats = new LinkedHashMap<>();
        profile.sources().forEach((name, source) -> {
            List<Indicator> indicators = profile.indicators().values().stream().filter(i -> i.source().equals(name)).toList();
            if (indicators.isEmpty()) return;
            checkAge(profile, name, source, issues);
            SourceQuery query = SourceQuery.build(profile, source, indicators, campaignNumber);
            JsonNode answer = clickHouse.query(query.sql(), query.params());
            long covered = 0, withoutBoundary = 0;
            for (JsonNode line : answer) {
                long count = line.path(SourceQuery.ROWS_COLUMN).asLong();
                covered += count;
                String boundary = line.path(SourceQuery.BOUNDARY_COLUMN).asString();
                if (boundary.isEmpty()) {
                    withoutBoundary += count;
                    continue;
                }
                for (int i = 0; i < indicators.size(); i++) {
                    rows.add(new AggregateRow(indicators.get(i).key(), boundary, line.path(SourceQuery.BUCKET_COLUMN).asString(),
                            line.path(SourceQuery.MEASURE_COLUMN + i).asDecimal()));
                }
            }
            if (withoutBoundary > 0) {
                issues.add(new Issue(Issue.Severity.WARN, "NO_BOUNDARY", null, null, null,
                        name + ": " + withoutBoundary + " rows have no boundary at the reporting level and are not counted"));
            }
            stats.put(name, Map.of("table", source.table(), "rows", covered, "sql", query.sql(), "params", query.params()));
        });
        return new Reading(rows, issues, stats);
    }

    /**
     * Old data is an error, because sending it would look like a fresh report. A refresh replaces the table, so the table's own
     * time is the time of the refresh. ClickHouse also lists refresh times in system.view_refreshes, but forgets them on a restart.
     */
    private void checkAge(Profile profile, String name, Source source, List<Issue> issues) {
        Integer limit = profile.checks().maxDataAgeHours();
        if (limit == null) return;
        int dot = source.table().indexOf('.');
        JsonNode table = clickHouse.query("""
                SELECT toUnixTimestamp(metadata_modification_time) AS refreshed, engine FROM system.tables
                WHERE database = if({db:String} = '', currentDatabase(), {db:String}) AND name = {table:String}""",
                Map.of("db", dot < 0 ? "" : source.table().substring(0, dot), "table", source.table().substring(dot + 1))).path(0);
        if (table.path("engine").asString("").endsWith("View")) {
            issues.add(new Issue(Issue.Severity.WARN, "DATA_AGE_UNKNOWN", null, null, null, name + ": " + source.table() + " is a view, so its age can't be checked"));
            return;
        }
        long hours = Duration.between(Instant.ofEpochSecond(table.path("refreshed").asLong(0)), Instant.now()).toHours();
        if (hours >= limit) {
            issues.add(new Issue(Issue.Severity.ERROR, "OLD_DATA", null, null, null,
                    name + ": " + source.table() + " was last refreshed " + hours + " hours ago, the limit is " + limit));
        }
    }
}
