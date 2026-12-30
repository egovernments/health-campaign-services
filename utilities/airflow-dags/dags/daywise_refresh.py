"""Day-wise refresh of a mart: recount only the days whose silver rows changed.

No Airflow imports: silver_to_gold_mart_refresh calls run_mart() for each mart
on its day-wise list (Variable mart_refresh_daywise_marts), and the pilot
(pilot_daywise_refresh/) calls it from a laptop.

One run of one mart:
  1. upper = the server's now64(3); bookmark = the upper of the last successful
     run. A full rebuild instead when: forced; no bookmark yet (first run); the
     last full rebuild is older than full_rebuild_hours (the periodic safety
     net); or a lookup table without a key has new rows.
  2. Changed days = the distinct created_date of source rows whose
     _ingested_at is in (bookmark - lookback, upper], plus, for a lookup with a
     key, the days of every source row whose key matches a lookup row written in
     that window. Rows are read WITHOUT FINAL: any new version of a record marks
     its day, and created_date is the same in every version.
  3. No changed days -> skip. More than max_days -> full rebuild (recounting
     that many days reads about as much as a full rebuild; see the benchmark in
     pilot_daywise_refresh/).
  4. Otherwise: fill the staging copy with those days -- the mart's own query
     (the SELECT stored in its materialized view) wrapped as
     `SELECT ... FROM (<query>) WHERE <day column> IN <days>` -- then per day
     REPLACE PARTITION from the staging copy, or DROP PARTITION when the day has
     no rows left. A full rebuild runs the same query without the filter.
  5. Move the bookmark to upper -- only after every step succeeded, so a failed
     run redoes the same days next time. Replacing a day twice gives the same
     numbers, so redoing (and the lookback overlap) is safe.

Why the materialized view's own query, and not a parameterised view: a
refreshable materialized view resolves a parameterised view's name in the
server's default database, not its own, so `SELECT * FROM pv(...)` fails there
unless the name carries the database -- which the DDL files leave out so they
load into any database. One query in one place keeps a day-wise run and a full
refresh from ever disagreeing: day D of the mart is exactly the query's rows for
day D.

Not detected: a record DELETED from silver (silver only ever gains rows). The
periodic full rebuild covers that.

A mart built from another day-wise mart instead of silver (DaywiseMart.parent,
e.g. dm_smc_administered_by_beneficiary from dm_smc_administered_base) has no
_ingested_at to read. Its changed days are the parent's days rewritten in the
same window -- parent partitions with an active part whose modification_time is
in (bookmark - lookback, upper] -- plus the days it still has that the parent no
longer has (the parent dropped them). Every rewrite of a parent day makes a new
part, whether the parent was refreshed day by day, in full or by hand, so no
change is missed, even after this mart failed or was skipped. A background merge
of a parent day also makes a new part: that only recounts the day once more. So
does the lookback: the parent runs just before this mart, so the days it rewrote
in one run are recounted once more in the next (same numbers, about a second).

What a mart needs in ClickHouse (ClickHouse_ddl/07_mart_tables.sql header;
check_objects() lists what is missing):
  - the mart table PARTITION BY its day column, and `<mart>_stage` AS it;
  - its refreshable materialized view, whose query keeps the day column as a
    GROUP BY key: ClickHouse then pushes the outer day filter down to the
    silver read (otherwise the result is still right, just as slow as a full
    rebuild);
  - `_ingested_at` and `created_date` on every source table; `_ingested_at`
    (and the key) on every lookup table;
  - for a mart with a parent: the parent table PARTITION BY the same day
    column, which the mart's query passes through as a GROUP BY key;
  - the bookmark table mart_refresh_state.
"""
from __future__ import annotations

import logging
import time
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from typing import Callable

log = logging.getLogger(__name__)

