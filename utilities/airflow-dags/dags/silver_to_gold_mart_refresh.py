"""
silver_to_gold_mart_refresh.py

Rebuilds the gold marts after silver: refreshes every refreshable materialized
view in the ClickHouse Connection's database, ONE AT A TIME, dependencies first.

Why one at a time
    The mart views are `REFRESH EVERY 80 YEAR` (ClickHouse_ddl/08-15), so they
    never refresh on their own. Firing them all at once got the ClickHouse pod
    evicted on memory, so they have to be refreshed serially, by hand -- this
    DAG does that.

When it runs
    Scheduled on the SILVER_TABLES_ASSET Asset, which
    bronze_to_silver_task_orchestrator emits from its silver_run_finished task
    once every entity task has finished, passed or failed. So it runs after every
    bronze-to-silver run, scheduled or manual. That is safe because each mart is
    a full rebuild from the current silver tables: an entity that failed just
    leaves its silver table at its previous state. It can also be triggered by
    hand.

What it refreshes
    No database or view names are written here. At run time it reads
    system.view_refreshes for currentDatabase() -- the database of the
    clickhouse_default Connection (its Schema field) -- so marts added later are
    picked up automatically.

Order
    View B depends on view A when B's definition mentions A's name or A's TO
    target table (e.g. mv_dm_campaign_hierarchy reads dm_targets_base, which
    mv_dm_targets_base writes). Views are refreshed in dependency order; among
    views that are ready at the same time, alphabetically. A dependency cycle
    fails the run before anything is refreshed.

Day-wise marts
    A mart listed in the Variable mart_refresh_daywise_marts (default: none) is
    refreshed DAY BY DAY instead, at its view's place in the order: only the
    days whose silver rows were written since its last run are recounted and
    swapped in (daywise_refresh.run_mart; how it decides is in that module).
    Which marts can be listed, and the silver tables each one reads, is
    daywise_refresh.MARTS: today dm_successful_deliveries_base,
    dm_stock_transactions, dm_household_registry, dm_smc_administered_base,
    dm_itn_household_deliveries and dm_smc_administered_by_beneficiary. The last
    one is built from dm_smc_administered_base, not silver: it recounts the days
    that mart rewrote, so list it together with (and it runs after) that mart.
    A day-wise run re-runs the
    mart's own materialized-view query for the changed days only, so a full
    refresh gives the same rows.
    A listed mart whose day-wise objects are missing (the UPGRADE blocks in
    05_silver_tables.sql / 07_mart_tables.sql not run yet) gets
    the normal full refresh, with a warning. It is rebuilt in full anyway on its
    first day-wise run, when more than mart_refresh_daywise_max_days days
    changed, every mart_refresh_full_rebuild_hours (deleted silver rows are only
    caught then), and when the run's conf is {"full_rebuild": true}.

Skipping unchanged marts (Variable mart_refresh_skip_unchanged, default true)
    Every other view is SKIPPED when nothing it reads changed since it was last
    brought up to date, so a quiet hour costs a few small queries instead of a
    full rebuild of every mart. A view is refreshed when any of these holds:
      - it has no bookmark yet, or its last full refresh is older than
        mart_refresh_full_rebuild_hours, or the run's conf is {"full_rebuild": true};
      - its query uses the current time (today(), now(), ...; `now() AS
        refreshed_at` alone does not count);
      - it reads a table without _ingested_at (dimension tables, plain views):
        those can't be checked, so it is always refreshed;
      - a view it reads was refreshed earlier in this run, or ran in an earlier
        run that this view missed (this view failed, or was skipped after a failure);
      - a silver table it reads has rows with _ingested_at later than its
        bookmark minus mart_refresh_lookback_minutes. That check is one
        `SELECT 1 … LIMIT 1` per table, served by each silver table's min-max
        index on _ingested_at (05_silver_tables.sql; 05d adds it to an existing
        database), so it reads next to nothing when nothing is new.
    Bookmarks are rows of mart_refresh_state keyed by the view's name (the
    day-wise marts keep theirs under the table's name as well). A mart that is
    skipped keeps its rows, and its refreshed_at shows its last real refresh.

Failure handling
    For each view: SYSTEM REFRESH VIEW, then poll system.view_refreshes until
    that refresh has finished. A refresh that fails (a day-wise one included) is
    tried again after mart_refresh_retry_wait_seconds, up to mart_refresh_retries
    times, before the view counts as failed: most failures seen are momentary,
    e.g. the server's memory limit hit while a background merge happened to run
    at the same time. ClickHouse does not retry a refresh started by SYSTEM
    REFRESH VIEW itself. Redoing a refresh is safe: it replaces the mart's rows
    (or days) again. If a view still fails, every view that depends on it
    (directly or not) is skipped, the independent views still run, and the task
    fails at the end listing the failed and skipped views. If a view is still
    running after the per-view timeout, the run stops there, so the next view
    never overlaps with it; a timeout is not retried. A failed day-wise mart
    counts as a failed view and keeps its bookmark, so the next run recounts the
    same days.

Variables (optional)
    mart_refresh_database               database whose marts are refreshed (its views, silver
                                        tables and mart_refresh_state); default: the
                                        clickhouse_default connection's database. The run
                                        fails if the database does not exist
    mart_refresh_view_timeout_minutes   max wait per view; default 60
    mart_refresh_poll_seconds           status poll interval; default 10
    mart_refresh_retries                times a failed view refresh is tried again; default 1;
                                        0 = no retry
    mart_refresh_retry_wait_seconds     wait before each retry; default 30
    mart_refresh_daywise_marts          JSON list of marts to refresh day by day, e.g.
                                        ["dm_successful_deliveries_base"]; default [] (none)
    mart_refresh_daywise_max_days       more changed days than this -> full rebuild; default 20
    mart_refresh_skip_unchanged         skip views whose inputs did not change; default true
    mart_refresh_lookback_minutes       look this much before the bookmark, for rows whose
                                        INSERT was still running at the last run; default 15
    mart_refresh_full_rebuild_hours     refresh in full when the last full refresh is older
                                        (day-wise and skipped marts); default 168 (a week);
                                        0 = only when needed

This file mentions airflow and dag, as safe-mode discovery requires.
"""
from __future__ import annotations

