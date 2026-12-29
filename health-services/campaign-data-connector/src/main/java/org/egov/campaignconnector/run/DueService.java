package org.egov.campaignconnector.run;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.When;
import org.egov.campaignconnector.config.ProfileRepository;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.run.Run.Mode;
import org.egov.campaignconnector.source.CampaignFinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The daily call: finds the campaigns of every enabled profile and starts what is due. Calling it twice does no harm. */
@Service
public class DueService {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Started(String profileId, String campaignNumber, Mode mode, Set<String> buckets, String runId, String problem) {}

    private static final Logger log = LoggerFactory.getLogger(DueService.class);

    private final ProfileRepository profiles;
    private final CampaignFinder campaigns;
    private final RunStore store;
    private final RunService runs;

    public DueService(ProfileRepository profiles, CampaignFinder campaigns, RunStore store, RunService runs) {
        this.profiles = profiles;
        this.campaigns = campaigns;
        this.store = store;
        this.runs = runs;
    }

    /** @param tenantId only this tenant's profiles; null = all */
    public List<Started> startDue(String tenantId) {
        List<Started> out = new ArrayList<>();
        for (Profile profile : profiles.all()) {
            if (!profile.enabled() || profile.schedule().when() == When.MANUAL || tenantId != null && !tenantId.equals(profile.tenantId())) continue;
            try {
                for (Campaign campaign : campaigns.all(profile)) start(profile, campaign, out);
            } catch (RuntimeException e) {
                // one country's trouble must not stop the others
                log.error("The campaigns of profile {} could not be read", profile.id(), e);
                out.add(new Started(profile.id(), null, null, null, null, e.getMessage()));
            }
        }
        return out;
    }

    private void start(Profile profile, Campaign campaign, List<Started> out) {
        Set<String> due = null;
        try {
            if (store.isPaused(profile.tenantId(), profile.id(), campaign.number())) return;
            String problem = DueRule.problem(profile, campaign);
            if (problem != null) out.add(new Started(profile.id(), campaign.number(), null, null, null, problem));
            due = DueRule.due(profile, campaign, store.ofCampaign(profile.tenantId(), profile.id(), campaign.number(), Mode.LIVE),
                    LocalDate.now(profile.timeZone()));
            if (due.isEmpty()) return;
            Run run = runs.start(profile, campaign, Mode.LIVE, due, "schedule");
            out.add(new Started(profile.id(), campaign.number(), Mode.LIVE, due, run.id(), null));
        } catch (RuntimeException e) {
            log.warn("Campaign {} of profile {} was not started: {}", campaign.number(), profile.id(), e.toString());
            out.add(new Started(profile.id(), campaign.number(), Mode.LIVE, due, null, String.valueOf(e.getMessage())));
        }
    }
}
