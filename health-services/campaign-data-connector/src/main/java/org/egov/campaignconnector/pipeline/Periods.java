package org.egov.campaignconnector.pipeline;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.PeriodType;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.query.SourceQuery;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Time buckets of a campaign and the period each one is reported in. */
public final class Periods {

    private Periods() {}

    /** Name of the period a day falls in, written the way DHIS2 does. */
    public static String of(LocalDate day, PeriodType type) {
        return switch (type) {
            case DAILY -> day.format(DateTimeFormatter.BASIC_ISO_DATE);
            case WEEKLY -> day.get(IsoFields.WEEK_BASED_YEAR) + "W" + day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            case MONTHLY -> day.format(DateTimeFormatter.ofPattern("yyyyMM"));
            case QUARTERLY -> day.getYear() + "Q" + day.get(IsoFields.QUARTER_OF_YEAR);
            case YEARLY -> Integer.toString(day.getYear());
        };
    }

    /** First and last day of a period, from its name. */
    public static Campaign.Window days(String period, PeriodType type) {
        int year = Integer.parseInt(period.substring(0, 4));
        return switch (type) {
            case DAILY -> {
                LocalDate day = LocalDate.parse(period, DateTimeFormatter.BASIC_ISO_DATE);
                yield new Campaign.Window(day, day);
            }
            case WEEKLY -> {
                // 4 January is always in week 1
                LocalDate monday = LocalDate.of(year, 1, 4).with(IsoFields.WEEK_OF_WEEK_BASED_YEAR, Long.parseLong(period.substring(5))).with(DayOfWeek.MONDAY);
                yield new Campaign.Window(monday, monday.plusDays(6));
            }
            case MONTHLY -> months(LocalDate.of(year, Integer.parseInt(period.substring(4)), 1), 1);
            case QUARTERLY -> months(LocalDate.of(year, Integer.parseInt(period.substring(5)) * 3 - 2, 1), 3);
            case YEARLY -> months(LocalDate.of(year, 1, 1), 12);
        };
    }

    private static Campaign.Window months(LocalDate first, int count) {
        return new Campaign.Window(first, first.plusMonths(count).minusDays(1));
    }

    /** Period of a bucket: the one it starts in, or the bucket itself when rows are split by period. */
    public static Optional<String> ofBucket(String bucket, Profile profile, Campaign campaign) {
        PeriodType type = profile.time().periodType();
        return switch (profile.time().bucket()) {
            case BY_PERIOD -> Optional.of(bucket);
            case WHOLE_CAMPAIGN -> Optional.ofNullable(campaign.start()).map(d -> of(d, type));
            case BY_CYCLE -> Optional.ofNullable(campaign.cycles().get(Integer.valueOf(bucket))).map(w -> of(w.start(), type));
        };
    }

    /** First and last day of every bucket that has started by {@code today}. */
    public static Map<String, Campaign.Window> windows(Profile profile, Campaign campaign, LocalDate today) {
        Map<String, Campaign.Window> out = new LinkedHashMap<>();
        switch (profile.time().bucket()) {
            case WHOLE_CAMPAIGN -> out.put(SourceQuery.WHOLE, new Campaign.Window(campaign.start(), campaign.end()));
            case BY_CYCLE -> campaign.cycles().forEach((id, w) -> out.put(id.toString(), w));
            case BY_PERIOD -> {
                LocalDate last = campaign.end() == null || campaign.end().isAfter(today) ? today : campaign.end();
                for (LocalDate day = campaign.start(); day != null && !day.isAfter(last); day = day.plusDays(1)) {
                    out.merge(of(day, profile.time().periodType()), new Campaign.Window(day, day),
                            (a, b) -> new Campaign.Window(a.start(), b.end()));
                }
                // the period going on today isn't over just because today is the last day looked at
                if (last.equals(today) && !today.equals(campaign.end())) {
                    out.computeIfPresent(of(today, profile.time().periodType()), (k, w) -> new Campaign.Window(w.start(), null));
                }
            }
        }
        out.values().removeIf(w -> w.start() == null || w.start().isAfter(today));
        return out;
    }
}
