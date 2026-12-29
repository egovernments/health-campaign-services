DROP TABLE IF EXISTS t_campaign;
DROP TABLE IF EXISTS t_visit;
DROP TABLE IF EXISTS t_visit_day;
CREATE TABLE t_campaign (tenant String, number String, type String, starts Int64, ends Int64, details String, id String, version Int64)
    ENGINE = ReplacingMergeTree(version) ORDER BY (tenant, id);
CREATE TABLE t_visit (id String, version Int64, tenant LowCardinality(String), campaign LowCardinality(String), cycle String, day Date32,
    area String, town String, person String, result LowCardinality(String), doses Int32, age UInt32, deleted Bool)
    ENGINE = ReplacingMergeTree(version) ORDER BY id;
CREATE TABLE t_visit_day (tenant String, campaign String, cycle UInt8, day Date32, area String, town String,
    people AggregateFunction(uniqExact, String)) ENGINE = MergeTree ORDER BY (tenant, campaign);
SYSTEM STOP MERGES t_visit;
INSERT INTO t_campaign SELECT tenant, 'C1', 'VISIT', toUnixTimestamp('2026-06-10 00:00:00', 'UTC') * 1000, toUnixTimestamp('2026-07-20 00:00:00', 'UTC') * 1000,
    '{"type":{"cycles":[{"id":1,"startDate":1781049600000,"endDate":1781395200000},{"id":2,"startDate":1783641600000}]}}', concat(tenant, 'p1'), 1
    FROM (SELECT arrayJoin(['one', 'two']) AS tenant);
INSERT INTO t_campaign VALUES ('one', 'C2', 'OTHER', 1, 1, '', 'p2', 1), ('one', 'OTHER', 'VISIT', 1781049600000, 1781395200000, '', 'p3', 1);
-- tenant one, cycle 1: T1 has 3 visits of 2 people, T2 has 1, and one visit is in an unmapped town
INSERT INTO t_visit VALUES
    ('v1', 1, 'one', 'C1', '01', '2026-06-10', 'A1', 'T1', 'ann', 'OK', 99, 5, false),
    ('v2', 1, 'one', 'C1', '01', '2026-06-11', 'A1', 'T1', 'ann', 'OK', 2, 5, false),
    ('v3', 1, 'one', 'C1', '01', '2026-06-11', 'A1', 'T1', 'bob', 'O''K \\ odd', 4, 30, false),
    ('v4', 1, 'one', 'C1', '01', '2026-06-12', 'A1', 'T2', 'cat', 'REFUSED', 8, 12, false),
    ('v5', 1, 'one', 'C1', '01', '2026-06-12', 'A1', 'T1', 'dan', 'OK', 16, 5, true),
    ('v6', 1, 'one', 'C1', '01', '2026-06-12', 'A1', 'T9', 'eve', 'OK', 32, 5, false),
    ('v7', 1, 'one', 'C1', '01', '2026-06-12', 'A1', '', 'fay', 'OK', 32, 5, false),
    ('v8', 1, 'one', 'C1', '02', '2026-07-10', 'A1', 'T1', 'ann', 'OK', 64, 6, false),
    ('v9', 1, 'one', 'OTHER', '01', '2026-06-10', 'A1', 'T1', 'zed', 'OK', 128, 5, false),
    ('w1', 1, 'two', 'C1', '01', '2026-06-10', 'A1', 'T1', 'gus', 'OK', 3, 5, false),
    ('w2', 1, 'two', 'C1', '01', '2026-06-14', 'A1', 'T2', 'gus', 'REFUSED', 5, 5, false),
    ('w3', 1, 'two', 'C1', '01', '2026-06-15', 'A1', 'T2', 'hal', 'REFUSED', 7, 5, false);
-- v1 was corrected later: 1 dose, not 99. Both versions are in the table.
INSERT INTO t_visit VALUES ('v1', 2, 'one', 'C1', '01', '2026-06-10', 'A1', 'T1', 'ann', 'OK', 1, 5, false);
-- ann is in two days of cycle 1, so adding up the days would count her twice
INSERT INTO t_visit_day SELECT 'one', 'C1', 1, '2026-06-10', 'A1', 'T1', uniqExactState(p) FROM (SELECT arrayJoin(['ann']) AS p);
INSERT INTO t_visit_day SELECT 'one', 'C1', 1, '2026-06-11', 'A1', 'T1', uniqExactState(p) FROM (SELECT arrayJoin(['ann', 'bob']) AS p);
INSERT INTO t_visit_day SELECT 'one', 'C1', 2, '2026-07-10', 'A1', 'T1', uniqExactState(p) FROM (SELECT arrayJoin(['kim']) AS p);
