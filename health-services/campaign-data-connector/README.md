# campaign-data-connector

Counts campaign data in ClickHouse and sends the totals to an outside system. Which system, and its address, codes and format, is chosen by config: `DHIS2` is built in, and `REST` fits other systems that take JSON. The code knows no country, campaign, project type, table or target code, and `NoCountryInCodeTest` keeps it that way.

## One run
1. Count every indicator per boundary and time bucket, one query per source (`IndicatorReader`)
2. Fill in zeros and running totals (`Aggregator`), then check the rules (`RuleValidator`)
3. Boundary → the target's code, bucket → period, indicator → the target's code (`Placement`)
4. Test send: the target checks the values and saves nothing
5. Send in chunks, then read back and compare if the target can be read

Every value, issue and answer is kept in Postgres. Only one run per profile can go on at a time.

## Config
Read from `CONFIG_DIR`. In the `configs` repo it is `health/campaign-data-connector/`:

- `campaign-table.yml`: the table that lists campaigns and their dates
- `packs/<pack>/`: how each KPI is counted (`sources.yml`, `indicators.yml`, `validation-rules.yml`), shared by campaigns
- `campaigns/<folder>/`: one folder per campaign with `profile.yml`, `boundary-mapping.csv`, `indicator-mapping.csv`, and any pack file with only the differences. The folder's name is the profile id

Only the indicators listed in `indicator-mapping.csv` are sent. A mistake switches off only that campaign. It is logged at startup and shown by `GET /v1/profiles`.

### Add a campaign
1. Copy `campaigns/sample-bednet`, name it after the campaign number, fill in the three files, and leave `enabled: false`.
2. If the target is new, set `<credentials>_USERNAME` and `<credentials>_PASSWORD` (or `<credentials>_TOKEN`) in the environment.
3. Restart, then call `GET /v1/profiles/<folder>/check`. It shows the campaign's dates, the period each total goes to, and what answered at the other end.
4. Start a `PREVIEW`, then a `DRY_RUN`, and read the issues.
5. Set `enabled: true`, restart. From then on it is sent when it is due, also when the campaign is already over.

### Periods
DHIS2 keeps a number under a period such as `202611`, not under campaign dates. `time.periodType` must be the period type of the data set: DHIS2 itself accepts any other without a warning. `time.bucket` decides which period a total goes to:

- `WHOLE_CAMPAIGN`: one total, in the period the campaign starts in
- `BY_CYCLE`: one total per cycle, in the period the cycle starts in. Two cycles that start in the same period need their own codes: use the `bucket` column of `indicator-mapping.csv`. Otherwise the second is not sent and is reported as `SAME_PLACE`
- `BY_PERIOD`: split by the date of the visit

### Several campaigns in one DHIS2
DHIS2 keeps one number per data element, period, org unit and option combos, so two campaigns in the same facility and month need something that tells them apart:

- Best: a category "Campaign" on the data set, with one option per campaign. Put the id of the campaign's option combo in `target.options.attributeOptionCombo`
- Or: other data elements in the campaign's `indicator-mapping.csv`

Without either, the second campaign is not sent, and a `PREVIEW` already shows it under `wouldOverwrite`. The service only knows about values it sent itself.

### Send to another system
Only config, if the system takes JSON over HTTP with a password or token login. Set `target.type: REST` and describe its format:

```yaml
target:
  type: REST
  baseUrl: https://example.org/api
  credentials: EXAMPLE              # EXAMPLE_TOKEN, or EXAMPLE_USERNAME and EXAMPLE_PASSWORD
  options:
    send: { method: POST, path: /reports }
    undo: { method: DELETE, path: /reports }        # optional, also testSend and check
    body: { source: HCM, reports: "{items}" }       # optional; "{item}" sends one request per value
    item: { site: "{boundary}", what: "{indicator}", from: "{periodStart}", count: "{value}" }
    accepted: { field: status, equals: OK }         # optional; without it any 2xx answer is fine
    problems: errors                                # optional; where the answer lists rejected values
```

- Placeholders: `value`, `boundary`, `indicator` (the target's codes), `ourBoundary`, `ourIndicator`, `campaign`, `tenant`, `bucket`, `period`, `periodStart`, `periodEnd`, and `boundary.<column>` or `indicator.<column>` for extra columns of the mapping files
- Also optional: `headers`, `tokenHeader`, `tokenPrefix`
- Sending the same values again must overwrite them, because a retry does that
- Not covered: reading values back to compare, OAuth logins, and formats other than JSON. Those need a class for `TargetSystem` and one for `TargetFactory`; `dhis2/` is the example

## API
Under `/campaign-data-connector/v1`, with the header `X-Tenant-ID`. **There is no login**: keep it inside the cluster.

- `POST /runs` `{profileId, mode, buckets}`: mode is `PREVIEW`, `DRY_RUN` or `LIVE`
- `POST /runs/due`: the daily call from the scheduler; starts whatever is due
- `GET /runs`, `GET /runs/{id}`, `/runs/{id}/values`, `/runs/{id}/issues`, `/runs/{id}/compare`
- `POST /runs/{id}/retry`: sends again only what didn't go through. Only for a run that has sent something
- `POST /runs/{id}/undo`: deletes what the run sent, if the target has an undo, and pauses the campaign so the schedule doesn't send it again. Older values don't come back
- `GET /profiles`, `GET /profiles/{id}/check`
- `POST /profiles/{id}/pause` `{pausedBy}` switches a campaign off, `DELETE` switches it on again

## Settings
`CONFIG_DIR`, `CLICKHOUSE_URL`, `CLICKHOUSE_DATABASE`, `CLICKHOUSE_USERNAME`, `CLICKHOUSE_PASSWORD`, `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, and each target's login. A read-only ClickHouse user is enough.

## Run it locally
Create the tables with `src/main/resources/db/migration/main/*.sql` (in the cluster the `-db` image does it), set the variables above and start `CampaignDataConnectorApplication`.

## Tests
`src/test/docker/test.sh` runs everything and needs only Docker. A plain `mvn test` (Java 25) skips the tests that need ClickHouse and Postgres.