STATE_TABLE = "mart_refresh_state"
DEFAULT_LOOKBACK_MINUTES = 15
# Above this many changed days a full rebuild is about as cheap as recounting
# (benchmark, Dec 2026: no saving left at 30 changed days for any of the three marts).
DEFAULT_MAX_DAYS = 20
# A full rebuild writes one partition per day; ClickHouse refuses more than 100
# partitions in one INSERT by default. 0 = no limit, for these inserts only.
INSERT_SETTINGS = {"max_partitions_per_insert_block": 0}
# created_date is the same in every version of a record, so pruning granules by
# its min-max index before FINAL cannot drop the newest version of a record.
DAYS_READ_SETTINGS = {"use_skip_indexes_if_final": 1}


@dataclass(frozen=True)
class Lookup:
    """A silver table a mart joins only for details (e.g. a project's cycleIndex).

    With a key: a lookup row written since the bookmark recounts the days of the
    source rows whose source_key equals its key. Without one: any new row means
    a full rebuild."""
    table: str
    key: str | None = None          # column of the lookup table
    source_key: str | None = None   # matching column of the source tables; default: key

    @property
    def source_column(self) -> str | None:
        return self.source_key or self.key


@dataclass(frozen=True)
class DaywiseMart:
    table: str                              # mart table, PARTITION BY day_column
    mv: str                                 # refreshable materialized view that rebuilds it; its SELECT is the mart's query
    sources: tuple[str, ...]                # silver tables the mart counts: carry _ingested_at + created_date
    lookups: tuple[Lookup | str, ...] = ()  # silver tables joined only for details; a bare name = Lookup(name)
    day_column: str = "event_date"          # the mart's day column = its partition key (holds the creation day)
    query: str | None = None                # the mart's SELECT for every day, instead of mv's (pilot / tests)
    parent: str | None = None               # day-wise mart it is built from instead of silver: its rewritten days are this mart's changed days

    @property
    def stage(self) -> str:
        return f"{self.table}_stage"

    @property
    def lookup_specs(self) -> tuple[Lookup, ...]:
        return tuple(item if isinstance(item, Lookup) else Lookup(item) for item in self.lookups)


# The day-wise marts, keyed by the refreshable materialized view that otherwise
# rebuilds each one in full.
MARTS: dict[str, DaywiseMart] = {
    "mv_dm_successful_deliveries_base": DaywiseMart(
        "dm_successful_deliveries_base", "mv_dm_successful_deliveries_base",
        sources=("project_task_entity",),
    ),
    "mv_dm_stock_transactions": DaywiseMart(
        "dm_stock_transactions", "mv_dm_stock_transactions",
        sources=("stock_entity",), day_column="task_dates",
    ),
    # household_campaign_field rows are written with their household (same slice,
    # same _ingested_at), so household_entity's days cover them. A changed project
    # can change cycle_index of its households on any day: recount their days.
    "mv_dm_household_registry": DaywiseMart(
        "dm_household_registry", "mv_dm_household_registry",
        sources=("household_entity",),
        lookups=(Lookup("project_entity", key="project_id"),),
    ),
    # Its cycleIndex / age / gender come from project_task_campaign_field, whose rows
    # are written with their task (same slice, same _ingested_at): the task's days
    # cover them.
    "mv_dm_smc_administered_base": DaywiseMart(
        "dm_smc_administered_base", "mv_dm_smc_administered_base",
        sources=("project_task_entity",),
    ),
    # Task campaign fields as above. A successful task without a cycleIndex of its
    # own takes its project's: a changed project recounts the days of its tasks.
    "mv_dm_itn_household_deliveries": DaywiseMart(
        "dm_itn_household_deliveries", "mv_dm_itn_household_deliveries",
        sources=("project_task_entity",),
        lookups=(Lookup("project_entity", key="project_id"),),
    ),
    # Built from dm_smc_administered_base (its product rows merged), not from
    # silver: its changed days are the days of that mart rewritten since its bookmark.
    "mv_dm_smc_administered_by_beneficiary": DaywiseMart(
        "dm_smc_administered_by_beneficiary", "mv_dm_smc_administered_by_beneficiary",
        sources=(), parent="dm_smc_administered_base",
    ),
}


def _ident(name: str) -> str:
    return "`" + name.replace("`", "``") + "`"