import json
import logging
import os
import re
import sys
import time
from datetime import timedelta
from typing import Callable

import pendulum
from airflow.decorators import task
from airflow.exceptions import AirflowFailException
from airflow.models import DAG, Variable
from airflow.sdk import Asset

try:
    from kubernetes.client import models as k8s
except ImportError:  # local runs: no KubernetesExecutor, nothing to override
    k8s = None

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from daywise_refresh import (  # noqa: E402
    DEFAULT_LOOKBACK_MINUTES, DEFAULT_MAX_DAYS, STATE_TABLE, check_objects, older_than, run_mart, server_now,
    write_state_row,
)

log = logging.getLogger(__name__)

DAG_ID = "silver_to_gold_mart_refresh"

# Must match SILVER_TABLES_ASSET in sql_based_dags/bronze_to_silver_task_orchestrator.py.
SILVER_TABLES_ASSET = Asset(name="hcm_analytics_silver_tables")

DATABASE_VARIABLE = "mart_refresh_database"
VIEW_TIMEOUT_VARIABLE = "mart_refresh_view_timeout_minutes"
DEFAULT_VIEW_TIMEOUT_MINUTES = 60
POLL_SECONDS_VARIABLE = "mart_refresh_poll_seconds"
DEFAULT_POLL_SECONDS = 10
RETRIES_VARIABLE = "mart_refresh_retries"
DEFAULT_RETRIES = 1
RETRY_WAIT_VARIABLE = "mart_refresh_retry_wait_seconds"
DEFAULT_RETRY_WAIT_SECONDS = 30

