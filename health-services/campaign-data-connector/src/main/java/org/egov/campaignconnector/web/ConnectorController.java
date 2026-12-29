package org.egov.campaignconnector.web;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.ProfileRepository;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.model.Issue;
import org.egov.campaignconnector.pipeline.Periods;
import org.egov.campaignconnector.run.DueService;
import org.egov.campaignconnector.run.Run;
import org.egov.campaignconnector.run.Run.Mode;
import org.egov.campaignconnector.run.RunService;
import org.egov.campaignconnector.run.RunStore;
import org.egov.campaignconnector.source.CampaignFinder;
import org.egov.campaignconnector.destination.Comparison;
import org.egov.campaignconnector.destination.TargetValue;
import org.egov.campaignconnector.destination.Targets;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** The API. It has no login of its own: keep it inside the cluster. */
@RestController
@RequestMapping("/v1")
public class ConnectorController {

    private static final String TENANT = "X-Tenant-ID";
    private static final int MAX_NAME = 128;

    /** @param buckets cycles or periods; left out = all */
    public record StartRequest(String profileId, Mode mode, Set<String> buckets, String requestedBy) {}

    public record PauseRequest(String pausedBy) {}

    private final ProfileRepository profiles;
    private final CampaignFinder campaigns;
    private final RunService runs;
    private final RunStore store;
    private final DueService due;
    private final Targets targets;

    public ConnectorController(ProfileRepository profiles, CampaignFinder campaigns, RunService runs, RunStore store, DueService due,
                               Targets targets) {
        this.profiles = profiles;
        this.campaigns = campaigns;
        this.runs = runs;
        this.store = store;
        this.due = due;
        this.targets = targets;
    }

    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Run start(@RequestHeader(TENANT) String tenantId, @RequestBody StartRequest request) {
        if (request.profileId() == null || request.mode() == null) {
            throw new ApiErrors.BadRequestException("profileId and mode are needed");
        }
        checkName("requestedBy", request.requestedBy());
        Profile profile = profile(tenantId, request.profileId());
        Campaign campaign = campaigns.find(profile)
                .orElseThrow(() -> new ApiErrors.NotFoundException("campaign " + profile.campaignNumber() + " is not in the data"));
        return runs.start(profile, campaign, request.mode(), request.buckets() == null ? Set.of() : request.buckets(), request.requestedBy());
    }

    /** Called once a day by the scheduler. Without a tenant it covers all of them. */
    @PostMapping("/runs/due")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public List<DueService.Started> startDue(@RequestHeader(name = TENANT, required = false) String tenantId) {
        return due.startDue(tenantId);
    }

    @GetMapping("/runs")
    public List<Run> list(@RequestHeader(TENANT) String tenantId, @RequestParam(required = false) String campaignNumber,
                          @RequestParam(defaultValue = "50") int limit) {
        return store.list(tenantId, campaignNumber, page(limit));
    }

    @GetMapping("/runs/{id}")
    public Run get(@RequestHeader(TENANT) String tenantId, @PathVariable String id) {
        return run(tenantId, id);
    }

    @GetMapping("/runs/{id}/values")
    public List<TargetValue> values(@RequestHeader(TENANT) String tenantId, @PathVariable String id,
                                            @RequestParam(defaultValue = "1000") int limit, @RequestParam(defaultValue = "0") int offset) {
        return store.values(run(tenantId, id).id(), page(limit), Math.max(offset, 0));
    }

    @GetMapping("/runs/{id}/issues")
    public List<Issue> issues(@RequestHeader(TENANT) String tenantId, @PathVariable String id,
                              @RequestParam(defaultValue = "1000") int limit, @RequestParam(defaultValue = "0") int offset) {
        return store.issues(run(tenantId, id).id(), page(limit), Math.max(offset, 0));
    }

    @GetMapping("/runs/{id}/compare")
    public Comparison compare(@RequestHeader(TENANT) String tenantId, @PathVariable String id) {
        return runs.compare(run(tenantId, id));
    }