def mart_query(client, mart: DaywiseMart) -> str:
    """The mart's SELECT for every day: the query stored in its materialized view."""
    if mart.query:
        return mart.query
    rows = client.query(
        "SELECT as_select FROM system.tables WHERE database = currentDatabase() AND name = %(mv)s",
        parameters={"mv": mart.mv},
    ).result_rows
    if not rows or not rows[0][0].strip():
        raise RuntimeError(f"materialized view {mart.mv} is missing or has no query")
    return rows[0][0].strip()


def _select(client, mart: DaywiseMart, days: list[date] | None) -> tuple[str, str]:
    """(columns, SELECT) giving the mart's rows for `days` (None: every day). The
    INSERTs name the columns, so a column the table has (with a DEFAULT) but the
    query doesn't can't shift the others."""
    query = mart_query(client, mart)
    columns = ", ".join(_ident(row[0]) for row in client.query(f"DESCRIBE TABLE ({query})").result_rows)
    sql = f"SELECT {columns} FROM (\n{query}\n)"
    if days is not None:
        sql += f"\nWHERE {_ident(mart.day_column)} IN (" + ", ".join(f"'{d.isoformat()}'" for d in days) + ")"
    return columns, sql


def server_now(client) -> str:
    """The server's now64(3) as text, so every comparison stays in the server's clock and zone."""
    return client.query("SELECT toString(now64(3))").result_rows[0][0]


def read_state_row(client, key: str) -> tuple[str | None, str | None]:
    """(bookmark, last_full_rebuild) stored under `key`, as text; (None, None) if none yet.
    Keys: a day-wise mart's table name, and (silver_to_gold_mart_refresh) each view's name."""
    rows = client.query(
        f"SELECT toString(bookmark), toString(last_full_rebuild) FROM {STATE_TABLE} FINAL WHERE mart = %(key)s",
        parameters={"key": key},
    ).result_rows
    return (rows[0][0], rows[0][1]) if rows else (None, None)


def write_state_row(client, key: str, bookmark: str, last_full_rebuild: str | None = None) -> None:
    """Store a bookmark under `key`; last_full_rebuild None keeps the stored one."""
    if last_full_rebuild is None:
        last_full_rebuild = read_state_row(client, key)[1] or "1970-01-01 00:00:00.000"
    client.command(
        f"INSERT INTO {STATE_TABLE} (mart, bookmark, last_full_rebuild) "
        f"SELECT %(key)s, toDateTime64(%(bookmark)s, 3), toDateTime64(%(last_full)s, 3)",
        parameters={"key": key, "bookmark": bookmark, "last_full": last_full_rebuild},
    )


def read_state(client, mart: DaywiseMart) -> tuple[str | None, str | None]:
    """(bookmark, last_full_rebuild) of a day-wise mart, or (None, None) before its first run."""
    return read_state_row(client, mart.table)


def read_bookmark(client, mart: DaywiseMart) -> str | None:
    return read_state(client, mart)[0]


def write_bookmark(client, mart: DaywiseMart, bookmark: str, last_full_rebuild: str | None = None) -> None:
    """Store a day-wise mart's bookmark; last_full_rebuild None keeps the stored one."""
    write_state_row(client, mart.table, bookmark, last_full_rebuild)