DAYWISE_MARTS_VARIABLE = "mart_refresh_daywise_marts"
DAYWISE_MAX_DAYS_VARIABLE = "mart_refresh_daywise_max_days"
SKIP_UNCHANGED_VARIABLE = "mart_refresh_skip_unchanged"
LOOKBACK_VARIABLE = "mart_refresh_lookback_minutes"
FULL_REBUILD_HOURS_VARIABLE = "mart_refresh_full_rebuild_hours"
DEFAULT_FULL_REBUILD_HOURS = 168

# view_refreshes.status values meaning a refresh is still in progress.
IN_PROGRESS_STATUSES = {"Running", "RunningOnAnotherReplica", "WaitingForDependencies", "Scheduling"}

# Same small task pod as the bronze-to-silver orchestrator: this task only sends
# commands and polls; the refresh itself runs inside ClickHouse.
TASK_POD_REQUESTS = {"cpu": "100m", "memory": "256Mi"}
TASK_POD_LIMITS = {"cpu": "500m", "memory": "512Mi"}

# A query that calls one of these depends on the current time, so it is never skipped.
_TIME_FUNCTION = re.compile(
    r"\b(now|now64|nowInBlock|today|yesterday|currentDate|current_date|current_timestamp|localtimestamp)\s*\(",
    re.IGNORECASE,
)
# ... except a plain `now() AS refreshed_at` stamp, which only records when the mart was built.
_REFRESHED_AT_STAMP = re.compile(r"\bnow\s*\(\s*\)\s+AS\s+`?refreshed_at`?", re.IGNORECASE)

_TO_TARGET = re.compile(r"\bTO\s+((?:`[^`]+`|\w+)(?:\.(?:`[^`]+`|\w+))?)", re.IGNORECASE)


def _int_variable(name: str, default: int, minimum: int) -> int:
    raw = Variable.get(name, default_var=default)
    try:
        value = int(raw)
    except (TypeError, ValueError):
        value = minimum - 1
    if value < minimum:
        log.warning("Variable '%s' = %r is not an integer >= %d; using %d.", name, raw, minimum, default)
        return default
    return value


def _positive_int_variable(name: str, default: int) -> int:
    return _int_variable(name, default, 1)


def _bool_variable(name: str, default: bool) -> bool:
    raw = Variable.get(name, default_var=str(default))
    value = str(raw).strip().lower()
    if value in ("true", "1", "yes", "on"):
        return True
    if value in ("false", "0", "no", "off"):
        return False
    log.warning("Variable '%s' = %r is not true/false; using %s.", name, raw, default)
    return default


def _use_database(client) -> None:
    """Point the client at the database named by mart_refresh_database (every query
    of the run then uses it), or keep the connection's database when it is unset."""
    name = str(Variable.get(DATABASE_VARIABLE, default_var="") or "").strip()
    if not name:
        return
    exists = client.query("SELECT count() FROM system.databases WHERE name = %(name)s",
                          parameters={"name": name}).result_rows[0][0]
    if not exists:
        raise AirflowFailException(f"Variable '{DATABASE_VARIABLE}' = {name!r}: no such database")
    client.database = name


def _daywise_marts_variable() -> dict:
    """{materialized view: DaywiseMart} for the marts listed in mart_refresh_daywise_marts
    (a JSON list of mart table names; a comma-separated list also works)."""
    from daywise_refresh import MARTS

    raw = Variable.get(DAYWISE_MARTS_VARIABLE, default_var="[]")
    try:
        names = json.loads(raw) if isinstance(raw, str) else raw
    except ValueError:
        names = [part.strip() for part in raw.split(",")]
    if isinstance(names, str):
        names = [names]
    wanted = {str(name).strip() for name in (names or []) if str(name).strip()}
    by_table = {mart.table: view for view, mart in MARTS.items()}
    unknown = sorted(wanted - set(by_table))
    if unknown:
        log.warning("Variable '%s': %s cannot be refreshed day-wise (known: %s); they get the full refresh.",
                    DAYWISE_MARTS_VARIABLE, unknown, sorted(by_table))
    return {by_table[name]: MARTS[by_table[name]] for name in sorted(wanted & set(by_table))}


