package org.egov.campaignconnector.run;

import org.egov.campaignconnector.config.ConnectorProperties;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Issue;
import org.egov.campaignconnector.run.Run.ChunkStatus;
import org.egov.campaignconnector.run.Run.Mode;
import org.egov.campaignconnector.run.Run.Status;
import org.egov.campaignconnector.destination.TargetValue;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The audit tables. A run is also the lock on its campaign: the database allows one RUNNING row per campaign. */
@Repository
public class RunStore {

    /** Another run of the campaign is going on. */
    public static class BusyException extends RuntimeException {
        BusyException() {
            super("a run of this campaign is already going on");
        }
    }

    private static final TypeReference<Map<String, Object>> PAYLOAD = new TypeReference<>() {};

    private final JdbcClient db;
    private final JdbcTemplate batch;
    private final JsonMapper json;
    private final ConnectorProperties props;

    public RunStore(JdbcClient db, JdbcTemplate batch, JsonMapper json, ConnectorProperties props) {
        this.db = db;
        this.batch = batch;
        this.json = json;
        this.props = props;
    }

    /** Saves a new RUNNING run, or throws {@link BusyException}. */
    public void start(Run run) {
        releaseDead(run);
        try {
            db.sql("""
                    INSERT INTO eg_campaign_sync_run (id, tenant_id, profile_id, campaign_number, target, mode, status, buckets, created_by, created_time, last_modified_time)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(run.id(), run.tenantId(), run.profileId(), run.campaignNumber(), run.target(), run.mode().name(), Status.RUNNING.name(),
                            String.join(",", run.buckets()), run.createdBy(), run.createdTime(), run.createdTime()).update();
        } catch (DuplicateKeyException e) {
            throw new BusyException();
        }
    }

    /** Takes the lock again for a run that has ended, to retry or undo it. */
    public void reopen(Run run) {
        releaseDead(run);
        try {
            int taken = db.sql("UPDATE eg_campaign_sync_run SET status = 'RUNNING', error = NULL, last_modified_time = ? WHERE id = ? AND status <> 'RUNNING'")
                    .params(now(), run.id()).update();
            if (taken == 0) throw new BusyException();
        } catch (DuplicateKeyException e) {
            throw new BusyException();
        }
    }

    /** Ends the runs of this campaign whose pod died. */
    public void releaseDead(Run run) {
        db.sql("""
                UPDATE eg_campaign_sync_run SET status = 'FAILED', error = 'The service stopped during this run', last_modified_time = ?
                WHERE tenant_id = ? AND profile_id = ? AND status = 'RUNNING' AND last_modified_time < ?""")
                .params(now(), run.tenantId(), run.profileId(), now() - props.runs().staleAfter().toMillis()).update();
    }

    /** Shows that these runs are still being worked on. */
    public void touch(Collection<String> runIds) {
        if (runIds.isEmpty()) return;
        db.sql("UPDATE eg_campaign_sync_run SET last_modified_time = :now WHERE id IN (:ids) AND status = 'RUNNING'")
                .param("now", now()).param("ids", runIds).update();
    }

    public void finish(String runId, Status status, Map<String, Object> summary, String error) {
        db.sql("UPDATE eg_campaign_sync_run SET status = ?, summary = COALESCE(summary, '{}'::jsonb) || ?::jsonb, error = ?, last_modified_time = ? WHERE id = ? AND status = 'RUNNING'")
                .params(status.name(), json.writeValueAsString(summary), error, now(), runId).update();
    }

    @Transactional
    public void savePlan(String runId, List<TargetValue> values, List<Issue> issues, int chunkSize) {
        List<Object[]> valueRows = new ArrayList<>(), chunkRows = new ArrayList<>(), issueRows = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            TargetValue v = values.get(i);
            if (i % chunkSize == 0) chunkRows.add(new Object[]{runId, i / chunkSize, ChunkStatus.PENDING.name(), now()});
            valueRows.add(new Object[]{runId, i, i / chunkSize, v.row().indicator(), v.row().boundary(), v.row().bucket(),
                    v.row().value(), v.place(), json.writeValueAsString(v.payload())});
        }
        for (int i = 0; i < issues.size(); i++) {
            Issue s = issues.get(i);
            issueRows.add(new Object[]{runId, i, s.severity().name(), s.reason(), s.indicator(), s.boundary(), s.bucket(), s.detail()});
        }
        batch.batchUpdate("INSERT INTO eg_campaign_sync_run_chunk (run_id, chunk_no, status, last_modified_time) VALUES (?, ?, ?, ?)", chunkRows);
        batch.batchUpdate("""
                INSERT INTO eg_campaign_sync_run_value (run_id, seq, chunk_no, indicator, boundary, bucket, value, place, payload)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)""", valueRows);
        batch.batchUpdate("""
                INSERT INTO eg_campaign_sync_run_issue (run_id, seq, severity, reason, indicator, boundary, bucket, detail)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", issueRows);
    }

    /** Values of the run by chunk, for chunks in one of these states. */
    public Map<Integer, List<TargetValue>> chunks(String runId, Set<ChunkStatus> states) {
        Map<Integer, List<TargetValue>> out = new TreeMap<>();
        db.sql("""
                SELECT v.* FROM eg_campaign_sync_run_value v JOIN eg_campaign_sync_run_chunk c ON c.run_id = v.run_id AND c.chunk_no = v.chunk_no
                WHERE v.run_id = :run AND c.status IN (:states) ORDER BY v.seq""")
                .param("run", runId).param("states", states.stream().map(Enum::name).toList())
                .query((ResultSet rs) -> {
                    out.computeIfAbsent(rs.getInt("chunk_no"), k -> new ArrayList<>()).add(value(rs));
                });
        return out;
    }

    public void chunk(String runId, int chunkNo, ChunkStatus status, Object response) {
        db.sql("UPDATE eg_campaign_sync_run_chunk SET status = ?, response = COALESCE(?::jsonb, response), last_modified_time = ? WHERE run_id = ? AND chunk_no = ?")
                .params(status.name(), response == null ? null : json.writeValueAsString(response), now(), runId, chunkNo).update();
    }

    /** What the target rejected when this chunk was sent. */
    public List<String> sendProblems(String runId, int chunkNo) {
        return db.sql("""
                SELECT p FROM eg_campaign_sync_run_chunk, jsonb_array_elements_text(COALESCE(response -> 'problems', '[]'::jsonb)) AS p
                WHERE run_id = ? AND chunk_no = ?""").params(runId, chunkNo).query(String.class).list();
    }

    public Map<String, Integer> chunkCounts(String runId) {
        Map<String, Integer> out = new TreeMap<>();
        db.sql("SELECT status, count(*) AS n FROM eg_campaign_sync_run_chunk WHERE run_id = ? GROUP BY status").param(runId)
                .query((ResultSet rs) -> { out.put(rs.getString("status"), rs.getInt("n")); });
        return out;
    }

    public Optional<Run> find(String tenantId, String runId) {
        return db.sql("SELECT * FROM eg_campaign_sync_run WHERE tenant_id = ? AND id = ?").params(tenantId, runId).query(RunStore::run).optional();
    }

    public List<Run> list(String tenantId, String campaignNumber, int limit) {
        return db.sql("""
                SELECT * FROM eg_campaign_sync_run WHERE tenant_id = :tenant AND (:campaign = '' OR campaign_number = :campaign)
                ORDER BY created_time DESC LIMIT :limit""")
                .param("tenant", tenantId).param("campaign", campaignNumber == null ? "" : campaignNumber).param("limit", limit)
                .query(RunStore::run).list();
    }

    /** Every run of a profile in this mode, newest first. */
    public List<Run> ofProfile(String tenantId, String profileId, Mode mode) {
        return db.sql("""
                SELECT * FROM eg_campaign_sync_run WHERE tenant_id = ? AND profile_id = ? AND mode = ?
                ORDER BY created_time DESC""").params(tenantId, profileId, mode.name()).query(RunStore::run).list();
    }

    public List<Issue> issues(String runId, int limit, int offset) {
        return db.sql("SELECT * FROM eg_campaign_sync_run_issue WHERE run_id = ? ORDER BY seq LIMIT ? OFFSET ?").params(runId, limit, offset)
                .query((rs, n) -> new Issue(Issue.Severity.valueOf(rs.getString("severity")), rs.getString("reason"),
                        rs.getString("indicator"), rs.getString("boundary"), rs.getString("bucket"), rs.getString("detail"))).list();
    }

    public boolean hasErrors(String runId) {
        return db.sql("SELECT count(*) FROM eg_campaign_sync_run_issue WHERE run_id = ? AND severity = 'ERROR'").param(runId)
                .query(Integer.class).single() > 0;
    }

    public List<TargetValue> values(String runId, int limit, int offset) {
        return db.sql("SELECT * FROM eg_campaign_sync_run_value WHERE run_id = ? ORDER BY seq LIMIT ? OFFSET ?").params(runId, limit, offset)
                .query((rs, n) -> value(rs)).list();
    }

    /**
     * Other campaigns that have written, or are writing, to places in the same target that this run wants to use. Call it when the
     * run's own values are saved: of two runs that start together, at least one then sees the other.
     */
    public List<String> othersInTheSamePlace(Run run) {
        return db.sql("""
                SELECT DISTINCT o.campaign_number FROM eg_campaign_sync_run_value mine
                JOIN eg_campaign_sync_run_value v ON v.place = mine.place AND v.run_id <> mine.run_id
                JOIN eg_campaign_sync_run o ON o.id = v.run_id
                JOIN eg_campaign_sync_run_chunk c ON c.run_id = v.run_id AND c.chunk_no = v.chunk_no
                WHERE mine.run_id = ? AND o.mode = 'LIVE' AND o.target = ? AND NOT (o.tenant_id = ? AND o.campaign_number = ?)
                AND c.status <> 'UNDONE' AND (c.status <> 'PENDING' OR o.status = 'RUNNING') ORDER BY 1""")
                .params(run.id(), run.target(), run.tenantId(), run.campaignNumber()).query(String.class).list();
    }

    public void pause(String tenantId, String profileId, String pausedBy) {
        db.sql("INSERT INTO eg_campaign_sync_paused (tenant_id, profile_id, paused_by, paused_time) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(tenantId, profileId, pausedBy, now()).update();
    }

    public void resume(String tenantId, String profileId) {
        db.sql("DELETE FROM eg_campaign_sync_paused WHERE tenant_id = ? AND profile_id = ?").params(tenantId, profileId).update();
    }

    public boolean isPaused(String tenantId, String profileId) {
        return db.sql("SELECT count(*) FROM eg_campaign_sync_paused WHERE tenant_id = ? AND profile_id = ?")
                .params(tenantId, profileId).query(Integer.class).single() > 0;
    }

    private TargetValue value(ResultSet rs) throws SQLException {
        return new TargetValue(new AggregateRow(rs.getString("indicator"), rs.getString("boundary"), rs.getString("bucket"),
                plain(rs.getBigDecimal("value"))), rs.getString("place"), json.readValue(rs.getString("payload"), PAYLOAD));
    }

    /** 90 and not 9E+1, 1.5 and not 1.50. */
    private static BigDecimal plain(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static Run run(ResultSet rs, int row) throws SQLException {
        String buckets = rs.getString("buckets");
        return new Run(rs.getString("id"), rs.getString("tenant_id"), rs.getString("profile_id"), rs.getString("campaign_number"), rs.getString("target"),
                Mode.valueOf(rs.getString("mode")), Status.valueOf(rs.getString("status")),
                buckets.isEmpty() ? Set.of() : new TreeSet<>(List.of(buckets.split(","))), rs.getString("summary"), rs.getString("error"),
                rs.getString("created_by"), rs.getLong("created_time"), rs.getLong("last_modified_time"));
    }

    private static long now() {
        return System.currentTimeMillis();
    }
}
