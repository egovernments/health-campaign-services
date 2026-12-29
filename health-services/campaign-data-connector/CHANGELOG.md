# Changelog
All notable changes to this module will be documented in this file.

## 1.0.0 - 2026-12-29

- First version: counts campaign data in ClickHouse and sends the totals to an outside system chosen by config (`DHIS2` or `REST`).
- Preview, test send, live send, retry, undo and read-back, with every value and answer kept in Postgres.
- One config folder per campaign, with its target, period type and the indicators it sends.
- Daily scheduler call (`POST /v1/runs/due`). Two campaigns can't overwrite each other in the target.
- A campaign can be paused; an undo pauses it too.