def _daywise_summary(result: dict) -> dict:
    """run_mart's result, small enough for XCom and the log."""
    summary = {key: result[key] for key in ("mode", "reason", "seconds", "upper") if key in result}
    summary["changed_days"] = len(result.get("changed_days", []))
    for key in ("replaced", "dropped"):
        if key in result:
            summary[key] = [day.isoformat() for day in result[key]]
    return summary


def _task_pod_executor_config() -> dict:
    if k8s is None:
        return {}
    resources = k8s.V1ResourceRequirements(requests=TASK_POD_REQUESTS, limits=TASK_POD_LIMITS)
    return {"pod_override": k8s.V1Pod(spec=k8s.V1PodSpec(containers=[k8s.V1Container(name="base", resources=resources)]))}


def _quote_identifier(name: str) -> str:
    return "`" + name.replace("\\", "\\\\").replace("`", "\\`") + "`"


def _to_target(create_query: str) -> str | None:
    """Table name (no database) of the view's TO clause, or None if it has none."""
    match = _TO_TARGET.search(create_query)
    if not match:
        return None
    return match.group(1).split(".")[-1].strip("`")


def _mentions(query: str, name: str) -> bool:
    return re.search(rf"(?<![\w`]){re.escape(name)}(?![\w`])|`{re.escape(name)}`", query) is not None


def _dependencies(views: dict[str, str]) -> dict[str, set[str]]:
    """{view: views it reads from}, from each view's CREATE query text."""
    targets = {view: _to_target(query) for view, query in views.items()}
    deps: dict[str, set[str]] = {}
    for view, query in views.items():
        deps[view] = {
            other
            for other in views
            if other != view
            and (_mentions(query, other) or (targets[other] and targets[other] != targets[view]
                                             and _mentions(query, targets[other])))
        }
    return deps


def _refresh_order(deps: dict[str, set[str]]) -> list[str]:
    """Dependencies first; alphabetical among views ready at the same time."""
    remaining = {view: set(d) for view, d in deps.items()}
    order: list[str] = []
    while remaining:
        ready = sorted(view for view, d in remaining.items() if not d)
        if not ready:
            raise AirflowFailException(f"Dependency cycle between refreshable views: {sorted(remaining)}")
        for view in ready:
            order.append(view)
            del remaining[view]
        for d in remaining.values():
            d.difference_update(ready)
    return order


def _status(client, view: str, start: str) -> dict | None:
    rows = client.query(
        """
        SELECT
            status,
            ifNull(last_refresh_time >= {start:DateTime}, false) AS attempted,
            ifNull(last_success_time >= {start:DateTime}, false) AS succeeded,
            exception
        FROM system.view_refreshes
        WHERE database = currentDatabase() AND view = {view:String}
        """,
        parameters={"view": view, "start": start},
    ).result_rows
    if not rows:
        return None
    status, attempted, succeeded, exception = rows[0]
    return {"status": status, "attempted": bool(attempted), "succeeded": bool(succeeded), "exception": exception or ""}


def _wait_until_idle(client, view: str, deadline: float, poll_seconds: int) -> None:
    """A refresh already in progress (e.g. started by hand) finishes first, so
    the one triggered next can be told apart from it."""
    while True:
        state = _status(client, view, "1970-01-01 00:00:00")
        if state is None or state["status"] not in IN_PROGRESS_STATUSES:
            return
        if time.monotonic() > deadline:
            raise AirflowFailException(f"{view}: an earlier refresh is still running after the timeout; stopping.")
        log.info("%s: an earlier refresh is still %s; waiting", view, state["status"])
        time.sleep(poll_seconds)


