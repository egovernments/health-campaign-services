package org.egov.campaignconnector.run;

import jakarta.annotation.PreDestroy;
import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.OnConflict;
import org.egov.campaignconnector.config.ProfileRepository;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.model.Issue;
import org.egov.campaignconnector.model.Issue.Severity;
import org.egov.campaignconnector.pipeline.Aggregator;
import org.egov.campaignconnector.pipeline.RuleValidator;
import org.egov.campaignconnector.run.Run.ChunkStatus;
import org.egov.campaignconnector.run.Run.Mode;
import org.egov.campaignconnector.run.Run.Status;
import org.egov.campaignconnector.source.IndicatorReader;
import org.egov.campaignconnector.destination.Comparison;
import org.egov.campaignconnector.destination.Placement;
import org.egov.campaignconnector.destination.SendResult;
import org.egov.campaignconnector.destination.TargetException;
import org.egov.campaignconnector.destination.TargetSystem;
import org.egov.campaignconnector.destination.TargetValue;
import org.egov.campaignconnector.destination.Targets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Count, check, map, test send, send, compare. Each run works in the background and leaves everything in the audit tables. */
@Service
public class RunService {

    /** The request can't be done in the current state; the message says why. */
    public static class NotAllowedException extends RuntimeException {
        public NotAllowedException(String message) {
            super(message);
        }
    }

    private record Outcome(Status status, Map<String, Object> summary, String error) {}

    private static final Logger log = LoggerFactory.getLogger(RunService.class);
    private static final int EXAMPLES = 20;

    private final ProfileRepository profiles;
    private final IndicatorReader reader;
    private final Targets targets;
    private final RunStore store;
    // few at a time, to go easy on ClickHouse and on the target
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    public RunService(ProfileRepository profiles, IndicatorReader reader, Targets targets, RunStore store) {
        this.profiles = profiles;
        this.reader = reader;
        this.targets = targets;
        this.store = store;
        heartbeat.scheduleWithFixedDelay(this::beat, 1, 1, TimeUnit.MINUTES);
    }

    /** @param buckets cycles or periods to report; empty = all */
    public Run start(Profile profile, Campaign campaign, Mode mode, Set<String> buckets, String requestedBy) {
        if (mode == Mode.LIVE) checkMayGoLive(profile);
        long now = System.currentTimeMillis();
        Run run = new Run(UUID.randomUUID().toString(), profile.tenantId(), profile.id(), campaign.number(), address(profile), mode, Status.RUNNING,
                buckets, null, null, requestedBy, now, now);
        store.start(run);
        work(run, () -> execute(run, profile, campaign));
        return run;
    }

    /** Sends again what didn't go through, with the values saved at the time. */
    public void retry(Run asked) {
        Run run = current(asked);
        Profile profile = liveProfile(run);
        checkMayGoLive(profile);
        if (run.status() != Status.FAILED) throw new NotAllowedException("only a failed run can be retried");
        // a run stopped by the test send or by old data has sent nothing, and must not get past those checks here
        if (!hasSent(run)) throw new NotAllowedException("the run was stopped before anything was sent; start a new one");
        boolean errors = store.hasErrors(run.id());
        store.reopen(run);
        work(run, () -> {
            List<String> others = store.othersInTheSamePlace(run);
            return others.isEmpty() ? send(run, profile, new LinkedHashMap<>(), errors) : new Outcome(Status.FAILED, Map.of(), wouldOverwrite(others));
        });
    }

