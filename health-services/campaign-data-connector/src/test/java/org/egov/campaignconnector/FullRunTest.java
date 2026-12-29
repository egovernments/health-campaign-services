package org.egov.campaignconnector;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.source.IndicatorReader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/** The whole service through its API, against a real ClickHouse and Postgres. Run it with src/test/docker/test.sh. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "TEST_CLICKHOUSE_URL", matches = ".+")
class FullRunTest {

    private static final Map<String, String> CYCLE_1 = Map.of(
            "DataElem001|202606|OrgUnitTn01", "3", "DataElem2c1|202606|OrgUnitTn01", "2",
            "DataElem003|202606|OrgUnitTn01", "7", "DataElem004|202606|OrgUnitTn01", "2",
            "DataElem001|202606|OrgUnitTn02", "1", "DataElem2c1|202606|OrgUnitTn02", "1",
            "DataElem003|202606|OrgUnitTn02", "0", "DataElem004|202606|OrgUnitTn02", "0");
    private static final Map<String, String> CYCLE_2 = Map.of(
            "DataElem001|202607|OrgUnitTn01", "1", "DataElem002|202607|OrgUnitTn01", "1",
            "DataElem003|202607|OrgUnitTn01", "64", "DataElem004|202607|OrgUnitTn01", "3");

    private static PretendDhis2 dhis2;
    private static PretendRest rest;

    @LocalServerPort
    int port;
    @Autowired
    JdbcClient db;
    @Autowired
    IndicatorReader reader;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) throws IOException {
        dhis2 = new PretendDhis2();
        rest = new PretendRest();
        String clickHouse = System.getenv("TEST_CLICKHOUSE_URL");
        registry.add("connector.clickhouse.url", () -> clickHouse);
        registry.add("connector.clickhouse.username", () -> "reader");
        registry.add("connector.clickhouse.password", () -> "reader");
        registry.add("connector.config-dir", ProfileLoaderTest.CONFIG::toString);
        registry.add("connector.send.max-retries", () -> 1);
        registry.add("connector.send.retry-backoff", () -> "1ms");
        registry.add("spring.datasource.url", () -> System.getenv("TEST_POSTGRES_URL"));
        registry.add("spring.datasource.password", () -> "test");
        registry.add("TEST_DHIS2_URL", dhis2::url);
        registry.add("TEST_REST_URL", rest::url);
        registry.add("TEST_REST_TOKEN", () -> "secret");
        registry.add("TEST_DHIS2_USERNAME", () -> "u");
        registry.add("TEST_DHIS2_PASSWORD", () -> "p");
    }

    @BeforeAll
    static void data() throws IOException {
        RestClient admin = RestClient.builder().baseUrl(System.getenv("TEST_CLICKHOUSE_URL"))
                .defaultHeader("X-ClickHouse-User", "test").defaultHeader("X-ClickHouse-Key", "test").build();
        String sql = Files.readString(Path.of("src/test/resources/db/clickhouse.sql")).replaceAll("(?m)^--.*$", "")
                // the strictest read-only user there is: it can't even change a setting
                + "CREATE USER IF NOT EXISTS reader IDENTIFIED BY 'reader' SETTINGS readonly = 1; GRANT SELECT ON default.* TO reader;";
        for (String statement : sql.split(";\\s*(\n|$|(?=GRANT))")) {
            if (!statement.isBlank()) admin.post().uri("/").body(statement).retrieve().toBodilessEntity();
        }
    }

    @BeforeEach
    void empty() throws IOException {
        dhis2.reset();
        rest.reset();
        try (var files = Files.list(Path.of("src/main/resources/db/migration/main"))) {
            db.sql("DROP TABLE IF EXISTS eg_campaign_sync_run, eg_campaign_sync_run_chunk, eg_campaign_sync_run_value, eg_campaign_sync_run_issue, eg_campaign_sync_paused").update();
            for (Path file : files.sorted().toList()) db.sql(Files.readString(file)).update();
        }
        db.sql("TRUNCATE eg_campaign_sync_run, eg_campaign_sync_run_chunk, eg_campaign_sync_run_value, eg_campaign_sync_run_issue, eg_campaign_sync_paused").update();
    }

    @Test
    void previewCountsAndSendsNothing() {
        JsonNode run = run("one", "PREVIEW");
        assertThat(run.path("status").asString()).isEqualTo("COMPLETED_WITH_ISSUES");
        assertThat(run.path("summary").path("valuesToSend").asInt()).isEqualTo(12);
        assertThat(texts(call("one", HttpMethod.GET, "/runs/" + id(run) + "/issues", null), "reason"))
                .containsExactlyInAnyOrder("NO_BOUNDARY", "NO_BOUNDARY_CODE", "NO_BOUNDARY_CODE", "NO_BOUNDARY_CODE", "NO_BOUNDARY_CODE");
        db.sql("UPDATE eg_campaign_sync_run_value SET value = 90").update();
        assertThat(call("one", HttpMethod.GET, "/runs/" + id(run) + "/values?limit=1", null).toString()).contains("\"value\":90}");
        assertThat(dhis2.posts).isEmpty();
    }

    @Test
    void sendingTwiceChangesNothingAndUndoRemovesIt() {
        JsonNode first = run("one", "LIVE");
        assertThat(dhis2.stored).containsAllEntriesOf(CYCLE_1).containsAllEntriesOf(CYCLE_2).hasSize(12);
        assertThat(first.path("summary").path("comparison").path("matched").asInt()).isEqualTo(12);
        assertThat(dhis2.posts).containsExactly("test", "test", "test", "send", "send", "send");

        Map<String, String> before = Map.copyOf(dhis2.stored);
        JsonNode second = run("one", "LIVE");
        assertThat(second.path("summary").path("comparison").path("matched").asInt()).isEqualTo(12);
        assertThat(dhis2.stored).isEqualTo(before);

        assertThat(call("one", HttpMethod.POST, "/runs/" + id(first) + "/undo", null).toString()).contains("newer live run");
        call("one", HttpMethod.POST, "/runs/" + id(second) + "/undo", null);
        assertThat(finished("one", id(second)).path("status").asString()).isEqualTo("UNDONE");
        assertThat(dhis2.stored).isEmpty();
    }

    @Test
    void oneCycleKeepsTheRunningTotalOfTheEarlierOnes() {
        call("one", HttpMethod.POST, "/runs", Map.of("profileId", "one", "mode", "LIVE", "buckets", List.of("2")));
        finished("one", id(call("one", HttpMethod.GET, "/runs", null).path(0)));
        assertThat(dhis2.stored).isEqualTo(CYCLE_2);
    }

    @Test
    void retrySendsOnlyWhatDidNotGoThrough() {
        dhis2.failFromLivePost = 2;
        JsonNode run = run("one", "LIVE");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(dhis2.stored).hasSize(5);

        dhis2.failFromLivePost = Integer.MAX_VALUE;
        dhis2.posts.clear();
        call("one", HttpMethod.POST, "/runs/" + id(run) + "/retry", null);
        assertThat(finished("one", id(run)).path("status").asString()).isIn("COMPLETED", "COMPLETED_WITH_ISSUES");
        assertThat(dhis2.posts).containsExactly("send", "send");
        assertThat(dhis2.stored).hasSize(12);
    }

    @Test
    void aWrongLoginStopsAtOnce() {
        dhis2.failFromLivePost = 1;
        dhis2.failWith = 403;
        JsonNode run = run("one", "LIVE");
        assertThat(run.path("error").asString()).contains("no right");
        assertThat(dhis2.posts).containsExactly("test", "test", "test", "send");
    }

    @Test
    void whatDhis2RejectsInTheTestSendIsNeverSent() {
        dhis2.rejectedOrgUnit = "OrgUnitTn02";
        JsonNode run = run("one", "LIVE");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("summary").path("testSend").path("conflicts").asInt()).isEqualTo(4);
        assertThat(dhis2.stored).isEmpty();
        assertThat(dhis2.posts).doesNotContain("send");
    }

    @Test
    void retryDoesNotGetPastTheChecks() {
        dhis2.rejectedOrgUnit = "OrgUnitTn02";
        JsonNode stopped = run("one", "LIVE");
        assertThat(call("one", HttpMethod.POST, "/runs/" + id(stopped) + "/retry", null).toString()).contains("NOT_ALLOWED", "before anything was sent");

        dhis2.reset();
        dhis2.failFromLivePost = 2;
        JsonNode failed = run("one", "LIVE");
        call("one", HttpMethod.POST, "/profiles/one/pause", Map.of("pausedBy", "tester"));
        assertThat(call("one", HttpMethod.POST, "/runs/" + id(failed) + "/retry", null).toString()).contains("NOT_ALLOWED", "paused");
        assertThat(dhis2.stored).hasSize(5);
    }

    @Test
    void undoThatIsRefusedIsNotCalledUndone() {
        JsonNode run = run("one", "LIVE");
        dhis2.refusesDeletes = true;
        call("one", HttpMethod.POST, "/runs/" + id(run) + "/undo", null);
        JsonNode undo = finished("one", id(run));
        assertThat(undo.path("status").asString()).isEqualTo("UNDO_FAILED");
        assertThat(undo.path("error").asString()).contains("refused to delete");
        assertThat(dhis2.stored).hasSize(12);

        dhis2.refusesDeletes = false;
        call("one", HttpMethod.POST, "/runs/" + id(run) + "/undo", null);
        assertThat(finished("one", id(run)).path("status").asString()).isEqualTo("UNDONE");
        assertThat(dhis2.stored).isEmpty();
        // the schedule must not send it all again
        assertThat(call("one", HttpMethod.POST, "/runs/due", null)).isEmpty();
        assertThat(dhis2.stored).isEmpty();
    }

    @Test
    void badFacilitiesAreLeftOutAndTheRestIsSentAndCanBeUndone() {
        dhis2.rejectedOrgUnit = "OrgUnitTn02";
        JsonNode run = call("one", HttpMethod.POST, "/runs", Map.of("profileId", "four", "mode", "LIVE"));
        run = finished("one", id(run));
        assertThat(run.path("status").asString()).as(run.toString()).isEqualTo("COMPLETED_WITH_ISSUES");
        // T1 breaks a rule in cycle 1, and DHIS2 doesn't know T2
        assertThat(run.path("summary").path("blockedByRules").asInt()).isPositive();
        assertThat(dhis2.stored).isNotEmpty().allSatisfy((place, value) -> assertThat(place).endsWith("|202607|OrgUnitTn01"));

        call("one", HttpMethod.POST, "/runs/" + id(run) + "/undo", null);
        assertThat(finished("one", id(run)).path("status").asString()).isEqualTo("UNDONE");
        assertThat(dhis2.stored).isEmpty();
    }

    @Test
    void undoNeverGoesToAnotherSystemThanTheSend() {
        JsonNode run = run("one", "LIVE");
        assertThat(run.path("target").asString()).isEqualTo("DHIS2 " + dhis2.url());
        db.sql("UPDATE eg_campaign_sync_run SET target = 'DHIS2 http://elsewhere'").update();
        assertThat(call("one", HttpMethod.POST, "/runs/" + id(run) + "/undo", null).toString()).contains("NOT_ALLOWED", "http://elsewhere");
        assertThat(dhis2.stored).hasSize(12);
    }

    @Test
    void aRefusalWithoutCountsIsAFailureAndCanBeRetried() {
        dhis2.failFromLivePost = 1;
        dhis2.failWith = 409;
        JsonNode run = run("one", "LIVE");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        dhis2.failFromLivePost = Integer.MAX_VALUE;
        call("one", HttpMethod.POST, "/runs/" + id(run) + "/retry", null);
        finished("one", id(run));
        assertThat(dhis2.stored).hasSize(12);
    }

    @Test
    void aRunWhosePodDiedCanBeUndone() {
        JsonNode run = run("one", "LIVE");
        db.sql("UPDATE eg_campaign_sync_run SET status = 'RUNNING'").update();
        assertThat(call("one", HttpMethod.POST, "/runs/" + id(run) + "/undo", null).toString()).contains("still going on");
        db.sql("UPDATE eg_campaign_sync_run SET last_modified_time = ?").param(System.currentTimeMillis() - 3_600_000).update();
        call("one", HttpMethod.POST, "/runs/" + id(run) + "/undo", null);
        assertThat(finished("one", id(run)).path("status").asString()).isEqualTo("UNDONE");
        assertThat(dhis2.stored).isEmpty();
    }

    @Test
    void badInputGetsTheUsualErrorFormat() {
        assertThat(call("one", HttpMethod.POST, "/runs", request("LIFE")).toString()).contains("Errors", "BAD_REQUEST");
        assertThat(call("one", HttpMethod.GET, "/runs?limit=many", null).toString()).contains("Errors", "BAD_REQUEST");
        assertThat(call("one", HttpMethod.POST, "/profiles/one/pause", Map.of("pausedBy", "x".repeat(129))).toString())
                .contains("Errors", "at most 128");
        JsonNode run = run("one", "PREVIEW");
        assertThat(call("one", HttpMethod.GET, "/runs/" + id(run) + "/values?offset=-1", null)).hasSize(12);
    }

    @Test
    void anUnknownCycleIsNoticed() {
        JsonNode run = call("one", HttpMethod.POST, "/runs", Map.of("profileId", "one", "mode", "PREVIEW", "buckets", List.of("99")));
        finished("one", id(run));
        assertThat(texts(call("one", HttpMethod.GET, "/runs/" + id(run) + "/issues", null), "reason")).contains("NO_DATA");
    }

    @Test
    void onlyOneRunPerCampaignUnlessThePodDied() {
        String insert = "INSERT INTO eg_campaign_sync_run VALUES ('old', 'one', 'one', 'C1', 'X', 'LIVE', 'RUNNING', '', NULL, NULL, NULL, ?, ?)";
        long now = System.currentTimeMillis(), hourAgo = now - 3_600_000;
        db.sql(insert).params(now, now).update();
        assertThat(call("one", HttpMethod.POST, "/runs", request("PREVIEW")).toString()).contains("ALREADY_RUNNING");
        db.sql("UPDATE eg_campaign_sync_run SET last_modified_time = ?").param(hourAgo).update();
        run("one", "PREVIEW");
        assertThat(call("one", HttpMethod.GET, "/runs/old", null).path("status").asString()).isEqualTo("FAILED");
    }

    @Test
    void theScheduleSendsEveryCampaignOnceUnlessItIsPaused() {
        String pause = "/profiles/one/pause";
        call("one", HttpMethod.POST, pause, Map.of("pausedBy", "tester"));
        assertThat(call("one", HttpMethod.POST, "/runs/due", null)).isEmpty();
        assertThat(call("one", HttpMethod.POST, "/runs", request("LIVE")).toString()).contains("NOT_ALLOWED", "paused");
        run("one", "DRY_RUN");
        assertThat(dhis2.stored).isEmpty();

        call("one", HttpMethod.DELETE, pause, null);
        JsonNode started = call("one", HttpMethod.POST, "/runs/due", null);
        assertThat(texts(started, "mode")).containsExactly("LIVE");
        assertThat(started.path(0).path("buckets").toString()).isEqualTo("[\"1\",\"2\"]");
        finished("one", started.path(0).path("runId").asString());
        assertThat(dhis2.stored).hasSize(12);
        assertThat(call("one", HttpMethod.POST, "/runs/due", null)).isEmpty();
    }

    @Test
    void theCheckShowsThePeriodsOfTheCampaign() {
        assertThat(call("one", HttpMethod.GET, "/profiles/one/check", null).path("campaign").path("periods").toString())
                .isEqualTo("{\"1\":\"202606\",\"2\":\"202607\"}");
    }

    @Test
    void campaignsNeverOverwriteEachOther() {
        run("one", "LIVE");
        Map<String, String> before = Map.copyOf(dhis2.stored);

        // same system, town, month and indicator: refused, and seen already in the preview
        assertThat(finished("one", start("five", "PREVIEW")).path("summary").path("wouldOverwrite").toString()).isEqualTo("[\"C1\"]");
        String refused = start("five", "LIVE");
        assertThat(finished("one", refused).path("error").asString()).contains("Nothing was sent", "values of campaign C1");
        assertThat(dhis2.stored).isEqualTo(before);

        // with its own code for the campaign both are kept, and undoing one leaves the other
        String own = start("six", "LIVE");
        assertThat(finished("one", own).path("status").asString()).isEqualTo("COMPLETED");
        assertThat(dhis2.stored).containsAllEntriesOf(before).containsEntry("DataElem001|202606|OrgUnitTn01|CampaignC2x", "1").hasSize(13);
        call("one", HttpMethod.POST, "/runs/" + own + "/undo", null);
        assertThat(finished("one", own).path("status").asString()).isEqualTo("UNDONE");
        assertThat(dhis2.stored).isEqualTo(before);
    }

    @Test
    void anUndoneCampaignIsNotInTheWay() {
        JsonNode first = run("one", "LIVE");
        call("one", HttpMethod.POST, "/runs/" + id(first) + "/undo", null);
        finished("one", id(first));
        assertThat(finished("one", start("five", "LIVE")).path("status").asString()).isEqualTo("COMPLETED");
    }

    private String start(String profile, String mode) {
        return id(call("one", HttpMethod.POST, "/runs", Map.of("profileId", profile, "mode", mode)));
    }

    @Test
    void aSecondCampaignWorksWithConfigOnly() {
        assertThat(run("two", "LIVE").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(dhis2.stored).isEqualTo(Map.of(
                "DataElem001|2026W24|OrgUnitAr01", "2", "DataElem002|2026W24|OrgUnitAr01", "1", "DataElem003|2026W24|OrgUnitAr01", "5",
                "DataElem001|2026W25|OrgUnitAr01", "1", "DataElem002|2026W25|OrgUnitAr01", "1", "DataElem003|2026W25|OrgUnitAr01", "7"));
    }

    @Test
    void aSystemThatIsNotDhis2NeedsOnlyConfig() {
        assertThat(call("two", HttpMethod.GET, "/profiles/three/check", null).path("target").path("answer").asString()).isEqualTo("ok");
        rest.requests.clear();
        JsonNode run = three("LIVE");
        assertThat(run.path("status").asString()).as(run.toString()).isEqualTo("COMPLETED");
        assertThat(rest.requests).containsExactly("POST /reports/check?strict=true", "PUT /reports");
        String place = "SITE-1|North|%s|2026-01-01|2026-12-31|C1|HCM two";
        assertThat(rest.stored).isEqualTo(Map.of(place.formatted("DataElem001"), "3", place.formatted("DataElem002"), "2", place.formatted("DataElem003"), "12"));
        assertThat(dhis2.posts).isEmpty();
        assertThat(call("two", HttpMethod.GET, "/runs/" + id(run) + "/compare", null).toString()).contains("can't be read back");

        call("two", HttpMethod.POST, "/runs/" + id(run) + "/undo", null);
        assertThat(finished("two", id(run)).path("status").asString()).isEqualTo("UNDONE");
        assertThat(rest.stored).isEmpty();

        call("two", HttpMethod.DELETE, "/profiles/three/pause", null);
        rest.rejected = "DataElem002";
        run = three("LIVE");
        assertThat(run.path("error").asString()).contains("rejected values in the test send");
        assertThat(run.path("summary").path("testSend").path("examples").toString()).contains("unknown DataElem002");
        assertThat(rest.stored).isEmpty();
    }

    private JsonNode three(String mode) {
        JsonNode run = call("two", HttpMethod.POST, "/runs", Map.of("profileId", "three", "mode", mode));
        return finished("two", id(run));
    }

    @Test
    void oldDataIsNoticed() {
        assertThat(reader.read(withMaxAge(1), "C1").issues()).noneMatch(i -> i.reason().equals("OLD_DATA"));
        assertThat(reader.read(withMaxAge(0), "C1").issues()).anyMatch(i -> i.reason().equals("OLD_DATA") && i.detail().contains("limit is 0"));
    }

    private static Profile withMaxAge(int hours) {
        Profile p = ProfileLoaderTest.profile("one");
        return new Profile(p.id(), true, p.tenantId(), p.campaignNumber(), p.boundaryField(), p.timeZone(), p.time(), p.target(), p.schedule(),
                new Profile.Checks(true, true, hours), p.cycles(), p.sources(), p.fragments(), p.indicators(), p.rules(), p.boundaries(), p.codes());
    }

    @Test
    void tenantsDoNotSeeEachOther() {
        JsonNode run = run("one", "PREVIEW");
        assertThat(call("two", HttpMethod.GET, "/runs/" + id(run), null).toString()).contains("NOT_FOUND");
        assertThat(call("two", HttpMethod.POST, "/runs", request("PREVIEW")).toString()).contains("NOT_FOUND");
        assertThat(call("one", HttpMethod.GET, "/profiles/one/check", null).path("campaign").path("found").path("tenantId").asString()).isEqualTo("one");
    }

    private static Map<String, Object> request(String mode) {
        return Map.of("profileId", "one", "mode", mode);
    }

    private JsonNode run(String tenant, String mode) {
        JsonNode run = call(tenant, HttpMethod.POST, "/runs", Map.of("profileId", tenant, "mode", mode));
        assertThat(run.path("status").asString()).as(run.toString()).isEqualTo("RUNNING");
        return finished(tenant, id(run));
    }

    private JsonNode finished(String tenant, String id) {
        long limit = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < limit) {
            JsonNode run = call(tenant, HttpMethod.GET, "/runs/" + id, null);
            if (!run.path("status").asString().equals("RUNNING")) return run;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("run " + id + " did not end");
    }

    private static String id(JsonNode run) {
        return run.path("id").asString();
    }

    private static List<String> texts(JsonNode list, String field) {
        return StreamSupport.stream(list.spliterator(), false).map(n -> n.path(field).asString()).collect(Collectors.toList());
    }

    private JsonNode call(String tenant, HttpMethod method, String path, Object body) {
        RestClient.RequestBodySpec request = RestClient.create("http://localhost:" + port + "/campaign-data-connector/v1").method(method).uri(path)
                .header("X-Tenant-ID", tenant);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(body);
        return request.exchange((q, answer) -> answer.getHeaders().getContentLength() == 0 || answer.getStatusCode().value() == 204 ? null
                : new tools.jackson.databind.json.JsonMapper().readTree(answer.getBody().readAllBytes()));
    }
}