def _refresh_one(client, view: str, timeout_minutes: int, poll_seconds: int) -> tuple[bool, str]:
    """(succeeded, error). Raises AirflowFailException on timeout so no later
    view starts while this one may still be running."""
    deadline = time.monotonic() + timeout_minutes * 60
    _wait_until_idle(client, view, deadline, poll_seconds)

    start = client.query("SELECT toString(now())").result_rows[0][0]
    client.command(f"SYSTEM REFRESH VIEW {_quote_identifier(view)}")
    started = time.monotonic()

    while True:
        time.sleep(poll_seconds)
        state = _status(client, view, start)
        if state is None:
            return False, "view no longer listed in system.view_refreshes"
        if state["attempted"] and state["status"] not in IN_PROGRESS_STATUSES:
            if state["succeeded"]:
                log.info("%s: refreshed in %.0fs", view, time.monotonic() - started)
                return True, ""
            return False, state["exception"] or f"refresh ended without success (status {state['status']})"
        if time.monotonic() > deadline:
            raise AirflowFailException(
                f"{view}: refresh still {state['status']} after {timeout_minutes} min "
                f"('{VIEW_TIMEOUT_VARIABLE}'); stopping so the next view doesn't overlap with it."
            )


def _first_line(error: str) -> str:
    """The first line of a ClickHouse error, without its stack trace."""
    return (error or "").strip().splitlines()[0][:500] if (error or "").strip() else "no error text"


def _with_retries(view: str, attempt: Callable[[], tuple], retries: int, wait_seconds: int,
                  retried: dict[str, list[str]]) -> tuple:
    """Run attempt() -> (ok, error, ...) once, and again up to `retries` times
    while it fails, waiting wait_seconds before each retry. Returns the last
    result; each failed attempt that was retried is recorded in `retried`.
    Exceptions (e.g. the per-view timeout) are not retried."""
    for number in range(retries + 1):
        result = attempt()
        ok, error = result[0], result[1]
        if ok:
            if number:
                log.info("%s: succeeded on retry %d", view, number)
            return result
        if number == retries:
            return result
        retried.setdefault(view, []).append(_first_line(error))
        log.warning("%s: refresh failed (%s); retry %d of %d in %d s",
                    view, _first_line(error), number + 1, retries, wait_seconds)
        time.sleep(wait_seconds)
    return result


def _dependents(view: str, deps: dict[str, set[str]]) -> set[str]:
    """Every view that reads from `view`, directly or through other views."""
    found: set[str] = set()
    frontier = {view}
    while frontier:
        nxt = {v for v, d in deps.items() if d & frontier and v not in found}
        found |= nxt
        frontier = nxt
    return found


def _read_states(client) -> tuple[dict[str, tuple[str, str]], bool]:
    """({key: (bookmark, last_full_rebuild)} as text, usable): every bookmark row of
    mart_refresh_state, read once at the start of the run. usable is False when the
    table (or its last_full_rebuild column, 07a) is missing: nothing can be skipped then."""
    columns = {row[0] for row in client.query(
        "SELECT name FROM system.columns WHERE database = currentDatabase() AND table = %(t)s",
        parameters={"t": STATE_TABLE},
    ).result_rows}
    if not {"mart", "bookmark", "last_full_rebuild"} <= columns:
        return {}, False
    rows = client.query(
        f"SELECT mart, toString(bookmark), toString(last_full_rebuild) FROM {_quote_identifier(STATE_TABLE)} FINAL"
    ).result_rows
    return {key: (bookmark, last_full) for key, bookmark, last_full in rows}, True


