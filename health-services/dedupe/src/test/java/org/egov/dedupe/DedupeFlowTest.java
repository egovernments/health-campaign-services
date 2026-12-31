package org.egov.dedupe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** The full flow with a real PostgreSQL and a fake HCM. See "Tests" in the README. */
@SpringBootTest(properties = {"dedupe.jobs-enabled=false", "spring.kafka.listener.auto-startup=false",
        "dedupe.detect.delay-seconds=0", "dedupe.merge.verify-seconds=60"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "DEDUPE_TEST_DB_URL", matches = ".+")
@Timeout(30)
class DedupeFlowTest {
    private static final FakeHcm HCM;

    static {
        try {
            HCM = new FakeHcm();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DEDUPE_TEST_DB_URL"));
        for (String host : List.of("individual", "household", "project", "referral")) {
            registry.add("dedupe.host." + host, HCM::url);
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired HcmEventListener events;
    @Autowired DetectJob detect;
    @Autowired MergeJob merge;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE pending_check, matching_record, link, decision, merge_log, reviewer_area CASCADE");
        HCM.saved.clear();
        HCM.waiting.clear();
        HCM.down = false;
        HCM.updates = 0;
        HCM.put(Entity.STAFF, "s1", Map.of("staffId", "reviewer", "projectId", "state"));
        HCM.child("a", "Amina", "Testwood", "01/02/2024", 100);
        HCM.child("b", "Aminna", "Testwod", "01/03/2024", 200);
        HCM.dose("t1", "a", 1, 1);
        HCM.dose("t2", "b", 1, 2);
        HCM.put(Entity.SIDE_EFFECT, "se", Map.of("taskClientReferenceId", "t2", "projectBeneficiaryId", "id-b-b",
                "projectBeneficiaryClientReferenceId", "b-b"));
        HCM.put(Entity.REFERRAL, "r", Map.of("projectBeneficiaryId", "id-b-b", "projectBeneficiaryClientReferenceId", "b-b"));
    }

    @Test
    void nameRuleGivesTheSharedResults() throws Exception {
        try (BufferedReader cases = new BufferedReader(new InputStreamReader(
                getClass().getResourceAsStream("/name-rule-cases.csv"), StandardCharsets.UTF_8))) {
            List<String> rows = cases.lines().skip(1).toList();
            assertThat(rows).hasSizeGreaterThan(10);
            for (String row : rows) {
                String[] c = row.split(",");
                for (int swap = 0; swap < 2; swap++) {
                    Double score = jdbc.queryForObject("SELECT name_score(?, ?)", Double.class,
                            NameCleaner.key(c[swap]), NameCleaner.key(c[1 - swap]));
                    assertThat(score).as(row).isEqualTo(Double.parseDouble(c[2]));
                }
            }
        }
    }

    @Test
    void approvedLinkMovesTheRecordsAndUndoPutsThemBack() throws Exception {
        String id = proposed();
        assertThat(HCM.updates).as("a proposal writes nothing").isZero();
        assertThat(decide(id, "APPROVE").getStatus()).isEqualTo(202);
        runMerge();

        assertThat(status(id)).isEqualTo("MERGED");
        for (Entity entity : List.of(Entity.TASK, Entity.SIDE_EFFECT, Entity.REFERRAL)) {
            JsonNode record = HCM.get(entity, Map.of(Entity.TASK, "t2", Entity.SIDE_EFFECT, "se", Entity.REFERRAL, "r").get(entity));
            assertThat(record.path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-a");
            assertThat(record.path("projectBeneficiaryId").asText()).isEqualTo("id-b-a");
            assertThat(record.path("fieldUnknownToDedupe").asText()).isEqualTo("stays");
        }
        assertThat(Marker.get(HCM.get(Entity.MEMBER, "m-b"))).isEqualTo("a");
        assertThat(Marker.get(HCM.get(Entity.BENEFICIARY, "b-b"))).isEqualTo("a");
        assertThat(HCM.get(Entity.BENEFICIARY, "b-b").toString()).contains("\"own\"");
        assertThat(HCM.get(Entity.INDIVIDUAL, "b").path("rowVersion").asInt()).as("the person is not written").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT double_dose FROM link", Boolean.class)).isFalse();

        assertThat(decide(id, "UNDO").getStatus()).isEqualTo(202);
        runMerge();
        assertThat(status(id)).isEqualTo("UNDONE");
        assertThat(HCM.get(Entity.TASK, "t2").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-b");
        assertThat(HCM.get(Entity.SIDE_EFFECT, "se").path("projectBeneficiaryId").asText()).isEqualTo("id-b-b");
        assertThat(HCM.get(Entity.TASK, "t1").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-a");
        assertThat(Marker.get(HCM.get(Entity.MEMBER, "m-b"))).isNull();
        assertThat(Marker.get(HCM.get(Entity.BENEFICIARY, "b-b"))).isNull();
        assertThat(jdbc.queryForList("SELECT action FROM decision ORDER BY id", String.class)).containsExactly("APPROVE", "UNDO");
    }

    @Test
    void lostUpdatesAreSentAgain() throws Exception {
        String id = proposed();
        decide(id, "APPROVE");
        merge.run();
        HCM.loseUpdates();
        assertThat(status(id)).isEqualTo("MERGING");
        runMerge();
        assertThat(status(id)).isEqualTo("MERGED");
        assertThat(HCM.get(Entity.TASK, "t2").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-a");
    }

    @Test
    void lateDoseMovesAndASecondEqualDoseIsReported() throws Exception {
        String id = proposed();
        decide(id, "APPROVE");
        runMerge();
        HCM.dose("late", "b", 1, 1);
        events.onAttached("[" + HCM.get(Entity.TASK, "late") + "]");
        runMerge();
        assertThat(HCM.get(Entity.TASK, "late").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-a");
        assertThat(jdbc.queryForObject("SELECT double_dose FROM link", Boolean.class)).isTrue();
    }

    @Test
    void equalDoseOfTheKeptChildAfterTheMergeIsReported() throws Exception {
        String id = proposed();
        decide(id, "APPROVE");
        runMerge();
        assertThat(doubleDose()).isFalse();
        int updates = HCM.updates;

        HCM.dose("late", "a", 1, 2);
        events.onAttached("[" + HCM.get(Entity.TASK, "late") + "]");
        HCM.down = true;
        runRecheck();
        assertThat(doubleDose()).as("HCM did not answer").isFalse();
        HCM.down = false;
        runRecheck();
        assertThat(doubleDose()).isTrue();
        assertThat(status(id)).isEqualTo("MERGED");
        assertThat(HCM.updates).as("a check writes nothing").isEqualTo(updates);
        assertThat(jdbc.queryForObject("SELECT recheck_at IS NULL FROM link", Boolean.class)).isTrue();
    }

    @Test
    void personWhoJoinsTheHouseholdLaterDoesNotStopALateDose() throws Exception {
        String id = proposed();
        decide(id, "APPROVE");
        runMerge();
        HCM.put(Entity.MEMBER, "m-x", Map.of("individualClientReferenceId", "x", "householdClientReferenceId", "h-b",
                "isHeadOfHousehold", false));
        HCM.dose("late", "b", 2, 1);
        events.onAttached("[" + HCM.get(Entity.TASK, "late") + "]");
        runMerge();
        assertThat(status(id)).isEqualTo("MERGED");
        assertThat(HCM.get(Entity.TASK, "late").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-a");
    }

    @Test
    void manyLinksAreDecidedTogetherAndEachHasAResult() throws Exception {
        HCM.child("c", "Amina", "Testwood", "01/02/2024", 50);
        for (String ref : List.of("a", "b", "c")) {
            events.onIndividual("[" + HCM.get(Entity.INDIVIDUAL, ref) + "]");
        }
        detect.run();
        JsonNode found = search("reviewer");
        assertThat(found.path("TotalCount").asInt()).isEqualTo(3);
        String unknown = "00000000-0000-0000-0000-000000000000";
        List<String> ids = new java.util.ArrayList<>(found.path("Links").findValuesAsText("id"));
        ids.add(unknown);
        MockHttpServletResponse answer = call("_decide", "reviewer", "DEDUPE_REVIEWER", Map.of("linkIds", ids, "action", "APPROVE"));
        assertThat(answer.getStatus()).isEqualTo(202);
        JsonNode results = mapper.readTree(answer.getContentAsString()).path("Results");
        assertThat(results).hasSize(4);
        assertThat(results.findValuesAsText("status")).as("one child has two possible targets").containsExactly("MERGING", "MERGING");
        assertThat(results.findValuesAsText("code")).containsExactlyInAnyOrder("ALREADY_MERGED", "NO_LINK");
        assertThat(call("_decide", "reviewer", "DEDUPE_REVIEWER",
                Map.of("linkIds", List.of(), "action", "APPROVE")).getStatus()).isEqualTo(400);
        assertThat(call("_decide", "reviewer", "DEDUPE_REVIEWER",
                Map.of("linkId", unknown, "linkIds", ids, "action", "APPROVE")).getStatus()).isEqualTo(400);
    }

    @Test
    void oldDataFromAPhoneIsMergedAgain() throws Exception {
        String id = proposed();
        decide(id, "APPROVE");
        runMerge();
        HCM.dose("t2", "b", 1, 2);
        Marker.set(HCM.get(Entity.BENEFICIARY, "b-b"), "ProjectBeneficiary", null);
        events.onEnrolment("[" + HCM.get(Entity.BENEFICIARY, "b-b") + "]");
        runMerge();
        assertThat(status(id)).isEqualTo("MERGED");
        assertThat(HCM.get(Entity.TASK, "t2").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-a");
        assertThat(Marker.get(HCM.get(Entity.BENEFICIARY, "b-b"))).isEqualTo("a");
    }

    @Test
    void chainEndsAtTheFirstRecordAndIsUndoneFromTheEnd() throws Exception {
        HCM.child("c", "Amina", "Testwood", "01/02/2024", 50);
        for (String ref : List.of("a", "b", "c")) {
            events.onIndividual("[" + HCM.get(Entity.INDIVIDUAL, ref) + "]");
        }
        detect.run();
        String ab = jdbc.queryForObject("SELECT id::text FROM link WHERE keep_ref = 'a' AND duplicate_ref = 'b'", String.class);
        String ca = jdbc.queryForObject("SELECT id::text FROM link WHERE keep_ref = 'c' AND duplicate_ref = 'a'", String.class);
        String cb = jdbc.queryForObject("SELECT id::text FROM link WHERE keep_ref = 'c' AND duplicate_ref = 'b'", String.class);
        decide(ab, "APPROVE");
        runMerge();
        assertThat(decide(cb, "APPROVE").getStatus()).as("b has a target already").isEqualTo(409);
        decide(ca, "APPROVE");
        runMerge();
        for (String dose : List.of("t1", "t2")) {
            assertThat(HCM.get(Entity.TASK, dose).path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-c");
        }
        assertThat(decide(ab, "UNDO").getStatus()).isEqualTo(409);
        decide(ca, "UNDO");
        runMerge();
        decide(ab, "UNDO");
        runMerge();
        assertThat(HCM.get(Entity.TASK, "t1").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-a");
        assertThat(HCM.get(Entity.TASK, "t2").path("projectBeneficiaryClientReferenceId").asText()).isEqualTo("b-b");
    }

    @Test
    void headOfAHouseholdWithOthersIsNotMerged() throws Exception {
        HCM.put(Entity.MEMBER, "m-x", Map.of("individualClientReferenceId", "x", "householdClientReferenceId", "h-b",
                "isHeadOfHousehold", false));
        String id = proposed();
        decide(id, "APPROVE");
        runMerge();
        assertThat(status(id)).isEqualTo("BLOCKED");
        assertThat(HCM.updates).isZero();
    }

    @Test
    void hcmDownKeepsTheWorkAndTheReviewShowsTheMatchingTable() throws Exception {
        String id = proposed();
        assertThat(search("reviewer").path("Links").path(0).path("keep").path("name").asText()).isEqualTo("Amina Testwood");
        assertThat(search("reviewer").path("Links").path(0).path("duplicate").path("doses").path(0).path("dose").asText()).isEqualTo("02");
        HCM.down = true;
        JsonNode link = search("reviewer").path("Links").path(0);
        assertThat(link.path("keep").path("source").asText()).isEqualTo("MATCHING_TABLE");
        assertThat(link.path("keep").path("name").asText()).isEqualTo("amina testwood");
        jdbc.update("UPDATE link SET status = 'MERGING', next_try_at = now()");
        merge.run();
        assertThat(status(id)).isEqualTo("MERGING");
        assertThat(jdbc.queryForObject("SELECT reason FROM link", String.class)).contains("503");
        HCM.down = false;
        runMerge();
        assertThat(status(id)).isEqualTo("MERGED");
    }

    @Test
    void otherAreaOrRoleSeesNothing() throws Exception {
        String id = proposed();
        HCM.put(Entity.STAFF, "s2", Map.of("staffId", "other", "projectId", "other-state"));
        assertThat(search("other").path("Links")).isEmpty();
        assertThat(call("_decide", "other", "DEDUPE_REVIEWER", Map.of("linkId", id, "action", "APPROVE")).getStatus()).isEqualTo(404);
        assertThat(call("_decide", "reviewer", "DISTRIBUTOR", Map.of("linkId", id, "action", "APPROVE")).getStatus()).isEqualTo(403);
        assertThat(call("_search", "nobody", "DEDUPE_REVIEWER", Map.of()).getStatus()).isEqualTo(403);
        assertThat(status(id)).isEqualTo("PROPOSED");
    }

    @Test
    void rejectedPairAndDifferentChildrenAreNotProposed() throws Exception {
        String id = proposed();
        decide(id, "REJECT");
        HCM.child("d", "Bola", "Othername", "01/02/2024", 300);
        events.onIndividual("[" + HCM.get(Entity.INDIVIDUAL, "b") + "," + HCM.get(Entity.INDIVIDUAL, "d") + "]");
        detect.run();
        assertThat(jdbc.queryForList("SELECT status FROM link", String.class)).containsExactly("REJECTED");
    }

    private String proposed() {
        events.onEnrolment("[" + HCM.get(Entity.BENEFICIARY, "b-a") + "," + HCM.get(Entity.BENEFICIARY, "b-b") + "]");
        detect.run();
        assertThat(jdbc.queryForList("SELECT keep_ref || duplicate_ref FROM link", String.class)).containsExactly("ab");
        return jdbc.queryForObject("SELECT id::text FROM link", String.class);
    }

    private void runMerge() {
        for (int i = 0; i < 6; i++) {
            jdbc.update("UPDATE link SET next_try_at = now() WHERE next_try_at IS NOT NULL");
            merge.run();
            HCM.saveUpdates();
        }
    }

    private void runRecheck() {
        jdbc.update("UPDATE link SET recheck_at = now() WHERE recheck_at IS NOT NULL");
        merge.run();
    }

    private boolean doubleDose() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT double_dose FROM link", Boolean.class));
    }

    private String status(String id) {
        return jdbc.queryForObject("SELECT status FROM link WHERE id::text = ?", String.class, id);
    }

    private MockHttpServletResponse decide(String id, String action) throws Exception {
        return call("_decide", "reviewer", "DEDUPE_REVIEWER", Map.of("linkId", id, "action", action));
    }

    private JsonNode search(String user) throws Exception {
        return mapper.readTree(call("_search", user, "DEDUPE_REVIEWER", Map.of()).getContentAsString(StandardCharsets.UTF_8));
    }

    private MockHttpServletResponse call(String path, String user, String role, Map<String, Object> body) throws Exception {
        var request = mapper.createObjectNode();
        request.setAll((com.fasterxml.jackson.databind.node.ObjectNode) mapper.valueToTree(body));
        request.putObject("RequestInfo").putObject("userInfo").put("uuid", user).put("tenantId", FakeHcm.TENANT)
                .putArray("roles").addObject().put("code", role);
        return mvc.perform(post("/v1/link/" + path).contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andReturn().getResponse();
    }
}
