package org.egov.campaignconnector.run;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.Bucket;
import org.egov.campaignconnector.config.Profile.When;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.pipeline.Periods;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Which buckets of a campaign have to be sent today. */
public final class DueRule {

    private DueRule() {}

    /** @param done earlier runs of the same kind (all live, or all test) */
    public static Set<String> due(Profile profile, Campaign campaign, List<Run> done, LocalDate today) {
        Profile.Schedule schedule = profile.schedule();
        Set<String> due = new TreeSet<>();
        if (schedule.when() == When.MANUAL || campaign.start() == null || campaign.start().isBefore(schedule.startFrom())
                || schedule.excludeCampaigns().contains(campaign.number())) return due;

        Map<String, Campaign.Window> windows = Periods.windows(profile, campaign, today);
        windows.forEach((bucket, window) -> {
            LocalDate end = schedule.when() == When.CAMPAIGN_END ? campaign.end() : window.end();
            // the last day phones that sync late are waited for
            LocalDate closes = end == null ? null : end.plusDays(schedule.graceDays());
            boolean closed = closes != null && today.isAfter(closes);
            // while it is open a daily schedule repeats it; once closed every schedule sends it one last time
            if (closed ? !sentAfter(closes, bucket, profile, done) : schedule.when() == When.DAILY) due.add(bucket);
        });
        return due;
    }

    /** Why the schedule can never send this campaign, or null when it can. */
    public static String problem(Profile profile, Campaign campaign) {
        Profile.Schedule schedule = profile.schedule();
        if (schedule.when() == When.MANUAL || schedule.excludeCampaigns().contains(campaign.number())) return null;
        if (campaign.start() == null) return "the campaign has no start date";
        if (campaign.start().isBefore(schedule.startFrom())) return null;
        Bucket bucket = profile.time().bucket();
        if (bucket == Bucket.BY_CYCLE && campaign.cycles().isEmpty()) return "no cycle dates are known; put them in profile.yml under cycles";
        boolean needsCampaignEnd = schedule.when() == When.CAMPAIGN_END || schedule.when() == When.CYCLE_END && bucket == Bucket.WHOLE_CAMPAIGN;
        if (needsCampaignEnd && campaign.end() == null) return "the campaign has no end date";
        if (schedule.when() == When.CYCLE_END && bucket == Bucket.BY_CYCLE && campaign.cycles().values().stream().anyMatch(w -> w.end() == null)) {
            return "a cycle has no end date; put it in profile.yml under cycles";
        }
        return null;
    }

    private static boolean sentAfter(LocalDate day, String bucket, Profile profile, List<Run> done) {
        return done.stream().filter(r -> r.status().isDone() && (r.buckets().isEmpty() || r.buckets().contains(bucket)))
                .anyMatch(r -> Instant.ofEpochMilli(r.createdTime()).atZone(profile.timeZone()).toLocalDate().isAfter(day));
    }
}
