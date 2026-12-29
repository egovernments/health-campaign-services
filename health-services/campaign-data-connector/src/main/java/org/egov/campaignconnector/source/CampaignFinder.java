package org.egov.campaignconnector.source;

import org.egov.campaignconnector.config.CampaignTable;
import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.ProfileRepository;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.query.SqlParams;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Finds the campaigns of a profile in the data itself, so a new campaign needs no entry anywhere. */
@Component
public class CampaignFinder {

    private final ClickHouseClient clickHouse;
    private final CampaignTable table;
    private final JsonMapper json;

    public CampaignFinder(ClickHouseClient clickHouse, ProfileRepository profiles, JsonMapper json) {
        this.clickHouse = clickHouse;
        this.table = profiles.campaignTable();
        this.json = json;
    }

    public List<Campaign> all(Profile profile) {
        return find(profile, null);
    }

    public Optional<Campaign> one(Profile profile, String number) {
        return find(profile, number).stream().findFirst();
    }

    private List<Campaign> find(Profile profile, String number) {
        CampaignTable.Fields f = table.fields();
        String campaign = SqlParams.name(f.campaign()), start = SqlParams.name(f.start()), end = SqlParams.name(f.end());
        String details = f.details() == null ? "''" : SqlParams.name(f.details());
        SqlParams params = new SqlParams();
        // out_ keeps the names of the answer apart from the table's own columns
        // a campaign has one project per boundary: its dates are the earliest and the latest of them
        String sql = "SELECT toString(" + campaign + ") AS out_number, any(toString(" + SqlParams.name(f.projectType()) + ")) AS out_type,"
                + "\n  toString(minIf(" + start + ", " + isSet(start) + ")) AS out_first_day, toString(maxIf(" + end + ", " + isSet(end) + ")) AS out_last_day,"
                + "\n  argMax(" + details + ", length(" + details + ")) AS out_details"
                + "\nFROM " + SqlParams.name(table.table()) + (table.latestOnly() ? " FINAL" : "")
                + "\nWHERE " + SqlParams.name(f.tenant()) + " = " + params.add(profile.tenantId())
                + " AND " + SqlParams.name(f.projectType()) + " IN ("
                + String.join(", ", profile.projectTypes().stream().sorted().map(params::add).toList()) + ")"
                + " AND " + campaign + (number == null ? " != ''" : " = " + params.add(number))
                + "\nGROUP BY out_number ORDER BY out_number";
        List<Campaign> campaigns = new ArrayList<>();
        for (JsonNode row : clickHouse.query(sql, params.values())) {
            LocalDate first = date(row.path("out_first_day").asString(), profile.timeZone());
            LocalDate last = date(row.path("out_last_day").asString(), profile.timeZone());
            String found = row.path("out_number").asString();
            Map<Integer, Campaign.Window> cycles = profile.cycles().containsKey(found)
                    ? fillEnds(new TreeMap<>(profile.cycles().get(found)), last)
                    : cycles(row.path("out_details").asString(), profile.timeZone(), last);
            campaigns.add(new Campaign(profile.tenantId(), found, row.path("out_type").asString(), first, last, cycles));
        }
        return campaigns;
    }

    private String isSet(String column) {
        return table.dates() == CampaignTable.Dates.EPOCH_MILLIS ? column + " > 0" : column + " > toDate32('1971-01-01')";
    }

    private LocalDate date(String text, ZoneId zone) {
        if (table.dates() == CampaignTable.Dates.DATE) {
            LocalDate day = text.isEmpty() ? null : LocalDate.parse(text.substring(0, 10));
            return day == null || day.getYear() < 1971 ? null : day;
        }
        return text.isEmpty() || text.equals("0") ? null : day(Long.parseLong(text), zone);
    }

    private Map<Integer, Campaign.Window> cycles(String details, ZoneId zone, LocalDate campaignEnd) {
        TreeMap<Integer, Campaign.Window> out = new TreeMap<>();
        if (table.cyclesPath() == null || details.isBlank()) return out;
        try {
            JsonNode list = json.readTree(details).at("/" + table.cyclesPath().replace('.', '/'));
            for (JsonNode cycle : list) {
                long start = cycle.path("startDate").asLong(0), end = cycle.path("endDate").asLong(0);
                int id = cycle.path("id").asInt(0);
                if (id > 0 && start > 0) out.put(id, new Campaign.Window(day(start, zone), end > 0 ? day(end, zone) : null));
            }
        } catch (JacksonException e) {
            return out;
        }
        return fillEnds(out, campaignEnd);
    }

    /** A cycle without an end lasts until the day before the next one starts, the last one until the campaign ends. */
    private static Map<Integer, Campaign.Window> fillEnds(TreeMap<Integer, Campaign.Window> cycles, LocalDate campaignEnd) {
        TreeMap<Integer, Campaign.Window> out = new TreeMap<>();
        cycles.forEach((id, w) -> {
            Map.Entry<Integer, Campaign.Window> next = cycles.higherEntry(id);
            LocalDate end = w.end() != null ? w.end() : next == null ? campaignEnd : next.getValue().start().minusDays(1);
            out.put(id, new Campaign.Window(w.start(), end));
        });
        return out;
    }

    private static LocalDate day(long millis, ZoneId zone) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
    }
}
