package org.egov.dedupe;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.egov.dedupe.MatchRepository.Child;
import org.egov.dedupe.MatchRepository.Match;
import org.egov.dedupe.MatchRepository.Pending;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reads each changed child from HCM, keeps the matching table current, and proposes links. */
@Component
class DetectJob {
    private static final Logger log = LoggerFactory.getLogger(DetectJob.class);
    private static final int BATCH = 100;
    private static final int MAX_ATTEMPTS = 10;
    private static final DateTimeFormatter HCM_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final HcmClient hcm;
    private final MatchRepository matches;
    private final LinkRepository links;
    private final DedupeProperties properties;

    DetectJob(HcmClient hcm, MatchRepository matches, LinkRepository links, DedupeProperties properties) {
        this.hcm = hcm;
        this.matches = matches;
        this.links = links;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${dedupe.detect.interval-ms}")
    void run() {
        List<Pending> work;
        do {
            work = matches.takePending(BATCH);
            work.stream().collect(Collectors.groupingBy(Pending::tenantId)).forEach(this::check);
        } while (work.size() == BATCH);
    }

    private void check(String tenantId, List<Pending> work) {
        try {
            List<String> refs = work.stream().map(Pending::childRef).toList();
            List<ObjectNode> people = hcm.search(Entity.INDIVIDUAL, tenantId, "clientReferenceId", refs);
            Map<String, ObjectNode> personByRef = byField(people, "clientReferenceId");
            Map<String, List<ObjectNode>> enrolments = hcm.search(Entity.BENEFICIARY, tenantId, "beneficiaryId",
                            people.stream().map(p -> p.path("id").asText()).toList()).stream()
                    .collect(Collectors.groupingBy(b -> b.path("beneficiaryClientReferenceId").asText()));
            List<ObjectNode> members = hcm.search(Entity.MEMBER, tenantId, "individualClientReferenceId", refs);
            Map<String, ObjectNode> memberByChild = byField(members, "individualClientReferenceId");
            Map<String, ObjectNode> households = byField(hcm.search(Entity.HOUSEHOLD, tenantId, "clientReferenceId",
                    members.stream().map(m -> m.path("householdClientReferenceId").asText()).distinct().toList()),
                    "clientReferenceId");
            Map<String, String> paths = new HashMap<>();
            for (Pending item : work) {
                ObjectNode person = personByRef.get(item.childRef());
                ObjectNode member = memberByChild.get(item.childRef());
                ObjectNode household = member == null ? null
                        : households.get(member.path("householdClientReferenceId").asText());
                List<ObjectNode> childEnrolments = enrolments.getOrDefault(item.childRef(), List.of());
                if (person == null || household == null || childEnrolments.isEmpty()) {
                    // The phone sends the parts one after the other, so a part can still be on its way.
                    if (item.attempts() >= MAX_ATTEMPTS) {
                        log.info("Child {} is not complete in HCM after {} tries and is not compared", item.childRef(), item.attempts());
                        matches.removePending(item);
                    }
                    continue;
                }
                for (ObjectNode enrolment : childEnrolments) {
                    String projectId = enrolment.path("projectId").asText();
                    String path = paths.computeIfAbsent(projectId, id -> matches.knownProjectPath(tenantId, id)
                            .orElseGet(() -> hcm.projectPath(tenantId, id)));
                    compare(tenantId, person, member, household, enrolment, path);
                }
                matches.removePending(item);
            }
        } catch (HcmException e) {
            log.warn("Compare waits, {} children: {}", work.size(), e.getMessage());
        }
    }

    private void compare(String tenantId, ObjectNode person, ObjectNode member, ObjectNode household,
                         ObjectNode enrolment, String projectPath) {
        String name = Stream.of("givenName", "familyName").map(part -> person.path("name").path(part))
                .filter(JsonNode::isTextual).map(JsonNode::asText).collect(Collectors.joining(" "));
        if (name.contains("*")) {
            throw new HcmException("the names are masked, the service user needs a role that can read them");
        }
        Child child = new Child(tenantId, person.path("clientReferenceId").asText(), enrolment.path("projectId").asText(),
                projectPath, enrolment.path("clientReferenceId").asText(), household.path("clientReferenceId").asText(),
                household.path("address").path("locality").path("code").asText(""), NameCleaner.clean(name),
                NameCleaner.key(name), birthDate(person.path("dateOfBirth")), person.path("gender").asText(null),
                enrolment.path("dateOfRegistration").asLong(enrolment.path("auditDetails").path("createdTime").asLong()),
                Marker.get(member) != null || Marker.get(enrolment) != null);
        matches.save(child);
        boolean tooOld = child.birthDate() != null
                && child.birthDate().isBefore(LocalDate.now().minusYears(properties.detect().maxAgeYears()));
        if (child.dormant() || tooOld) {
            return;
        }
        for (Match match : matches.findMatches(child, properties.detect().birthDateWindowDays(), properties.detect().minNameScore())) {
            boolean childIsFirst = child.registeredAt() < match.registeredAt()
                    || child.registeredAt() == match.registeredAt() && child.childRef().compareTo(match.childRef()) < 0;
            links.propose(child, childIsFirst ? child.childRef() : match.childRef(),
                    childIsFirst ? match.childRef() : child.childRef(), match.score());
        }
    }

    /** HCM sends the birth date as dd/MM/yyyy. */
    private static LocalDate birthDate(JsonNode value) {
        if (value.isNumber()) {
            return Instant.ofEpochMilli(value.asLong()).atZone(ZoneOffset.UTC).toLocalDate();
        }
        try {
            return value.isTextual() ? LocalDate.parse(value.asText(), HCM_DATE) : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Map<String, ObjectNode> byField(List<ObjectNode> records, String field) {
        return records.stream().collect(Collectors.toMap(r -> r.path(field).asText(), Function.identity(), (a, b) -> a));
    }
}
