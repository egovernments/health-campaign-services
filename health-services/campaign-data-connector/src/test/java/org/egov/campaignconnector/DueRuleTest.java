package org.egov.campaignconnector;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.Bucket;
import org.egov.campaignconnector.config.Profile.PeriodType;
import org.egov.campaignconnector.config.Profile.Schedule;
import org.egov.campaignconnector.config.Profile.Time;
import org.egov.campaignconnector.config.Profile.When;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.model.Campaign.Window;
import org.egov.campaignconnector.run.DueRule;
import org.egov.campaignconnector.run.Run;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DueRuleTest {

    private static final Campaign CAMPAIGN = new Campaign("one", "C1", "VISIT", day(6, 10), day(7, 20),
            Map.of(1, new Window(day(6, 10), day(6, 14)), 2, new Window(day(7, 10), day(7, 20))));

    private static LocalDate day(int month, int day) {
        return LocalDate.of(2026, month, day);
    }

    private static Set<String> due(When when, Bucket bucket, LocalDate today, List<Run> done) {
        return DueRule.due(profile(when, bucket), CAMPAIGN, done, today);
    }

    private static Profile profile(When when, Bucket bucket) {
        Profile p = ProfileLoaderTest.profile("one");
        return new Profile(p.id(), true, p.tenantId(), p.projectTypes(), p.boundaryField(), p.timeZone(), new Time(bucket, PeriodType.MONTHLY),
                p.target(), new Schedule(when, 2, day(1, 1), Set.of("SKIPPED")), p.checks(), p.cycles(), p.sources(), p.fragments(), p.indicators(),
                p.rules(), p.boundaries(), p.codes());
    }

    private static Run sent(LocalDate on, Run.Status status, String... buckets) {
        return new Run("r", "one", "one-visits", "C1", "DHIS2 http://dhis2", Run.Mode.LIVE, status, Set.of(buckets), null, null, null,
                on.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), 0);
    }

    @Test
    void cycleEndWaitsForTheGraceDaysAndSendsOnce() {
        assertThat(due(When.CYCLE_END, Bucket.BY_CYCLE, day(6, 16), List.of())).isEmpty();
        assertThat(due(When.CYCLE_END, Bucket.BY_CYCLE, day(6, 17), List.of())).containsExactly("1");
        assertThat(due(When.CYCLE_END, Bucket.BY_CYCLE, day(6, 18), List.of(sent(day(6, 17), Run.Status.COMPLETED, "1")))).isEmpty();
        // sent by hand too early, or failed: still due
        assertThat(due(When.CYCLE_END, Bucket.BY_CYCLE, day(6, 18), List.of(sent(day(6, 15), Run.Status.COMPLETED, "1")))).containsExactly("1");
        assertThat(due(When.CYCLE_END, Bucket.BY_CYCLE, day(6, 18), List.of(sent(day(6, 17), Run.Status.FAILED, "1")))).containsExactly("1");
    }

    @Test
    void dailyRepeatsWhileOpenAndStopsAfterOneLastSend() {
        List<Run> earlier = List.of(sent(day(6, 11), Run.Status.COMPLETED, "1"));
        assertThat(due(When.DAILY, Bucket.BY_CYCLE, day(6, 9), List.of())).isEmpty();
        assertThat(due(When.DAILY, Bucket.BY_CYCLE, day(6, 12), earlier)).containsExactly("1");
        assertThat(due(When.DAILY, Bucket.BY_CYCLE, day(6, 20), earlier)).containsExactly("1");
        assertThat(due(When.DAILY, Bucket.BY_CYCLE, day(6, 20), List.of(sent(day(6, 17), Run.Status.COMPLETED, "1")))).isEmpty();
    }

    @Test
    void otherSchedulesAndBuckets() {
        assertThat(due(When.CAMPAIGN_END, Bucket.BY_CYCLE, day(7, 22), List.of())).isEmpty();
        assertThat(due(When.CAMPAIGN_END, Bucket.BY_CYCLE, day(7, 23), List.of())).containsExactly("1", "2");
        assertThat(due(When.CAMPAIGN_END, Bucket.WHOLE_CAMPAIGN, day(7, 23), List.of())).containsExactly("0");
        assertThat(due(When.MANUAL, Bucket.BY_CYCLE, day(7, 23), List.of())).isEmpty();
        // June is over, July is still going on
        assertThat(due(When.CYCLE_END, Bucket.BY_PERIOD, day(7, 15), List.of())).containsExactly("202606");
        assertThat(due(When.DAILY, Bucket.BY_PERIOD, day(7, 1), List.of())).containsExactly("202606", "202607");
    }

    @Test
    void saysWhyACampaignCanNeverBeSent() {
        Campaign noCycles = new Campaign("one", "C1", "VISIT", day(6, 10), day(7, 20), Map.of());
        Campaign noEnd = new Campaign("one", "C1", "VISIT", day(6, 10), null, Map.of(1, new Window(day(6, 10), null)));
        assertThat(DueRule.problem(profile(When.CYCLE_END, Bucket.BY_CYCLE), CAMPAIGN)).isNull();
        assertThat(DueRule.problem(profile(When.CYCLE_END, Bucket.BY_CYCLE), noCycles)).contains("no cycle dates");
        assertThat(DueRule.problem(profile(When.CYCLE_END, Bucket.BY_CYCLE), noEnd)).contains("a cycle has no end date");
        assertThat(DueRule.problem(profile(When.CAMPAIGN_END, Bucket.WHOLE_CAMPAIGN), noEnd)).contains("no end date");
        assertThat(DueRule.problem(profile(When.CAMPAIGN_END, Bucket.WHOLE_CAMPAIGN), noCycles)).isNull();
        assertThat(DueRule.problem(profile(When.DAILY, Bucket.WHOLE_CAMPAIGN), new Campaign("one", "C1", "VISIT", null, null, Map.of()))).contains("no start date");
    }
}