    /**
     * Deletes from the target every value this run may have written. Values from before the run don't come back. It also
     * pauses the campaign, or the schedule would send everything again.
     */
    public void undo(Run asked) {
        Run run = current(asked);
        Profile profile = liveProfile(run);
        if (run.status() == Status.UNDONE) throw new NotAllowedException("the run is already undone");
        TargetSystem target = targets.of(profile);
        if (!target.canUndo()) throw new NotAllowedException("this target has no undo; it is not set in target.options");
        store.reopen(run);
        store.pause(run.tenantId(), run.profileId(), "undo");
        work(run, () -> {
            int deleted = 0;
            List<String> refused = new ArrayList<>();
            for (Map.Entry<Integer, List<TargetValue>> chunk : store.chunks(run.id(), EnumSet.complementOf(
                    EnumSet.of(ChunkStatus.PENDING, ChunkStatus.UNDONE))).entrySet()) {
                try {
                    SendResult result = target.undo(chunk.getValue());
                    // what was rejected with the same words when it was sent never got there, so there is nothing to delete
                    List<String> left = new ArrayList<>(result.problems());
                    store.sendProblems(run.id(), chunk.getKey()).forEach(left::remove);
                    // otherwise the chunk keeps its state and answer, and a second undo tries it again
                    if (left.isEmpty()) store.chunk(run.id(), chunk.getKey(), ChunkStatus.UNDONE, null);
                    refused.addAll(left);
                    deleted += result.counts().getOrDefault("deleted", result.problems().isEmpty() ? chunk.getValue().size() : 0);
                } catch (TargetException e) {
                    return new Outcome(Status.UNDO_FAILED, Map.of("deleted", deleted), e.getMessage());
                }
            }
            if (!refused.isEmpty()) {
                return new Outcome(Status.UNDO_FAILED, Map.of("deleted", deleted, "notDeleted", refused.stream().limit(EXAMPLES).toList()),
                        "The target refused to delete some values: " + refused.getFirst());
            }
            return new Outcome(Status.UNDONE, Map.of("deleted", deleted), null);
        });
    }

    /** What the run sent against what the target holds now. */
    public Comparison compare(Run run) {
        List<TargetValue> sent = store.chunks(run.id(), Set.of(ChunkStatus.SENT, ChunkStatus.SENT_WITH_CONFLICTS)).values().stream()
                .flatMap(List::stream).toList();
        return targets.of(profile(run)).compare(sent)
                .orElseThrow(() -> new NotAllowedException("this kind of target can't be read back"));
    }

    private Profile profile(Run run) {
        return profiles.find(run.tenantId(), run.profileId())
                .orElseThrow(() -> new NotAllowedException("profile " + run.profileId() + " no longer exists or has mistakes"));
    }

    private static String address(Profile profile) {
        return profile.target().type() + " " + profile.target().baseUrl();
    }

    private void checkMayGoLive(Profile profile) {
        if (!profile.enabled()) throw new NotAllowedException("profile " + profile.id() + " is not enabled; only PREVIEW and DRY_RUN are possible");
        if (store.isPaused(profile.tenantId(), profile.id())) {
            throw new NotAllowedException("campaign " + profile.campaignNumber() + " is paused; switch it on again first");
        }
    }

    private boolean hasSent(Run run) {
        return store.chunkCounts(run.id()).keySet().stream().anyMatch(s -> !s.equals(ChunkStatus.PENDING.name()));
    }

    /** The run as it is now: one whose pod died counts as failed. */
    private Run current(Run run) {
        store.releaseDead(run);
        return store.find(run.tenantId(), run.id()).orElse(run);
    }

    private Profile liveProfile(Run run) {
        if (run.mode() != Mode.LIVE) throw new NotAllowedException("a " + run.mode() + " run has sent nothing");
        if (run.status() == Status.RUNNING) throw new NotAllowedException("the run is still going on");
        boolean newer = store.ofProfile(run.tenantId(), run.profileId(), Mode.LIVE).stream()
                .anyMatch(r -> r.createdTime() > run.createdTime() && r.status() != Status.UNDONE && hasSent(r));
        // both write to the same places, so touching the older run would damage the newer one
        if (newer) throw new NotAllowedException("a newer live run of this campaign has sent values since");
        Profile profile = profile(run);
        if (!run.target().equals(address(profile))) {
            throw new NotAllowedException("the run went to " + run.target() + ", but the profile now points to " + address(profile));
        }
        return profile;
    }

