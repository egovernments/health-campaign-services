package org.egov.dedupe;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.egov.dedupe.MatchRepository.Child;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class LinkRepository {
    enum Status { PROPOSED, REJECTED, MERGING, MERGED, UNDOING, UNDONE, BLOCKED }

    record Link(UUID id, String tenantId, String projectId, String projectPath, String keepRef, String duplicateRef,
                double score, Status status, String reason, boolean doubleDose, int attempts, OffsetDateTime createdAt,
                OffsetDateTime recheckAt) {
    }

    /** One record that a merge changed. The id and ref are those of the enrolment, or the marker value in the ref. */
    record Change(Entity entity, String recordRef, String oldId, String oldRef, String newId, String newRef) {
    }

    private static final RowMapper<Link> LINK = (rs, i) -> new Link(rs.getObject("id", UUID.class),
            rs.getString("tenant_id"), rs.getString("project_id"), rs.getString("project_path"),
            rs.getString("keep_ref"), rs.getString("duplicate_ref"), rs.getDouble("score"),
            Status.valueOf(rs.getString("status")), rs.getString("reason"), rs.getBoolean("double_dose"),
            rs.getInt("attempts"), rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("recheck_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    LinkRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void propose(Child child, String keepRef, String duplicateRef, double score) {
        jdbc.update("""
                INSERT INTO link (id, tenant_id, project_id, project_path, keep_ref, duplicate_ref, score, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PROPOSED') ON CONFLICT DO NOTHING""",
                UUID.randomUUID(), child.tenantId(), child.projectId(), child.projectPath(), keepRef, duplicateRef, score);
    }

    Optional<Link> find(UUID id) {
        return Optional.ofNullable(DataAccessUtils.singleResult(jdbc.query("SELECT * FROM link WHERE id = ?", LINK, id)));
    }

    /** Links in the projects of a reviewer, or below them. */
    List<Link> list(String tenantId, Status status, List<String> projectIds, int limit, int offset) {
        return jdbc.query("""
                SELECT * FROM link WHERE tenant_id = ? AND status = ?
                  AND string_to_array(project_path, '.') && string_to_array(?, ',')
                ORDER BY created_at, id LIMIT ? OFFSET ?""",
                LINK, tenantId, status.name(), String.join(",", projectIds), limit, offset);
    }

    long count(String tenantId, Status status, List<String> projectIds) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM link WHERE tenant_id = ? AND status = ?
                  AND string_to_array(project_path, '.') && string_to_array(?, ',')""",
                Long.class, tenantId, status.name(), String.join(",", projectIds));
    }

    /** Moves a link to the next status and stores who decided. False if the link is no longer in {@code from}. */
    @Transactional
    boolean decide(Link link, List<Status> from, Status to, String action, String userUuid, String note,
                   int delaySeconds) {
        int changed = jdbc.update("""
                UPDATE link SET status = ?, reason = NULL, attempts = 0, next_try_at = now() + make_interval(secs => ?), updated_at = now()
                WHERE id = ? AND status = ANY (string_to_array(?, ','))""",
                to.name(), delaySeconds, link.id(), String.join(",", from.stream().map(Enum::name).toList()));
        if (changed == 1) {
            jdbc.update("INSERT INTO decision (link_id, action, user_uuid, note) VALUES (?, ?, ?, ?)",
                    link.id(), action, userUuid, note);
        }
        return changed == 1;
    }

    /** True if another record was merged into this one, or this one into another. */
    boolean isMergedAway(Link link, String childRef) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM link WHERE tenant_id = ? AND project_id = ? AND duplicate_ref = ?
                    AND id <> ? AND status IN ('MERGING','MERGED','UNDOING'))""",
                Boolean.class, link.tenantId(), link.projectId(), childRef, link.id()));
    }

    /** The record at the end of the chain: with B merged into A and A merged into C, the root of B is C. */
    String root(Link link) {
        return jdbc.queryForObject("""
                WITH RECURSIVE chain (ref, depth) AS (
                    SELECT ?::varchar, 0
                    UNION ALL
                    SELECT l.keep_ref, c.depth + 1 FROM link l JOIN chain c ON l.duplicate_ref = c.ref
                    WHERE l.tenant_id = ? AND l.project_id = ? AND l.status IN ('MERGING','MERGED') AND c.depth < 20)
                SELECT ref FROM chain ORDER BY depth DESC LIMIT 1""",
                String.class, link.keepRef(), link.tenantId(), link.projectId());
    }

    void mergeAgain(String tenantId, String beneficiaryRef, int delaySeconds) {
        jdbc.update("""
                UPDATE link l SET status = 'MERGING', attempts = 0, next_try_at = now() + make_interval(secs => ?), updated_at = now()
                FROM matching_record m
                WHERE m.tenant_id = ? AND m.beneficiary_ref = ? AND l.tenant_id = m.tenant_id
                  AND l.project_id = m.project_id AND l.duplicate_ref = m.child_ref AND l.status = 'MERGED'""",
                delaySeconds, tenantId, beneficiaryRef);
    }

    /** The kept child has a new or changed dose. The merge is not affected, but there can be a double dose now. */
    void recheckDoses(String tenantId, String beneficiaryRef, int delaySeconds) {
        jdbc.update("""
                UPDATE link l SET recheck_at = now() + make_interval(secs => ?)
                FROM matching_record m
                WHERE m.tenant_id = ? AND m.beneficiary_ref = ? AND l.tenant_id = m.tenant_id
                  AND l.project_id = m.project_id AND l.keep_ref = m.child_ref AND l.status = 'MERGED'""",
                delaySeconds, tenantId, beneficiaryRef);
    }

    /** Takes one merged link with a due check. After a failure, the check is due again when the lease ends. */
    Optional<Link> takeRecheck() {
        return jdbc.query("""
                UPDATE link SET recheck_at = now() + interval '10 minutes'
                WHERE id = (SELECT id FROM link WHERE status = 'MERGED' AND recheck_at <= now()
                            ORDER BY recheck_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *""", LINK).stream().findFirst();
    }

    /** Keeps the time of a newer event that came during the check. */
    void finishRecheck(Link link, boolean doubleDose) {
        jdbc.update("""
                UPDATE link SET double_dose = ?, updated_at = CASE WHEN double_dose = ? THEN updated_at ELSE now() END,
                    recheck_at = CASE WHEN recheck_at = ? THEN NULL ELSE recheck_at END
                WHERE id = ? AND status = 'MERGED'""", doubleDose, doubleDose, link.recheckAt(), link.id());
    }

    /** Takes one due link. The lease lets a second instance take over if this one stops. */
    Optional<Link> takeWork() {
        return jdbc.query("""
                UPDATE link SET next_try_at = now() + interval '10 minutes', attempts = attempts + 1
                WHERE id = (SELECT id FROM link WHERE status IN ('MERGING','UNDOING') AND next_try_at <= now()
                            ORDER BY next_try_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *""", LINK).stream().findFirst();
    }

    void tryLater(Link link, String reason, long seconds) {
        jdbc.update("UPDATE link SET reason = ?, next_try_at = now() + make_interval(secs => ?), updated_at = now() WHERE id = ?",
                reason, seconds, link.id());
    }

    /** Only if no user changed the link during the run. */
    boolean finish(Link link, Status to, String reason, boolean doubleDose) {
        return jdbc.update("""
                UPDATE link SET status = ?, reason = ?, double_dose = ?, next_try_at = NULL, updated_at = now()
                WHERE id = ? AND status = ?""", to.name(), reason, doubleDose, link.id(), link.status().name()) == 1;
    }

    void logChange(Link link, Change c) {
        // The first entry holds the original value, so a repeated run does not replace it.
        jdbc.update("""
                INSERT INTO merge_log (link_id, entity, record_ref, old_id, old_ref, new_id, new_ref)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (link_id, entity, record_ref) DO UPDATE SET new_id = excluded.new_id, new_ref = excluded.new_ref""",
                link.id(), c.entity().name(), c.recordRef(), c.oldId(), c.oldRef(), c.newId(), c.newRef());
    }

    List<Change> changes(Link link) {
        return jdbc.query("SELECT * FROM merge_log WHERE link_id = ? ORDER BY id DESC",
                (rs, i) -> new Change(Entity.valueOf(rs.getString("entity")), rs.getString("record_ref"),
                        rs.getString("old_id"), rs.getString("old_ref"), rs.getString("new_id"), rs.getString("new_ref")),
                link.id());
    }

    void saveArea(String tenantId, String userUuid, List<String> projectIds) {
        jdbc.update("""
                INSERT INTO reviewer_area (tenant_id, user_uuid, project_ids) VALUES (?, ?, ?)
                ON CONFLICT (tenant_id, user_uuid) DO UPDATE SET project_ids = excluded.project_ids, read_at = now()""",
                tenantId, userUuid, String.join(",", projectIds));
    }

    Optional<List<String>> lastArea(String tenantId, String userUuid, int maxAgeHours) {
        return jdbc.queryForList("""
                SELECT project_ids FROM reviewer_area
                WHERE tenant_id = ? AND user_uuid = ? AND read_at > now() - make_interval(hours => ?)""",
                String.class, tenantId, userUuid, maxAgeHours).stream().map(ids -> List.of(ids.split(","))).findFirst();
    }
}