    @PostMapping("/runs/{id}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Run retry(@RequestHeader(TENANT) String tenantId, @PathVariable String id) {
        runs.retry(run(tenantId, id));
        return run(tenantId, id);
    }

    @PostMapping("/runs/{id}/undo")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Run undo(@RequestHeader(TENANT) String tenantId, @PathVariable String id) {
        runs.undo(run(tenantId, id));
        return run(tenantId, id);
    }

    @GetMapping("/profiles")
    public Map<String, Object> profiles(@RequestHeader(TENANT) String tenantId) {
        Map<String, Object> out = new LinkedHashMap<>();
        profiles.all().stream().filter(p -> p.tenantId().equals(tenantId)).forEach(p -> out.put(p.id(), Map.of("enabled", p.enabled(),
                "campaignNumber", p.campaignNumber(), "schedule", p.schedule().when(), "indicators", p.codes().keySet(), "target", p.target().type(), "boundaries", p.boundaries().size())));
        return Map.of("profiles", out, "withMistakes", profiles.broken(tenantId));
    }

    /** Tries the connections and shows the campaign found and the periods it is reported in, to check a new config before its first run. */
    @GetMapping("/profiles/{id}/check")
    public Map<String, Object> check(@RequestHeader(TENANT) String tenantId, @PathVariable String id) {
        Profile profile = profile(tenantId, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("campaign", attempt(() -> campaigns.find(profile).<Object>map(c -> Map.of("found", c, "periods", periods(profile, c)))
                .orElse(Map.of("problem", "campaign " + profile.campaignNumber() + " is not in the data"))));
        out.put("target", attempt(() -> targets.of(profile).check()));
        return out;
    }

    /** Switches a campaign off: nothing of it is sent, by hand or by the schedule. DELETE switches it on again. */
    @PostMapping("/profiles/{id}/pause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void pause(@RequestHeader(TENANT) String tenantId, @PathVariable String id, @RequestBody PauseRequest request) {
        if (request.pausedBy() == null || request.pausedBy().isBlank()) throw new ApiErrors.BadRequestException("pausedBy is needed");
        checkName("pausedBy", request.pausedBy());
        store.pause(tenantId, profile(tenantId, id).id(), request.pausedBy());
    }

    @DeleteMapping("/profiles/{id}/pause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resume(@RequestHeader(TENANT) String tenantId, @PathVariable String id) {
        store.resume(tenantId, profile(tenantId, id).id());
    }

    /** Bucket -> period of the target, for the whole campaign, also what is still to come. */
    private static Map<String, String> periods(Profile profile, Campaign campaign) {
        LocalDate today = LocalDate.now(profile.timeZone());
        LocalDate until = campaign.end() == null || campaign.end().isBefore(today) ? today : campaign.end();
        Map<String, String> out = new LinkedHashMap<>();
        Periods.windows(profile, campaign, until).keySet()
                .forEach(bucket -> Periods.ofBucket(bucket, profile, campaign).ifPresent(period -> out.put(bucket, period)));
        return out;
    }

    private Profile profile(String tenantId, String id) {
        return profiles.find(tenantId, id).orElseThrow(() -> new ApiErrors.NotFoundException("there is no working profile " + id));
    }

    private Run run(String tenantId, String id) {
        return store.find(tenantId, id).orElseThrow(() -> new ApiErrors.NotFoundException("there is no run " + id));
    }

    private static void checkName(String field, String name) {
        if (name != null && name.length() > MAX_NAME) throw new ApiErrors.BadRequestException(field + " can have at most " + MAX_NAME + " characters");
    }

    private static int page(int limit) {
        return Math.clamp(limit, 1, 5000);
    }

    private static Object attempt(Supplier<Object> work) {
        try {
            return work.get();
        } catch (RuntimeException e) {
            return Map.of("problem", String.valueOf(e.getMessage()));
        }
    }
}
