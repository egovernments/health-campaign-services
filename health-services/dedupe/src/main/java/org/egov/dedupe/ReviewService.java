package org.egov.dedupe;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.egov.dedupe.LinkRepository.Link;
import org.egov.dedupe.LinkRepository.Status;
import org.egov.dedupe.MatchRepository.Child;
import org.egov.dedupe.ReviewController.UserInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Shows proposed links to reviewers and stores their decisions. A reviewer sees only the own projects. */
@Service
class ReviewService {
    private static final Logger log = LoggerFactory.getLogger(ReviewService.class);

    enum Action { APPROVE, REJECT, UNDO }

    enum Source { HCM, MATCHING_TABLE }

    record Dose(String status, String cycle, String dose, long givenAt) {
    }

    record ChildView(String childRef, String name, LocalDate birthDate, String gender, String locality,
                     long registeredAt, List<Dose> doses, Source source) {
    }

    record LinkView(UUID id, Status status, double score, String reason, boolean doubleDose, OffsetDateTime createdAt,
                    ChildView keep, ChildView duplicate) {
    }

    record Page(@JsonProperty("Links") List<LinkView> links, @JsonProperty("TotalCount") long totalCount) {
    }

    /** The new status, or the code and message of the refusal. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Result(UUID linkId, Status status, String code, String message) {
    }

    private final HcmClient hcm;
    private final MatchRepository matches;
    private final LinkRepository links;
    private final DedupeProperties properties;

    ReviewService(HcmClient hcm, MatchRepository matches, LinkRepository links, DedupeProperties properties) {
        this.hcm = hcm;
        this.matches = matches;
        this.links = links;
        this.properties = properties;
    }

    Page search(UserInfo user, Status status, int limit, int offset) {
        List<String> projects = projectsOf(user);
        List<Link> found = links.list(user.tenantId(), status, projects, limit, offset);
        Map<String, Child> children = new HashMap<>();
        for (Link link : found) {
            for (String ref : List.of(link.keepRef(), link.duplicateRef())) {
                matches.find(link.tenantId(), link.projectId(), ref).ifPresent(c -> children.put(c.beneficiaryRef(), c));
            }
        }
        Map<String, ChildView> views = views(user.tenantId(), children);
        List<LinkView> page = found.stream().map(l -> new LinkView(l.id(), l.status(), l.score(), l.reason(), l.doubleDose(), l.createdAt(),
                views.get(l.projectId() + l.keepRef()), views.get(l.projectId() + l.duplicateRef()))).toList();
        return new Page(page, links.count(user.tenantId(), status, projects));
    }

    Status decide(UserInfo user, UUID linkId, Action action, String note) {
        return decide(user, projectsOf(user), linkId, action, note);
    }

    /** A refused link does not stop the others. */
    List<Result> decideAll(UserInfo user, List<UUID> linkIds, Action action, String note) {
        List<String> projects = projectsOf(user);
        return linkIds.stream().distinct().map(id -> {
            try {
                return new Result(id, decide(user, projects, id, action, note), null, null);
            } catch (ReviewException e) {
                return new Result(id, null, e.code, e.getMessage());
            }
        }).toList();
    }

    private Status decide(UserInfo user, List<String> projects, UUID linkId, Action action, String note) {
        Link link = links.find(linkId)
                .filter(l -> l.tenantId().equals(user.tenantId()))
                .filter(l -> Arrays.stream(l.projectPath().split("\\.")).anyMatch(projects::contains))
                .orElseThrow(() -> new ReviewException(HttpStatus.NOT_FOUND, "NO_LINK", "This link is not in your area"));
        if (action == Action.UNDO && links.isMergedAway(link, link.keepRef())) {
            throw new ReviewException(HttpStatus.CONFLICT, "LATER_LINK",
                    "The kept record was later merged into another record. Undo that link first");
        }
        Status to = switch (action) {
            case APPROVE -> Status.MERGING;
            case REJECT -> Status.REJECTED;
            case UNDO -> Status.UNDOING;
        };
        List<Status> from = switch (action) {
            case APPROVE -> List.of(Status.PROPOSED, Status.REJECTED, Status.BLOCKED, Status.UNDONE);
            case REJECT -> List.of(Status.PROPOSED, Status.BLOCKED);
            case UNDO -> List.of(Status.MERGING, Status.MERGED);
        };
        // The undo waits, so that HCM can first save the last writes of the merge.
        int delay = action == Action.UNDO ? properties.merge().verifySeconds() : 0;
        try {
            if (!links.decide(link, from, to, action.name(), user.uuid(), note, delay)) {
                throw new ReviewException(HttpStatus.CONFLICT, "WRONG_STATUS", "The link has another status now");
            }
        } catch (DuplicateKeyException e) {
            throw new ReviewException(HttpStatus.CONFLICT, "ALREADY_MERGED", "The duplicate is already merged into another record");
        }
        return to;
    }