def check_objects(client, mart: DaywiseMart) -> list[str]:
    """What the mart still lacks in the current database; [] when it can run day-wise."""
    tables = {
        name: (engine, partition_key)
        for name, engine, partition_key in client.query(
            "SELECT name, engine, partition_key FROM system.tables WHERE database = currentDatabase()"
        ).result_rows
    }
    columns: dict[str, set[str]] = {}
    for table, column in client.query(
        "SELECT table, name FROM system.columns WHERE database = currentDatabase()"
    ).result_rows:
        columns.setdefault(table, set()).add(column)

    problems = []
    for table in (mart.table, mart.stage):
        if table not in tables:
            problems.append(f"table {table} is missing")
        elif tables[table][1] != mart.day_column:
            problems.append(f"{table} is not PARTITION BY {mart.day_column}")
    if not mart.query and tables.get(mart.mv, ("", ""))[0] != "MaterializedView":
        problems.append(f"materialized view {mart.mv} is missing")
    if not {"mart", "bookmark", "last_full_rebuild"} <= columns.get(STATE_TABLE, set()):
        problems.append(f"{STATE_TABLE} is missing or has no last_full_rebuild column")
    for source in mart.sources:
        wanted = {"_ingested_at", "created_date"} | {l.source_column for l in mart.lookup_specs if l.key}
        missing = wanted - columns.get(source, set())
        if missing:
            problems.append(f"{source} lacks {', '.join(sorted(missing))}")
    for lookup in mart.lookup_specs:
        missing = {"_ingested_at"} | ({lookup.key} if lookup.key else set())
        missing -= columns.get(lookup.table, set())
        if missing:
            problems.append(f"{lookup.table} lacks {', '.join(sorted(missing))}")
    if mart.parent:
        if mart.parent not in tables:
            problems.append(f"parent table {mart.parent} is missing")
        elif tables[mart.parent][1] != mart.day_column:
            problems.append(f"parent table {mart.parent} is not PARTITION BY {mart.day_column}")
    elif not mart.sources:
        problems.append("it has neither source tables nor a parent mart")
    return problems


def _window(lower: str, upper: str, lookback_minutes: int) -> str:
    return (f"_ingested_at > toDateTime64('{lower}', 3) - INTERVAL {int(lookback_minutes)} MINUTE "
            f"AND _ingested_at <= toDateTime64('{upper}', 3)")


def lookups_changed(client, mart: DaywiseMart, lower: str, upper: str, lookback_minutes: int) -> list[str]:
    """Lookup tables WITHOUT a key that have new rows in the window (each forces a full rebuild)."""
    changed = []
    for lookup in mart.lookup_specs:
        if lookup.key:
            continue
        sql = f"SELECT count() > 0 FROM {_ident(lookup.table)} WHERE {_window(lower, upper, lookback_minutes)}"
        if client.query(sql).result_rows[0][0]:
            changed.append(lookup.table)
    return changed


def _partition_days(client, table: str, condition: str = "") -> set[date]:
    """Days (partition values) of `table` that have an active part, optionally only parts matching `condition`."""
    rows = client.query(
        "SELECT DISTINCT partition FROM system.parts "
        f"WHERE database = currentDatabase() AND table = %(table)s AND active {condition}",
        parameters={"table": table},
    ).result_rows
    return {date.fromisoformat(row[0]) for row in rows}


def parent_changed_days(client, mart: DaywiseMart, lower: str, upper: str, lookback_minutes: int) -> set[date]:
    """Days of mart.parent rewritten in the window (a partition with an active part made
    in it), plus the days the mart has that the parent no longer has (dropped there)."""
    rewritten = _partition_days(
        client, mart.parent,
        f"AND modification_time > toDateTime64('{lower}', 3) - INTERVAL {int(lookback_minutes)} MINUTE "
        f"AND modification_time <= toDateTime64('{upper}', 3)",
    )
    dropped = _partition_days(client, mart.table) - _partition_days(client, mart.parent)
    return rewritten | dropped


def changed_days(client, mart: DaywiseMart, lower: str, upper: str, lookback_minutes: int) -> list[date]:
    days: set[date] = set()
    if mart.sources:
        window = _window(lower, upper, lookback_minutes)
        parts = [f"SELECT created_date FROM {_ident(source)} WHERE {window}" for source in mart.sources]
        for lookup in mart.lookup_specs:
            if not lookup.key:
                continue
            keys = f"SELECT {_ident(lookup.key)} FROM {_ident(lookup.table)} WHERE {window}"
            parts += [f"SELECT created_date FROM {_ident(source)} WHERE {_ident(lookup.source_column)} IN ({keys})"
                      for source in mart.sources]
        union = "\n    UNION ALL\n    ".join(parts)
        sql = f"SELECT DISTINCT created_date FROM (\n    {union}\n)"
        days.update(row[0] for row in client.query(sql).result_rows)
    if mart.parent:
        days |= parent_changed_days(client, mart, lower, upper, lookback_minutes)
    return sorted(days)