def _view_inputs(client, selects: dict[str, str], targets: dict[str, str | None]) -> dict[str, dict]:
    """Per view, from its SELECT: the tables it reads that carry _ingested_at
    ('checked'), the ones that don't ('unchecked'), and whether it uses the
    current time ('time'). Other views' target tables are left out: the run
    order and the upstream rules cover those."""
    objects = dict(client.query(
        "SELECT name, engine FROM system.tables WHERE database = currentDatabase()"
    ).result_rows)
    ingested = {row[0] for row in client.query(
        "SELECT table FROM system.columns WHERE database = currentDatabase() AND name = '_ingested_at'"
    ).result_rows}
    target_names = {target for target in targets.values() if target}
    inputs = {}
    for view, select in selects.items():
        checked, unchecked = set(), set()
        for name, engine in objects.items():
            if name == view or name in target_names or engine == "MaterializedView":
                continue
            if _mentions(select, name):
                (checked if name in ingested else unchecked).add(name)
        inputs[view] = {
            "checked": checked,
            "unchecked": unchecked,
            "time": _TIME_FUNCTION.search(_REFRESHED_AT_STAMP.sub("", select)) is not None,
        }
    return inputs


def _has_rows_since(client, table: str, bookmark: str, lookback_minutes: int, cache: dict) -> bool:
    """Has `table` rows written after bookmark - lookback? One LIMIT 1 query, which
    the table's min-max index on _ingested_at answers from the index alone when
    the answer is no. Cached for the run (views mostly share a bookmark)."""
    key = (table, bookmark)
    if key not in cache:
        cache[key] = bool(client.query(
            f"SELECT 1 FROM {_quote_identifier(table)} "
            f"WHERE _ingested_at > toDateTime64(%(bookmark)s, 3) - INTERVAL {int(lookback_minutes)} MINUTE LIMIT 1",
            parameters={"bookmark": bookmark},
        ).result_rows)
    return cache[key]


def _refresh_reason(client, view: str, info: dict, upstream: set[str], changed: set[str],
                    states: dict, upper: str, options: dict, cache: dict) -> str | None:
    """Why `view` must be refreshed in this run, or None when it can be skipped."""
    if view not in states:
        return "no bookmark yet"
    bookmark, last_full = states[view]
    hours = options.get("full_rebuild_hours") or 0
    if hours and older_than(last_full, upper, hours):
        return f"last full refresh ({last_full}) older than {hours} h"
    if info["time"]:
        return "its query uses the current time"
    if info["unchecked"]:
        return f"reads tables without _ingested_at: {', '.join(sorted(info['unchecked']))}"
    refreshed_now = sorted(upstream & changed)
    if refreshed_now:
        return f"{', '.join(refreshed_now)} refreshed in this run"
    missed = sorted(u for u in upstream if u not in states or states[u][0] > bookmark)
    if missed:
        return f"missed an earlier refresh of {', '.join(missed)}"
    try:
        new = [table for table in sorted(info["checked"])
               if _has_rows_since(client, table, bookmark, options.get("lookback_minutes", DEFAULT_LOOKBACK_MINUTES), cache)]
    except Exception as exc:  # noqa: BLE001 -- can't tell, so refresh
        return f"could not check its tables ({exc})"
    if new:
        return f"new rows in {', '.join(new)}"
    return None


def _refresh_daywise(client, view: str, mart, timeout_minutes: int, poll_seconds: int,
                     options: dict) -> tuple[bool, str, dict | None]:
    """(succeeded, error, summary) for one day-wise mart; summary None = its
    day-wise objects are missing and the caller refreshes the view in full."""
    problems = check_objects(client, mart)
    if problems:
        log.warning("%s: listed in '%s' but not ready for day-wise refresh (%s); refreshing the view in full",
                    mart.table, DAYWISE_MARTS_VARIABLE, "; ".join(problems))
        return True, "", None
    # A refresh of its view started by hand would swap the table under us: let it finish first.
    _wait_until_idle(client, view, time.monotonic() + timeout_minutes * 60, poll_seconds)
    try:
        result = run_mart(client, mart, **options)
    except Exception as exc:  # noqa: BLE001 -- a failed mart is reported like a failed view
        log.exception("%s: day-wise refresh failed; its bookmark is unchanged", mart.table)
        return False, f"day-wise refresh of {mart.table}: {exc}", {"mode": "failed"}
    return True, "", _daywise_summary(result)


