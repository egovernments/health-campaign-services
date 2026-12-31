package org.egov.dedupe;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.egov.dedupe.LinkRepository.Change;
import org.egov.dedupe.LinkRepository.Link;
import org.egov.dedupe.LinkRepository.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Writes approved links into HCM, and undoes them.
 *
 * HCM saves an update some time after it accepts it, and can still drop it. So a run does not trust its
 * own writes: it reads the records, sends only what is still different, and looks again later. A link is
 * done when a run finds nothing to change. This also makes a run safe to repeat after a failure.
 *
 * The person record is never written. HCM returns it with masked values to a caller without the right
 * role, and an update would then save the masked values.
 */
@Component
class MergeJob {
    private static final Logger log = LoggerFactory.getLogger(MergeJob.class);
    private static final List<Entity> MOVED = List.of(Entity.TASK, Entity.SIDE_EFFECT, Entity.REFERRAL);

    private final HcmClient hcm;
    private final MatchRepository matches;
    private final LinkRepository links;
    private final DedupeProperties properties;

    MergeJob(HcmClient hcm, MatchRepository matches, LinkRepository links, DedupeProperties properties) {
        this.hcm = hcm;
        this.matches = matches;
        this.links = links;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${dedupe.merge.interval-ms}")
    void run() {
        for (Optional<Link> work = links.takeWork(); work.isPresent(); work = links.takeWork()) {
            Link link = work.get();
            try {
                if (link.status() == Status.MERGING) {
                    merge(link);
                } else {
                    undo(link);
                }
            } catch (HcmException e) {
                long wait = Math.min(3600, properties.merge().verifySeconds() * (1L << Math.min(link.attempts(), 10)));
                log.warn("Link {} waits {} s: {}", link.id(), wait, e.getMessage());
                links.tryLater(link, e.getMessage(), wait);
            }
        }
        for (Optional<Link> work = links.takeRecheck(); work.isPresent(); work = links.takeRecheck()) {
            Link link = work.get();
            try {
                links.finishRecheck(link, hasDoubleDose(link.tenantId(), enrolment(link, links.root(link))));
            } catch (HcmException e) {
                log.warn("The dose check of link {} waits: {}", link.id(), e.getMessage());
            }
        }
    }

    private void merge(Link link) {
        String tenant = link.tenantId();
        String targetRef = links.root(link);
        ObjectNode target = enrolment(link, targetRef);
        ObjectNode duplicate = enrolment(link, link.duplicateRef());
        ObjectNode member = member(link);
        // Not after the first write: a person who joins the household later must not stop a finished merge.
        if (Marker.get(member) == null && isHeadOfOthers(tenant, member)) {
            links.finish(link, Status.BLOCKED, "The duplicate is the head of a household with other members", false);
            return;
        }

        int sent = 0;
        // Hide the duplicate first: a worker who downloads between the steps must not see a child without doses.
        sent += mark(link, Entity.MEMBER, member, link.keepRef());
        sent += mark(link, Entity.BENEFICIARY, duplicate, link.keepRef());
        for (Entity entity : MOVED) {
            for (ObjectNode record : entity == Entity.SIDE_EFFECT
                    ? sideEffects(link, duplicate) : attached(entity, tenant, duplicate)) {
                Change change = new Change(entity, text(record, "clientReferenceId"), text(record, "projectBeneficiaryId"),
                        text(record, "projectBeneficiaryClientReferenceId"), text(target, "id"), text(target, "clientReferenceId"));
                links.logChange(link, change);
                point(record, change.newId(), change.newRef());
                hcm.update(entity, tenant, record);
                sent++;
            }
        }
        matches.setDormant(tenant, link.projectId(), link.duplicateRef(), true);
        if (sent > 0) {
            links.tryLater(link, null, properties.merge().verifySeconds());
        } else if (links.finish(link, Status.MERGED, null, hasDoubleDose(tenant, target))) {
            log.info("Link {} is merged", link.id());
        }
    }

    private void undo(Link link) {
        int sent = 0;
        for (Change change : links.changes(link)) {
            List<ObjectNode> found = hcm.search(change.entity(), link.tenantId(), "clientReferenceId", List.of(change.recordRef()));
            if (found.isEmpty()) {
                continue; // Deleted in HCM after the merge.
            }
            ObjectNode record = found.get(0);
            if (MOVED.contains(change.entity())) {
                String now = text(record, "projectBeneficiaryClientReferenceId");
                if (change.newRef().equals(now)) {
                    point(record, change.oldId(), change.oldRef());
                    hcm.update(change.entity(), link.tenantId(), record);
                    sent++;
                } else if (!change.oldRef().equals(now)) {
                    // Stays merged. A person must first look at the later change.
                    links.finish(link, Status.MERGED, "No undo: a dose moved to a third record after the merge", link.doubleDose());
                    return;
                }
            } else if (Marker.get(record) != null) {
                Marker.set(record, change.entity().requestKey, null);
                hcm.update(change.entity(), link.tenantId(), record);
                sent++;
            }
        }
        if (sent > 0) {
            links.tryLater(link, null, properties.merge().verifySeconds());
        } else {
            matches.setDormant(link.tenantId(), link.projectId(), link.duplicateRef(), false);
            if (links.finish(link, Status.UNDONE, null, false)) {
                log.info("Link {} is undone", link.id());
            }
        }
    }

    private int mark(Link link, Entity entity, ObjectNode record, String keepRef) {
        if (keepRef.equals(Marker.get(record))) {
            return 0;
        }
        links.logChange(link, new Change(entity, text(record, "clientReferenceId"), null, null, null, keepRef));
        Marker.set(record, entity.requestKey, keepRef);
        hcm.update(entity, link.tenantId(), record);
        return 1;
    }

    /** The records of one kind that still point to this enrolment. */
    private List<ObjectNode> attached(Entity entity, String tenant, ObjectNode enrolment) {
        return hcm.search(entity, tenant, "projectBeneficiaryClientReferenceId",
                List.of(text(enrolment, "clientReferenceId")));
    }

    /** HCM finds side effects only by their dose. A second run finds the moved doses in the log. */
    private List<ObjectNode> sideEffects(Link link, ObjectNode duplicate) {
        String duplicateRef = text(duplicate, "clientReferenceId");
        List<String> doses = links.changes(link).stream().filter(c -> c.entity() == Entity.TASK).map(Change::recordRef).toList();
        return hcm.search(Entity.SIDE_EFFECT, link.tenantId(), "taskClientReferenceId", doses).stream()
                .filter(s -> duplicateRef.equals(text(s, "projectBeneficiaryClientReferenceId"))).toList();
    }

    private ObjectNode enrolment(Link link, String childRef) {
        String ref = matches.find(link.tenantId(), link.projectId(), childRef)
                .orElseThrow(() -> new HcmException("a child is missing in the matching table")).beneficiaryRef();
        return one(Entity.BENEFICIARY, link.tenantId(), "clientReferenceId", ref);
    }

    private ObjectNode member(Link link) {
        return one(Entity.MEMBER, link.tenantId(), "individualClientReferenceId", link.duplicateRef());
    }

    private ObjectNode one(Entity entity, String tenant, String field, String value) {
        return hcm.search(entity, tenant, field, List.of(value)).stream().findFirst()
                .orElseThrow(() -> new HcmException(entity.requestKey + " is not in HCM"));
    }

    private boolean isHeadOfOthers(String tenant, ObjectNode member) {
        return member.path("isHeadOfHousehold").asBoolean(false)
                && hcm.search(Entity.MEMBER, tenant, "householdClientReferenceId",
                        List.of(text(member, "householdClientReferenceId"))).stream()
                .anyMatch(other -> Marker.get(other) == null
                        && !text(other, "clientReferenceId").equals(text(member, "clientReferenceId")));
    }

    /** Two given doses with the same cycle and dose number. */
    private boolean hasDoubleDose(String tenant, ObjectNode target) {
        Set<String> seen = new HashSet<>();
        for (ObjectNode task : attached(Entity.TASK, tenant, target)) {
            List<String> number = new ArrayList<>();
            for (JsonNode field : task.path("additionalFields").path("fields")) {
                if (Set.of("cycleIndex", "doseIndex").contains(field.path("key").asText())) {
                    number.add(field.path("key").asText() + "=" + field.path("value").asText().replaceFirst("^0+(?=.)", ""));
                }
            }
            number.sort(null);
            if (number.size() == 2 && "ADMINISTRATION_SUCCESS".equals(task.path("status").asText())
                    && !seen.add(String.join(",", number))) {
                return true;
            }
        }
        return false;
    }

    private static void point(ObjectNode record, String enrolmentId, String enrolmentRef) {
        record.put("projectBeneficiaryId", enrolmentId);
        record.put("projectBeneficiaryClientReferenceId", enrolmentRef);
    }

    private static String text(JsonNode record, String field) {
        return record.path(field).asText(null);
    }
}
