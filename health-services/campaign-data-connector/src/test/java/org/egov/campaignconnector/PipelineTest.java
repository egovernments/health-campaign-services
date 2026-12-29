package org.egov.campaignconnector;

import org.egov.campaignconnector.config.Profile.Indicator;
import org.egov.campaignconnector.config.Profile.PeriodType;
import org.egov.campaignconnector.config.Profile.Rule;
import org.egov.campaignconnector.config.Profile.RuleType;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.pipeline.Aggregator;
import org.egov.campaignconnector.pipeline.Periods;
import org.egov.campaignconnector.pipeline.RuleValidator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PipelineTest {

    private static AggregateRow row(String indicator, String boundary, String bucket, int value) {
        return new AggregateRow(indicator, boundary, bucket, BigDecimal.valueOf(value));
    }

    private static Indicator indicator(String key, boolean cumulative) {
        return new Indicator(key, key, "s", null, null, true, cumulative);
    }

    @Test
    void runningTotalsGoInOrderAndCarryOverQuietCycles() {
        List<AggregateRow> rows = List.of(row("TOTAL", "T1", "10", 5), row("TOTAL", "T1", "2", 3), row("VISITS", "T1", "9", 1));
        assertThat(Aggregator.finish(rows, List.of(indicator("TOTAL", true)), Set.of("9", "10"), true))
                .containsExactly(row("TOTAL", "T1", "9", 3), row("TOTAL", "T1", "10", 8));
    }

    @Test
    void runningTotalsGoOnAcrossNewYear() {
        List<AggregateRow> rows = List.of(row("TOTAL", "T1", "2027W1", 1), row("TOTAL", "T1", "2026W9", 10), row("TOTAL", "T1", "2026W52", 10));
        assertThat(Aggregator.finish(rows, List.of(indicator("TOTAL", true)), Set.of(), true))
                .containsExactly(row("TOTAL", "T1", "2026W9", 10), row("TOTAL", "T1", "2026W52", 20), row("TOTAL", "T1", "2027W1", 21));
    }

    @Test
    void zeroIsSentOnlyWhereTheBoundaryWasActive() {
        List<AggregateRow> rows = List.of(row("A", "T1", "1", 4), row("A", "T2", "2", 1));
        List<Indicator> indicators = List.of(indicator("A", false), indicator("B", false));
        assertThat(Aggregator.finish(rows, indicators, Set.of(), true)).containsExactly(
                row("A", "T1", "1", 4), row("A", "T2", "2", 1), row("B", "T1", "1", 0), row("B", "T2", "2", 0));
        assertThat(Aggregator.finish(rows, indicators, Set.of(), false)).hasSize(2);
    }

    @Test
    void rulesAllowTheirTolerance() {
        List<AggregateRow> rows = List.of(row("X_1", "T1", "1", 60), row("X_2", "T1", "1", 41), row("ALL", "T1", "1", 100));
        Rule exact = new Rule("R", RuleType.SUM_EQUALS, List.of("X_*"), List.of("ALL"), true, 0);
        assertThat(RuleValidator.validate(rows, List.of(exact))).singleElement()
                .satisfies(i -> assertThat(i.detail()).isEqualTo("101 should equal 100"));
        assertThat(RuleValidator.validate(rows, List.of(new Rule("R", RuleType.SUM_EQUALS, List.of("X_*"), List.of("ALL"), true, 1)))).isEmpty();
    }

    @Test
    void periodsAreNamedTheWayDhis2DoesIt() {
        LocalDate day = LocalDate.of(2027, 1, 2);
        assertThat(List.of(PeriodType.values())).extracting(t -> Periods.of(day, t))
                .containsExactly("20270102", "2026W53", "202701", "2027Q1", "2027");
    }
}
