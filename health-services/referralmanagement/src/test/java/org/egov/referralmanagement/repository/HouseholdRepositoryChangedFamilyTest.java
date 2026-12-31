package org.egov.referralmanagement.repository;

import org.egov.common.ds.Tuple;
import org.egov.common.models.household.Household;
import org.egov.common.utils.MultiStateInstanceUtil;
import org.egov.referralmanagement.repository.rowmapper.HouseholdRowMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Runs the query on a real PostgreSQL. Set DOWNSYNC_TEST_DB_URL to a throwaway database to run it. */
@EnabledIfEnvironmentVariable(named = "DOWNSYNC_TEST_DB_URL", matches = ".+")
@DisplayName("Changed-family downsync query")
class HouseholdRepositoryChangedFamilyTest {

    private static final long LAST_SYNC = 1000L;

    private JdbcTemplate jdbc;
    private HouseholdRepository repository;

    @BeforeEach
    void setUp() throws Exception {
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(System.getenv("DOWNSYNC_TEST_DB_URL"), "postgres", "postgres", true));
        jdbc.execute("DROP SCHEMA IF EXISTS downsynctest CASCADE; CREATE SCHEMA downsynctest; SET search_path TO downsynctest");
        String common = "id varchar(64), clientReferenceId varchar(64), tenantId varchar(64), isDeleted boolean DEFAULT false, lastModifiedTime bigint DEFAULT 10, ";
        jdbc.execute("CREATE TABLE address (id varchar(64), clientReferenceId varchar(64), tenantId varchar(64), doorNo text, latitude float, longitude float,"
                + " locationAccuracy float, type text, addressLine1 text, addressLine2 text, landmark text, city text, pinCode text, buildingName text, street text, localityCode text)");
        jdbc.execute("CREATE TABLE household (" + common + "numberOfMembers int, addressId varchar(64), householdType text DEFAULT 'FAMILY', additionalDetails jsonb,"
                + " createdBy text, lastModifiedBy text, createdTime bigint, rowVersion int, clientCreatedTime bigint, clientLastModifiedTime bigint, clientCreatedBy text, clientLastModifiedBy text)");
        jdbc.execute("CREATE TABLE household_member (" + common + "householdClientReferenceId varchar(64), individualClientReferenceId varchar(64))");
        jdbc.execute("CREATE TABLE individual (" + common + "x int)");
        jdbc.execute("CREATE TABLE project_beneficiary (" + common + "projectId varchar(64), beneficiaryClientReferenceId varchar(64))");
        jdbc.execute("CREATE TABLE project_task (" + common + "projectBeneficiaryClientReferenceId varchar(64))");
        jdbc.execute("CREATE TABLE side_effect (" + common + "taskClientReferenceId varchar(64))");
        jdbc.execute("CREATE TABLE referral (" + common + "projectBeneficiaryClientReferenceId varchar(64))");
        family("1", "AREA");
        family("2", "AREA");
        family("3", "OTHER");

        MultiStateInstanceUtil schemas = mock(MultiStateInstanceUtil.class);
        when(schemas.replaceSchemaPlaceholder(anyString(), anyString())).thenAnswer(call ->
                call.getArgument(0, String.class).replace(MultiStateInstanceUtil.SCHEMA_REPLACE_STRING, "downsynctest"));
        repository = new HouseholdRepository();
        ReflectionTestUtils.setField(repository, "namedParameterJdbcTemplate", new NamedParameterJdbcTemplate(jdbc));
        ReflectionTestUtils.setField(repository, "householdRowMapper", new HouseholdRowMapper());
        ReflectionTestUtils.setField(repository, "multiStateInstanceUtil", schemas);
    }

    private void family(String n, String locality) {
        jdbc.update("INSERT INTO address (id, tenantId, localityCode) VALUES (?, 't', ?)", "a" + n, locality);
        jdbc.update("INSERT INTO household (id, clientReferenceId, tenantId, addressId, createdTime) VALUES (?, ?, 't', ?, ?)", "idh" + n, "h" + n, "a" + n, Long.valueOf(n));
        jdbc.update("INSERT INTO household_member (clientReferenceId, householdClientReferenceId, individualClientReferenceId) VALUES (?, ?, ?)", "m" + n, "h" + n, "i" + n);
        jdbc.update("INSERT INTO individual (clientReferenceId) VALUES (?)", "i" + n);
        jdbc.update("INSERT INTO project_beneficiary (clientReferenceId, projectId, beneficiaryClientReferenceId) VALUES (?, 'p', ?)", "b" + n, "i" + n);
        jdbc.update("INSERT INTO project_task (clientReferenceId, projectBeneficiaryClientReferenceId) VALUES (?, ?)", "t" + n, "b" + n);
        jdbc.update("INSERT INTO side_effect (clientReferenceId, taskClientReferenceId) VALUES (?, ?)", "s" + n, "t" + n);
        jdbc.update("INSERT INTO referral (clientReferenceId, projectBeneficiaryClientReferenceId) VALUES (?, ?)", "r" + n, "b" + n);
    }

    private List<String> changed(String project, int limit, int offset, long total) throws Exception {
        Tuple<Long, List<Household>> found = repository.findWithChangedFamily("t", project, "AREA", LAST_SYNC, false, limit, offset);
        assertEquals(total, found.getX());
        return found.getY().stream().map(h -> h.getId() + "/" + h.getClientReferenceId() + "/" + h.getTenantId()).collect(Collectors.toList());
    }

    @Test
    void nothingChanged() throws Exception {
        assertEquals(List.of(), changed("p", 10, 0, 0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"household", "household_member", "individual", "project_beneficiary", "project_task", "side_effect", "referral"})
    void aChangeInOneTableFindsOnlyThatFamily(String table) throws Exception {
        jdbc.update("UPDATE " + table + " SET lastModifiedTime = 1000 WHERE clientReferenceId LIKE '%2'");
        assertEquals(List.of("idh2/h2/t"), changed("p", 10, 0, 1));
    }

    @Test
    void aHouseholdCanBeTheBeneficiary() throws Exception {
        jdbc.update("UPDATE project_beneficiary SET beneficiaryClientReferenceId = 'h1', lastModifiedTime = 2000 WHERE clientReferenceId = 'b1'");
        assertEquals(List.of("idh1/h1/t"), changed("p", 10, 0, 1));
        assertEquals(List.of(), changed("other-project", 10, 0, 0));
    }

    @Test
    void pagesDoNotOverlap() throws Exception {
        jdbc.update("UPDATE project_task SET lastModifiedTime = 1000");
        assertEquals(List.of("idh1/h1/t"), changed("p", 1, 0, 2));
        assertEquals(List.of("idh2/h2/t"), changed("p", 1, 1, 2));
    }

    @Test
    void deletedHouseholdOnlyOnRequest() throws Exception {
        jdbc.update("UPDATE household SET isDeleted = true, lastModifiedTime = 1000 WHERE clientReferenceId = 'h1'");
        assertEquals(List.of(), changed("p", 10, 0, 0));
        assertEquals(1L, repository.findWithChangedFamily("t", "p", "AREA", LAST_SYNC, true, 10, 0).getX());
    }
}