def refresh_all(client, *, timeout_minutes: int, poll_seconds: int,
                daywise: dict | None = None, options: dict | None = None,
                skip_unchanged: bool = False, retries: int = 0,
                retry_wait_seconds: int = DEFAULT_RETRY_WAIT_SECONDS) -> dict:
    """One run: every refreshable view of the database, dependencies first. Views
    in `daywise` ({view: DaywiseMart}) refresh their mart day by day; with
    skip_unchanged, any other view is skipped when nothing it reads changed. A
    failed refresh is tried again up to `retries` times, retry_wait_seconds apart.
    options: force_full, max_days, lookback_minutes, full_rebuild_hours."""
    daywise = daywise or {}
    options = options or {}
    force_full = bool(options.get("force_full"))
    database = client.query("SELECT currentDatabase()").result_rows[0][0]
    rows = client.query(
        """
        SELECT r.view, t.create_table_query, t.as_select
        FROM system.view_refreshes AS r
        INNER JOIN system.tables AS t ON t.database = r.database AND t.name = r.view
        WHERE r.database = currentDatabase()
        """
    ).result_rows
    views = {view: query for view, query, _ in rows}
    selects = {view: select for view, _, select in rows}
    if not views:
        log.warning("No refreshable materialized views in database '%s'; nothing to do.", database)
        return {"database": database, "refreshed": [], "unchanged": [], "failed": {}, "skipped": [],
                "daywise": {}, "reasons": {}, "retried": {}}
    missing = sorted(set(daywise) - set(views))
    if missing:
        log.warning("Day-wise marts whose materialized view is not in '%s', not refreshed: %s",
                    database, [daywise[view].table for view in missing])

    deps = _dependencies(views)
    order = _refresh_order(deps)
    targets = {view: _to_target(query) for view, query in views.items()}
    states, states_usable = _read_states(client)
    if not states_usable:
        log.warning("%s is missing or has no last_full_rebuild column (run 07 / 07a): no view can be "
                    "skipped and no bookmark is kept", STATE_TABLE)
    skipping = skip_unchanged and states_usable and not force_full
    inputs = _view_inputs(client, selects, targets) if skipping else {}

    log.info("Database '%s': %d views, refresh order:", database, len(order))
    for position, view in enumerate(order, 1):
        how = "  [day-wise]" if view in daywise else ""
        log.info("  %2d. %s%s%s", position, view, how,
                 f"  (after {', '.join(sorted(deps[view]))})" if deps[view] else "")

    refreshed: list[str] = []
    unchanged: list[str] = []
    failed: dict[str, str] = {}
    skipped: set[str] = set()
    changed: set[str] = set()   # views whose table was rebuilt (in full or some days) in this run
    reasons: dict[str, str] = {}
    daywise_results: dict[str, dict] = {}
    retried: dict[str, list[str]] = {}   # view -> first line of each error that was retried
    check_cache: dict = {}
    for position, view in enumerate(order, 1):
        if view in skipped:
            log.warning("[%d/%d] %s: skipped, it depends on a failed view", position, len(order), view)
            continue
        upper = server_now(client)
        summary = None
        if view in daywise:
            log.info("[%d/%d] %s: day-wise refresh of %s", position, len(order), view, daywise[view].table)
            ok, error, summary = _with_retries(
                view,
                lambda: _refresh_daywise(client, view, daywise[view], timeout_minutes, poll_seconds, options),
                retries, retry_wait_seconds, retried,
            )
            if summary is not None:
                daywise_results[daywise[view].table] = summary
                log.info("[%d/%d] %s: %s", position, len(order), daywise[view].table, summary)
                if ok and summary.get("mode") in ("days", "full"):
                    changed.add(view)
        if summary is None:
            reason = "forced" if force_full else None
            if skipping and reason is None:
                reason = _refresh_reason(client, view, inputs[view], deps[view], changed, states, upper,
                                         options, check_cache)
                if reason is None:
                    log.info("[%d/%d] %s: skipped, nothing it reads changed", position, len(order), view)
                    unchanged.append(view)
                    write_state_row(client, view, upper)   # keeps its last_full_rebuild
                    continue
            reasons[view] = reason or (f"{STATE_TABLE} not usable (run 07 / 07a)" if skip_unchanged
                                       else "refresh every view (mart_refresh_skip_unchanged off)")
            log.info("[%d/%d] %s: refreshing (%s)", position, len(order), view, reasons[view])
            ok, error = _with_retries(
                view, lambda: _refresh_one(client, view, timeout_minutes, poll_seconds),
                retries, retry_wait_seconds, retried,
            )
            if ok:
                changed.add(view)
        if ok:
            refreshed.append(view)
            if states_usable:
                full_now = summary is None or summary.get("mode") == "full"
                write_state_row(client, view, upper, upper if full_now else None)
        else:
            log.error("[%d/%d] %s: FAILED: %s", position, len(order), view, error)
            failed[view] = error
            skipped |= _dependents(view, deps)

    log.info("refreshed %d (day-wise %d), unchanged and skipped %d, failed %d, skipped after a failure %d, "
             "retried %d", len(refreshed), len(daywise_results), len(unchanged), len(failed), len(skipped),
             len(retried))
    if failed:
        raise AirflowFailException(
            f"Failed: {sorted(failed)}. Skipped (depend on a failed view): {sorted(skipped)}. "
            f"Errors: {failed}"
        )
    return {"database": database, "refreshed": refreshed, "unchanged": unchanged, "failed": failed,
            "skipped": sorted(skipped), "daywise": daywise_results, "reasons": reasons, "retried": retried}