    private Outcome execute(Run run, Profile profile, Campaign campaign) {
        IndicatorReader.Reading reading = reader.read(profile, campaign.number());
        List<AggregateRow> rows = Aggregator.finish(reading.rows(), profile.indicators().values(), run.buckets(), profile.checks().zeroFill());
        List<Issue> issues = new ArrayList<>(reading.issues());
        boolean oldData = issues.stream().anyMatch(i -> i.severity() == Severity.ERROR);
        Set<String> found = reading.rows().stream().map(AggregateRow::bucket).collect(Collectors.toSet());
        run.buckets().stream().filter(b -> !found.contains(b))
                .forEach(b -> issues.add(new Issue(Severity.WARN, "NO_DATA", null, null, b, "nothing was counted in bucket " + b)));

        List<Issue> broken = RuleValidator.validate(rows, profile.rules());
        issues.addAll(broken);
        Set<List<String>> blocked = !profile.checks().blockOnError() ? Set.of() : broken.stream()
                .filter(i -> i.severity() == Severity.ERROR).map(i -> List.of(i.boundary(), i.bucket())).collect(Collectors.toSet());
        List<AggregateRow> wanted = rows.stream().filter(r -> profile.isChosen(r.indicator())).toList();
        List<AggregateRow> allowed = wanted.stream().filter(r -> !blocked.contains(List.of(r.boundary(), r.bucket()))).toList();

        TargetSystem target = targets.of(profile);
        Placement.Result mapped = Placement.place(allowed, profile, campaign, target);
        issues.addAll(mapped.issues());
        // one boundary's values stay together, so a chunk that fails affects few of them
        List<TargetValue> values = mapped.values().stream().sorted(Comparator.comparing(v -> v.row().boundary())).toList();
        store.savePlan(run.id(), values, issues, profile.target().chunkSize());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("sources", reading.sources());
        summary.put("counted", wanted.size());
        summary.put("blockedByRules", wanted.size() - allowed.size());
        summary.put("valuesToSend", values.size());
        summary.put("issues", issues.stream().collect(Collectors.groupingBy(i -> i.severity() + " " + i.reason(), TreeMap::new, Collectors.counting())));
        boolean errors = issues.stream().anyMatch(i -> i.severity() == Severity.ERROR);
        List<String> others = store.othersInTheSamePlace(run);
        if (!others.isEmpty()) summary.put("wouldOverwrite", others);
        Status done = errors || !others.isEmpty() ? Status.COMPLETED_WITH_ISSUES : Status.COMPLETED;

        if (run.mode() == Mode.PREVIEW) return new Outcome(done, summary, null);
        // before the empty check: an old and still empty table must not count as sent, or the schedule would stop
        if (oldData) return new Outcome(Status.FAILED, summary, "Nothing was sent: the data is too old, see the issues");
        if (values.isEmpty()) return new Outcome(done, summary, null);

        List<String> conflicts = testSend(target, values, profile.target().chunkSize());
        summary.put("testSend", Map.of("conflicts", conflicts.size(), "examples", conflicts.stream().limit(EXAMPLES).toList()));
        if (run.mode() == Mode.DRY_RUN) return new Outcome(conflicts.isEmpty() ? done : Status.COMPLETED_WITH_ISSUES, summary, null);
        if (!conflicts.isEmpty() && profile.target().onConflict() == OnConflict.STOP) {
            return new Outcome(Status.FAILED, summary, "Nothing was sent: the target rejected values in the test send");
        }
        if (!others.isEmpty()) return new Outcome(Status.FAILED, summary, wouldOverwrite(others));
        return send(run, profile, summary, errors);
    }

    private static String wouldOverwrite(List<String> campaigns) {
        return "Nothing was sent: it would overwrite values of campaign " + String.join(", ", campaigns)
                + " in the target. Give this campaign its own codes there, see README";
    }

