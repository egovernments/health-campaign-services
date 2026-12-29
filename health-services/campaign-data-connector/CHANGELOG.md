# Changelog
All notable changes to this module will be documented in this file.

## 1.0.0 - 2026-12-29

- First version: counts campaign data in ClickHouse and sends the totals to an outside system chosen by config (`DHIS2` or `REST`).
- Preview, test send, live send, retry, undo and read-back, with every value and answer kept in Postgres.
- Daily scheduler call (`POST /v1/runs/due`); every campaign is on unless it is paused.