with DAG(
    dag_id=DAG_ID,
    description="Refreshes the gold mart materialized views one at a time, dependencies first, after silver.",
    schedule=[SILVER_TABLES_ASSET],
    start_date=pendulum.datetime(2024, 1, 1, tz="UTC"),
    catchup=False,
    max_active_runs=1,
    default_args={
        "owner": "data-platform",
        "retries": 0,
        "executor_config": _task_pod_executor_config(),
    },
    tags=["clickhouse-analytics", "clickhouse", "silver-to-gold", "marts"],
) as dag:

    @task(execution_timeout=timedelta(hours=12))
    def refresh_marts(**context) -> dict:
        from clickhouse_utils import get_clickhouse_client

        conf = context["dag_run"].conf or {}
        client = get_clickhouse_client()
        _use_database(client)
        return refresh_all(
            client,
            timeout_minutes=_positive_int_variable(VIEW_TIMEOUT_VARIABLE, DEFAULT_VIEW_TIMEOUT_MINUTES),
            poll_seconds=_positive_int_variable(POLL_SECONDS_VARIABLE, DEFAULT_POLL_SECONDS),
            daywise=_daywise_marts_variable(),
            options={
                "force_full": bool(conf.get("full_rebuild", False)),
                "max_days": _positive_int_variable(DAYWISE_MAX_DAYS_VARIABLE, DEFAULT_MAX_DAYS),
                "lookback_minutes": _int_variable(LOOKBACK_VARIABLE, DEFAULT_LOOKBACK_MINUTES, 0),
                "full_rebuild_hours": _int_variable(FULL_REBUILD_HOURS_VARIABLE, DEFAULT_FULL_REBUILD_HOURS, 0),
            },
            skip_unchanged=_bool_variable(SKIP_UNCHANGED_VARIABLE, True),
            retries=_int_variable(RETRIES_VARIABLE, DEFAULT_RETRIES, 0),
            retry_wait_seconds=_positive_int_variable(RETRY_WAIT_VARIABLE, DEFAULT_RETRY_WAIT_SECONDS),
        )

    refresh_marts()
