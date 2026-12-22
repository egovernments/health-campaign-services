package org.egov.dedupe;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class MatchRepository {
    record Pending(String tenantId, String childRef, int attempts) {
    }

    record Child(String tenantId, String childRef, String projectId, String projectPath, String beneficiaryRef,
                 String householdRef, String locality, String nameClean, String nameKey, LocalDate birthDate,
                 String gender, long registeredAt, boolean dormant) {
    }

    record Match(String childRef, long registeredAt, double score) {
    }

    private static final RowMapper<Child> CHILD = (rs, i) -> new Child(rs.getString("tenant_id"),
            rs.getString("child_ref"), rs.getString("project_id"), rs.getString("project_path"),
            rs.getString("beneficiary_ref"), rs.getString("household_ref"), rs.getString("locality"),
            rs.getString("name_clean"), rs.getString("name_key"),
            Optional.ofNullable(rs.getDate("birth_date")).map(Date::toLocalDate).orElse(null),
            rs.getString("gender"), rs.getLong("registered_at"), rs.getBoolean("dormant"));

    private final JdbcTemplate jdbc;

    MatchRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void addPending(String tenantId, String childRef, int delaySeconds) {
        jdbc.update("""
                INSERT INTO pending_check (tenant_id, child_ref, due_at)
                VALUES (?, ?, now() + make_interval(secs => ?))
                ON CONFLICT (tenant_id, child_ref) DO UPDATE SET due_at = excluded.due_at, attempts = 0""",
                tenantId, childRef, delaySeconds);
    }

    /** Takes due work. The lease lets a second instance take over if this one stops. */
    List<Pending> takePending(int limit) {
        return jdbc.query("""
                UPDATE pending_check p SET due_at = now() + interval '5 minutes', attempts = p.attempts + 1
                FROM (SELECT tenant_id, child_ref FROM pending_check WHERE due_at <= now()
                      ORDER BY due_at LIMIT ? FOR UPDATE SKIP LOCKED) due
                WHERE p.tenant_id = due.tenant_id AND p.child_ref = due.child_ref
                RETURNING p.tenant_id, p.child_ref, p.attempts""",
                (rs, i) -> new Pending(rs.getString(1), rs.getString(2), rs.getInt(3)), limit);
    }

    void removePending(Pending done) {
        // A new event resets attempts, so work that came in during the check stays.
        jdbc.update("DELETE FROM pending_check WHERE tenant_id = ? AND child_ref = ? AND attempts = ?",
                done.tenantId(), done.childRef(), done.attempts());
    }

    void save(Child c) {
        jdbc.update("""
                INSERT INTO matching_record (tenant_id, child_ref, project_id, project_path, beneficiary_ref,
                    household_ref, locality, name_clean, name_key, birth_date, gender, registered_at, dormant)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, child_ref, project_id) DO UPDATE SET project_path = excluded.project_path,
                    beneficiary_ref = excluded.beneficiary_ref, household_ref = excluded.household_ref,
                    locality = excluded.locality, name_clean = excluded.name_clean, name_key = excluded.name_key,
                    birth_date = excluded.birth_date, gender = excluded.gender,
                    registered_at = excluded.registered_at, dormant = excluded.dormant""",
                c.tenantId(), c.childRef(), c.projectId(), c.projectPath(), c.beneficiaryRef(), c.householdRef(),
                c.locality(), c.nameClean(), c.nameKey(), c.birthDate(), c.gender(), c.registeredAt(), c.dormant());
    }

    void setDormant(String tenantId, String projectId, String childRef, boolean dormant) {
        jdbc.update("UPDATE matching_record SET dormant = ? WHERE tenant_id = ? AND project_id = ? AND child_ref = ?",
                dormant, tenantId, projectId, childRef);
    }

    Optional<Child> find(String tenantId, String projectId, String childRef) {
        return Optional.ofNullable(DataAccessUtils.singleResult(jdbc.query(
                "SELECT * FROM matching_record WHERE tenant_id = ? AND project_id = ? AND child_ref = ?",
                CHILD, tenantId, projectId, childRef)));
    }

    Optional<String> knownProjectPath(String tenantId, String projectId) {
        return jdbc.queryForList("SELECT project_path FROM matching_record WHERE tenant_id = ? AND project_id = ? LIMIT 1",
                String.class, tenantId, projectId).stream().findFirst();
    }

    /** Children of the same project and area, with the same sex, a near birth date and a similar name. */
    List<Match> findMatches(Child c, int birthDateWindowDays, double minScore) {
        if (c.birthDate() == null || c.nameKey().isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                SELECT child_ref, registered_at, score FROM (
                    SELECT child_ref, registered_at, name_score(name_key, ?) AS score FROM matching_record
                    WHERE tenant_id = ? AND project_id = ? AND locality = ? AND child_ref <> ?
                      AND birth_date BETWEEN ? AND ? AND gender IS NOT DISTINCT FROM ? AND NOT dormant
                    OFFSET 0) m
                WHERE score >= ? ORDER BY score DESC, registered_at""",
                (rs, i) -> new Match(rs.getString(1), rs.getLong(2), rs.getDouble(3)),
                c.nameKey(), c.tenantId(), c.projectId(), c.locality(), c.childRef(),
                c.birthDate().minusDays(birthDateWindowDays), c.birthDate().plusDays(birthDateWindowDays),
                c.gender(), minScore);
    }

    Map<String, Object> counts() {
        return jdbc.queryForMap("SELECT (SELECT count(*) FROM pending_check) AS pending, (SELECT count(*) FROM matching_record) AS children");
    }
}
