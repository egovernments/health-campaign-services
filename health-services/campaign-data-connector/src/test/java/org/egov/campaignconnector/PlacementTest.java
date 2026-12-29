package org.egov.campaignconnector;

import org.egov.campaignconnector.config.Profile.PeriodType;
import org.egov.campaignconnector.destination.Comparison;
import org.egov.campaignconnector.destination.PlacedValue;
import org.egov.campaignconnector.destination.Placement;
import org.egov.campaignconnector.destination.SendResult;
import org.egov.campaignconnector.destination.TargetSystem;
import org.egov.campaignconnector.destination.TargetValue;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.model.Campaign.Window;
import org.egov.campaignconnector.model.Issue;
import org.egov.campaignconnector.pipeline.Periods;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class PlacementTest {

    /** Keeps one value per site and month, whatever the indicator is. */
    private static final TargetSystem TARGET = new TargetSystem() {
        @Override
        public Map<String, Object> payload(PlacedValue v) {
            return Map.of("to", place(v), "value", v.value());
        }

        @Override
        public String place(PlacedValue v) {
            return v.boundary().code() + "/" + v.period() + "/" + v.indicator().code() + v.indicator().extra().getOrDefault("categoryOptionCombo", "");
        }

        @Override
        public SendResult testSend(List<TargetValue> values) {
            return SendResult.NOTHING;
        }

        @Override
        public SendResult send(List<TargetValue> values) {
            return SendResult.NOTHING;
        }

        @Override
        public SendResult undo(List<TargetValue> values) {
            return SendResult.NOTHING;
        }

        @Override
        public Optional<Comparison> compare(List<TargetValue> sent) {
            return Optional.empty();
        }

        @Override
        public Map<String, String> check() {
            return Map.of();
        }
    };

    private static AggregateRow row(String indicator, String boundary, String bucket, int value) {
        return new AggregateRow(indicator, boundary, bucket, BigDecimal.valueOf(value));
    }

    @Test
    void whatCannotBePlacedBecomesAnIssue() {
        LocalDate day = LocalDate.of(2026, 6, 10);
        // both cycles are in June, so they would land on the same value
        Campaign campaign = new Campaign("one", "C1", "VISIT", day, null, Map.of(1, new Window(day, null), 2, new Window(day.plusDays(9), null)));
        Placement.Result result = Placement.place(List.of(row("DOSES", "T1", "1", 70), row("DOSES", "T9", "1", 7), row("DOSES", "T1", "3", 7),
                row("SMALL_OK", "T1", "1", 7), row("DOSES", "T1", "2", 8)), ProfileLoaderTest.profile("one"), campaign, TARGET);
        assertThat(result.values()).extracting(TargetValue::payload)
                .containsExactly(Map.of("to", "OrgUnitTn01/202606/DataElem003CatOptCmb01", "value", "70"));
        assertThat(result.issues()).extracting(Issue::reason).containsExactly("NO_BOUNDARY_CODE", "NO_PERIOD", "NO_INDICATOR_CODE", "SAME_PLACE");
    }

    @Test
    void aPeriodNameLeadsBackToItsDays() {
        for (PeriodType type : PeriodType.values()) {
            for (LocalDate day = LocalDate.of(2024, 12, 20); day.isBefore(LocalDate.of(2027, 1, 12)); day = day.plusDays(1)) {
                Window days = Periods.days(Periods.of(day, type), type);
                assertThat(day).as(type + " " + day).isBetween(days.start(), days.end());
                assertThat(Periods.of(days.start(), type)).isEqualTo(Periods.of(days.end(), type)).isEqualTo(Periods.of(day, type));
            }
        }
    }
}