    /** The projects where HCM has this user as staff. */
    private List<String> projectsOf(UserInfo user) {
        if (user.roles() == null || user.roles().stream().noneMatch(r -> properties.reviewerRole().equals(r.code()))) {
            throw new ReviewException(HttpStatus.FORBIDDEN, "NO_ROLE", "This needs the role " + properties.reviewerRole());
        }
        List<String> projects;
        try {
            long now = System.currentTimeMillis();
            projects = hcm.search(Entity.STAFF, user.tenantId(), "staffId", List.of(user.uuid())).stream()
                    .filter(s -> s.path("endDate").asLong(0) == 0 || s.path("endDate").asLong() >= now)
                    .map(s -> s.path("projectId").asText()).distinct().toList();
            links.saveArea(user.tenantId(), user.uuid(), projects);
        } catch (HcmException e) {
            projects = links.lastArea(user.tenantId(), user.uuid(), properties.reviewerAreaMaxAgeHours())
                    .orElseThrow(() -> new ReviewException(HttpStatus.SERVICE_UNAVAILABLE, "NO_AREA",
                            "Your area cannot be read now. Try again later"));
        }
        if (projects.isEmpty() || projects.equals(List.of(""))) {
            throw new ReviewException(HttpStatus.FORBIDDEN, "NO_PROJECT", "You are not in the staff of a project");
        }
        return projects;
    }

    /** Current values from HCM. If HCM does not answer, the values of the matching table. */
    private Map<String, ChildView> views(String tenantId, Map<String, Child> byEnrolment) {
        Map<String, ObjectNode> people = Map.of();
        Map<String, List<Dose>> doses = Map.of();
        Source source = Source.HCM;
        try {
            people = hcm.search(Entity.INDIVIDUAL, tenantId, "clientReferenceId",
                            byEnrolment.values().stream().map(Child::childRef).distinct().toList()).stream()
                    .collect(Collectors.toMap(p -> p.path("clientReferenceId").asText(), p -> p, (a, b) -> a));
            doses = hcm.search(Entity.TASK, tenantId, "projectBeneficiaryClientReferenceId", List.copyOf(byEnrolment.keySet()))
                    .stream().collect(Collectors.groupingBy(t -> t.path("projectBeneficiaryClientReferenceId").asText(),
                            Collectors.mapping(ReviewService::dose, Collectors.toList())));
        } catch (HcmException e) {
            log.warn("The review shows values of the matching table: {}", e.getMessage());
            source = Source.MATCHING_TABLE;
        }
        Map<String, ChildView> views = new HashMap<>();
        for (Child c : byEnrolment.values()) {
            ObjectNode person = source == Source.HCM ? people.get(c.childRef()) : null;
            String name = person == null ? c.nameClean() : Stream.of("givenName", "familyName")
                    .map(part -> person.path("name").path(part).asText("")).filter(p -> !p.isBlank())
                    .collect(Collectors.joining(" "));
            views.put(c.projectId() + c.childRef(), new ChildView(c.childRef(), name, c.birthDate(), c.gender(),
                    c.locality(), c.registeredAt(), source == Source.HCM ? doses.getOrDefault(c.beneficiaryRef(), List.of()) : null,
                    person == null ? Source.MATCHING_TABLE : Source.HCM));
        }
        return views;
    }

    private static Dose dose(JsonNode task) {
        Map<String, String> extra = new HashMap<>();
        task.path("additionalFields").path("fields").forEach(f -> extra.put(f.path("key").asText(), f.path("value").asText()));
        return new Dose(task.path("status").asText(null), extra.get("cycleIndex"), extra.get("doseIndex"),
                task.path("clientAuditDetails").path("createdTime").asLong(task.path("auditDetails").path("createdTime").asLong()));
    }
}