    private static List<String> testSend(TargetSystem target, List<TargetValue> values, int size) {
        List<String> conflicts = new ArrayList<>();
        for (int i = 0; i < values.size(); i += size) {
            conflicts.addAll(target.testSend(values.subList(i, Math.min(values.size(), i + size))).problems());
        }
        return conflicts;
    }

    private Outcome send(Run run, Profile profile, Map<String, Object> summary, boolean errors) {
        TargetSystem target = targets.of(profile);
        List<TargetValue> sent = new ArrayList<>();
        String problem = null;
        for (Map.Entry<Integer, List<TargetValue>> chunk : store.chunks(run.id(), EnumSet.complementOf(
                EnumSet.of(ChunkStatus.SENT, ChunkStatus.UNDONE))).entrySet()) {
            store.chunk(run.id(), chunk.getKey(), ChunkStatus.SENDING, null);
            try {
                SendResult result = target.send(chunk.getValue());
                store.chunk(run.id(), chunk.getKey(), result.problems().isEmpty() ? ChunkStatus.SENT : ChunkStatus.SENT_WITH_CONFLICTS, result);
                sent.addAll(chunk.getValue());
            } catch (TargetException e) {
                store.chunk(run.id(), chunk.getKey(), ChunkStatus.FAILED, Map.of("error", e.getMessage()));
                problem = e.getMessage();
                if (e.isLogin()) break;
            }
        }
        Map<String, Integer> chunks = store.chunkCounts(run.id());
        summary.put("chunks", chunks);
        if (problem != null) return new Outcome(Status.FAILED, summary, "Not everything was sent, retry to send the rest: " + problem);

        Optional<Comparison> read;
        try {
            read = target.compare(sent);
        } catch (TargetException e) {
            summary.put("comparison", "could not be done: " + e.getMessage());
            return new Outcome(Status.COMPLETED_WITH_ISSUES, summary, null);
        }
        boolean accepted = !errors && !chunks.containsKey(ChunkStatus.SENT_WITH_CONFLICTS.name());
        if (read.isEmpty()) {
            summary.put("comparison", "this kind of target can't be read back");
            return new Outcome(accepted ? Status.COMPLETED : Status.COMPLETED_WITH_ISSUES, summary, null);
        }
        Comparison comparison = read.get();
        summary.put("comparison", Map.of("sent", comparison.sent(), "matched", comparison.matched(), "zerosNotStored", comparison.zerosNotStored(),
                "missing", comparison.missing().size(), "different", comparison.different().size()));
        return new Outcome(accepted && comparison.isClean() ? Status.COMPLETED : Status.COMPLETED_WITH_ISSUES, summary, null);
    }

    private void work(Run run, Supplier<Outcome> task) {
        active.add(run.id());
        workers.submit(() -> {
            Outcome outcome;
            try {
                outcome = task.get();
            } catch (Throwable e) {
                // also an Error: the campaign would stay locked otherwise
                log.error("Run {} of campaign {} failed", run.id(), run.campaignNumber(), e);
                outcome = new Outcome(Status.FAILED, Map.of(), e.getMessage() == null ? e.toString() : e.getMessage());
            }
            try {
                store.finish(run.id(), outcome.status(), outcome.summary(), outcome.error());
                log.info("Run {} of campaign {} ended: {}", run.id(), run.campaignNumber(), outcome.status());
            } catch (Exception e) {
                log.error("The result of run {} could not be saved", run.id(), e);
            } finally {
                active.remove(run.id());
            }
        });
    }

    private void beat() {
        try {
            store.touch(Set.copyOf(active));
        } catch (Exception e) {
            log.warn("Heartbeat failed: {}", e.getMessage());
        }
    }

    @PreDestroy
    void stop() {
        heartbeat.shutdownNow();
        workers.shutdown();
    }
}