def full_rebuild(client, mart: DaywiseMart) -> None:
    """Recount every day into the staging copy, then swap the two tables at once."""
    columns, select = _select(client, mart, None)
    client.command(f"TRUNCATE TABLE {_ident(mart.stage)}")
    client.command(f"INSERT INTO {_ident(mart.stage)} ({columns})\n{select}", settings=INSERT_SETTINGS)
    client.command(f"EXCHANGE TABLES {_ident(mart.table)} AND {_ident(mart.stage)}")
    client.command(f"TRUNCATE TABLE {_ident(mart.stage)}")


def refresh_days(client, mart: DaywiseMart, days: list[date],
                 before_swap: Callable[[], None] | None = None) -> dict:
    """Recount the given days into the staging copy, then swap each day in."""
    columns, select = _select(client, mart, days)
    client.command(f"TRUNCATE TABLE {_ident(mart.stage)}")
    client.command(f"INSERT INTO {_ident(mart.stage)} ({columns})\n{select}",
                   settings={**INSERT_SETTINGS, **DAYS_READ_SETTINGS})
    present = {row[0] for row in client.query(f"SELECT DISTINCT {_ident(mart.day_column)} FROM {_ident(mart.stage)}").result_rows}
    if before_swap:
        before_swap()
    replaced, dropped = [], []
    for day in days:
        # The partition by its value as a literal; ClickHouse refuses a function
        # call such as toDate32(...) here.
        partition = f"'{day.isoformat()}'"
        if day in present:
            client.command(f"ALTER TABLE {_ident(mart.table)} REPLACE PARTITION {partition} FROM {_ident(mart.stage)}")
            replaced.append(day)
        else:
            # Every record of this day left the mart (e.g. its status changed): the day goes.
            client.command(f"ALTER TABLE {_ident(mart.table)} DROP PARTITION {partition}")
            dropped.append(day)
    client.command(f"TRUNCATE TABLE {_ident(mart.stage)}")
    return {"replaced": replaced, "dropped": dropped}


def older_than(stamp: str | None, upper: str, hours: int) -> bool:
    if not stamp:
        return True
    return datetime.fromisoformat(upper) - datetime.fromisoformat(stamp) > timedelta(hours=hours)


def run_mart(client, mart: DaywiseMart, *, force_full: bool = False,
             lookback_minutes: int = DEFAULT_LOOKBACK_MINUTES, max_days: int = DEFAULT_MAX_DAYS,
             full_rebuild_hours: int | None = None,
             before_swap: Callable[[], None] | None = None) -> dict:
    """One day-wise refresh of one mart. full_rebuild_hours: also rebuild in full
    when the last full rebuild is older than that (None / 0: never for that reason).
    Returns what it did; raises on failure (the bookmark then stays where it was)."""
    started = time.monotonic()
    upper = server_now(client)
    bookmark, last_full = read_state(client, mart)
    result = {"mart": mart.table, "bookmark_before": bookmark, "upper": upper}

    reason = None
    if force_full:
        reason = "forced"
    elif bookmark is None:
        reason = "first run"
    elif full_rebuild_hours and older_than(last_full, upper, full_rebuild_hours):
        reason = f"last full rebuild ({last_full}) older than {full_rebuild_hours} h"
    else:
        changed_lookups = lookups_changed(client, mart, bookmark, upper, lookback_minutes)
        if changed_lookups:
            reason = f"lookup changed: {', '.join(changed_lookups)}"

    if reason is None:
        days = changed_days(client, mart, bookmark, upper, lookback_minutes)
        result["changed_days"] = days
        if not days:
            result["mode"] = "skip"
        elif len(days) > max_days:
            reason = f"{len(days)} changed days > {max_days}"
        else:
            result["mode"] = "days"
            result.update(refresh_days(client, mart, days, before_swap))

    if reason is not None:
        result["mode"] = "full"
        result["reason"] = reason
        full_rebuild(client, mart)
        last_full = upper

    write_bookmark(client, mart, upper, last_full or "1970-01-01 00:00:00.000")
    result["seconds"] = round(time.monotonic() - started, 2)
    log.info("%s: %s", mart.table, result)
    return result
