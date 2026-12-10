# Health Campaign Management (HCM) v2.2 Release Notes

*Release Documentation: Health Campaign Services and DIGIT-Works services (attendance, muster-roll, expense, health-expense-calculator and the shared build changes)*

> **Release scope:** This release covers the Health Campaign Services platform from **v2.1** (released 6 August 2026), the DIGIT-Works platform from **v2.1** (released 11 September 2026), and the changes to the DIGIT core services (Digit-Core).

---

## Contents

1. [About This Release](#about-this-release)
2. [What Is New in v2.2](#what-is-new-in-v22)
3. [DIGIT Core Service Changes](#digit-core-service-changes)
4. [DIGIT Works v2.2](#digit-works-v22)

---

## About This Release

HCM v2.2 hardens the platform for security, improves the campaign setup experience for administrators working in multiple languages, and extends the campaign template and data model to support new field scenarios. In practical terms, this allows a health programme to:

- **Operate with a tighter security baseline.** This release includes security fixes across the platform.
- **Switch locale without breaking campaign uploads.** An Excel template generated in one locale can be uploaded after the user switches locale (for templates generated in v2.2 or later).
- **Pick localised values in Excel-based campaign setup.** Fixed-choice dropdowns, such as facility status and type, user roles and employment type, show localised values, so users work in their own language.
- **Plan vaccination and settlement scenarios more accurately.** A new task status and a new user action type capture vaccinated-elsewhere beneficiaries and new settlements.
- **Create Outside Household places and Transit posts from the campaign template.** Outside Household places (bus station, school etc.) and transit posts are created from their own sheet when a campaign is created or edited, so they no longer need to be added by hand. Permanent sites, including those added from the mobile app, are offered again (as Inactive) in the next campaign in the same boundary.
- **Clone campaigns more reliably.** A cloned campaign gets the source campaign's app configuration in the same order. If the template step fails, the source's screen text is still copied.

DIGIT Works v2.2 additionally allows a health programme to:

- **Pay workers correctly when attendance is corrected.** A worker whose attendance is set to zero and later restored is paid again at their saved rate, not 0.
- **Review bills where nobody attended.** The bill Excel now shows wage columns even when every worker had 0 days, so reviewers can restore days and amounts.
- **Trust the amounts on a bill.** On a bill-detail update, invalid, missing or out-of-range worker rates, and a worker total with no payable line items behind it, are rejected instead of being saved silently.
- **Build and publish from one place.** A central DIGIT-DevOps Code Build with a Trivy security gate is added next to the existing build pipeline. The shared library publishes through a dedicated Publish Library workflow.

---

## What Is New in v2.2

### For campaign administrators

- **Localised dropdowns in the campaign Excel.** Fixed-choice dropdown values (facility status and type, user roles, employment type, Active/Inactive) are shown in the user's locale. Values fall back to English until the localisation keys `<COLUMN_KEY>_<VALUE>` are seeded for that locale.
- **Locale-safe campaign uploads.** The locale is stored in the generated Excel file, so a file generated in one locale can be uploaded after the user switches locale. Files generated before v2.2 still use the locale of the upload request.
- **Outside Household places and Transit posts in the campaign template.** Outside Household and Transit entries are created from the `HCM_ADMIN_CONSOLE_OUTSIDE_HOUSEHOLD_LIST` sheet of the unified campaign template when the campaign is created or edited. Permanent sites are offered again, as Inactive, in the next campaign that covers the same boundaries.
- **Outside Household campaign types set in MDMS.** A campaign type offers Outside Household when its `HCM-PROJECT-TYPES.projectTypes` record lists `OUTSIDEHOUSEHOLD` in `deliveryMethods`, the same list the console uses for delivery strategies. The sheet also needs at least one active `HCM.OUTSIDE_HOUSEHOLD_TYPES` record.
- **Campaign clone copies the app configuration in order.** Editor pages and flow lists are copied oldest first, and the template adds any module the clone still lacks. A row that MDMS still refuses after retries is logged and skipped.
- **Cloned campaigns keep their screen text.** If the template step fails (for example on an MDMS error), the source campaign's localisation is still copied.
- **Stronger campaign user passwords.** Generated passwords are now 12-character, crypto-random and free of look-alike characters (0/O, 1/l/I), replacing the predictable `aXyz@123` pattern.
- **HRMS bulk create reports errors per row.** Employee create returns row-level errors instead of failing the whole batch.
- **Input rules tightened.** Mobile numbers must be 8 to 11 digits. Facility, site and boundary names can no longer contain special characters.

### Security fixes

- Security fixes across the Health Campaign Services.

### For integrators

- **Breaking: PGR complaints need `hierarchyType`.** Complaint create and update reject a missing or blank `hierarchyType` (`INVALID_HIERARCHY_TYPE`). A new column stores it, and complaint search can filter by it.
- **Campaign search returns boundaries only for one campaign.** The boundaries list is returned when the search targets a single campaign or sets the new request flag `includeBoundaries`. Other searches return `boundaryCount` instead.
- **Facility and project facility search exclude Outside Household sites.** Broad searches no longer return Outside Household sites. Facility and project read the Outside Household types from MDMS.
- **New inbox service.** `core-services/inbox` is added to this repository and builds on Java 17.
- **Attendance register sync.** `project-factory` and `excel-ingestion` keep attendance registers and attendees in step. This adds a migration on campaign data (`isDeleted` column and index), three new `KAFKA_ATTENDANCE_*` topics and `ATTENDANCE_*` settings.
- **Primary keys on selected service tables.**
  - `eg_service` and `eg_service_attribute_value` (service-request), `household_member` (household) and `individual_address` (individual) now have primary keys.
  - The `individual_address` key is composite.
  - In household and individual, the key is skipped with a warning if the table has NULL or duplicate ids.
  - In service-request, the migration fails if `eg_service` has rows with a NULL `id`, so check for them before deploying.
- **New Task status:** `VACCINATED_ELSEWHERE`.
- **New User Action enum:** `NEW_SETTLEMENT`.
- **Shared libraries upgraded.** `health-services-models` is upgraded to `1.0.38-SNAPSHOT` and `health-services-common` to `1.1.10-SNAPSHOT`, which uses `services-common` `2.9.1-SNAPSHOT`. Services consuming these libraries must rebuild against the new versions.
- **Faster searches.**
  - New indexes on `projectId` in the `project_address`, `project_target` and `project_document` tables, so a project search no longer scans these whole tables (e.g. from 1.6 s to 0.08 ms per query, measured with about 1M projects).
  - New indexes on `individual(mobileNumber)`, `individual(username)`, `project(projecthierarchy)` and `eg_service_attribute_value(referenceId)`.
- **Outside Household set up in MDMS.** Add `OUTSIDEHOUSEHOLD` to `deliveryMethods` in MDMS for each campaign type that needs it (e.g. POLIO) before deploying. The settings `excel.ingestion.outside.household.campaign.types` (excel-ingestion) and `CAMPAIGN_DELIVERY_CONDITION_TYPES` (project-factory) are not used; remove them if they are set.
- **Central instance support in beneficiary-idgen.** The database schema and Kafka topic are now resolved from `tenantId`, set by the new properties `is.environment.central.instance`, `state.level.tenantid.length` and `state.schema.index.position.tenantid`.
- **beneficiary-idgen dispatch fixes.** Dispatch no longer hands out more IDs than requested under concurrent load. The bulk-create consumer polls fewer records per call (`kafka.consumer.bulk.create.max.poll.records`, default 10; `kafka.consumer.bulk.create.max.poll.interval.ms`, default 600000), so large (1M+) requests are not redelivered.
- **egov-survey-services on Java 17.** The service moves from Java 8 and Spring Boot 2.2.6 to Java 17 and Spring Boot `3.2.2`.
- **HRMS employee count request body.** The count API now reads `{"RequestInfo": {...}}`. A body that is the RequestInfo itself is still accepted.
- **New optional project-factory settings.**
  - Campaign clone: `TRANSFORMED_FORM_CONFIG_NAME`, `APP_FLOW_CONFIG_NAME`, `APP_CONFIG_CLONE_SEARCH_PAGE_SIZE`, `APP_CONFIG_CLONE_CREATE_ATTEMPTS`, `APP_CONFIG_CLONE_CONFIRM_RETRIES` and `APP_CONFIG_CLONE_CONFIRM_POLL_INTERVAL_MS`.
  - Also new: `CAMPAIGN_DETACH_STALE_RESOURCES_ON_CONFIG_CHANGE`, `CAMPAIGN_KEEP_DATA_ON_OUTSIDE_HOUSEHOLD_CHANGE`, the `OUTSIDE_HOUSEHOLD_*`, `CAMPAIGN_CLONE_*` and `EXCEL_INGESTION_UPLOAD_CHECK_*` groups, and `MAPPING_FAILURE_MESSAGE_MAX_ROWS`.
  - In excel-ingestion: `excel.ingestion.clone.reuse.source.template` and `excel.ingestion.processed.file.keep.localized.enum.values`.
- **Rebuild all images.** All service, DB migration and Node images must be rebuilt because their base images changed. The Java 17 user id is unchanged (65532), but the new image is Ubuntu-based and includes a shell, so review any security policy written for the distroless image. Java 8 images run as root.

---

## DIGIT Core Service Changes

### Services touched

| Service | Change |
|---|---|
| egov-enc-service | Key-table migration for old and new DB images; Flyway uses `SCHEMA_NAME` (default `public`) |
| egov-workflow-v2 | Central-instance topic names and per-schema migration |
| egov-otp | Token table per state schema when central instance is on |
| mdms-v2 | Central-instance support (services-common 2.9.1) |
| egov-persister | Batch reliability, DB error classification, dead-letter and parking topics, consumer pause/resume |
| egov-localization | Optional and multi-module search, heap/OOM guards, async upsert |
| egov-idgen | Optional MDMS cache; sequence-name validation |
| boundary-service | Bulk API, indexes, search fixes |
| egov-user | Bulk create/search, SSO/OIDC login (`jwt_exchange`) |
| gateway | GET, form, and empty-body handling; tenantId forwarding; role check changes; anonymous MDMS search |
| pdf-service | Crash guards; function-mapping error handling; central-instance tenant handling; required config URLs |
| egov-malware-detection | Azure Blob storage option; dependency upgrades (Spring Boot 3.5.16 and others) |

Also touched: egov-pg-service, egov-accesscontrol, the tracer library (2.9.3) and the shared Java 17 runtime image. audit-service, egov-filestore, egov-indexer, egov-location, egov-url-shortening and service-request change only in their DB migration image; rebuild their `-db` images.

### Localization service changes (egov-localization)

- Optional and multi-module search, plus heap and out-of-memory guards and async upsert.
- Guards and async upsert are **off by default**. Enable them in HCM environments with the settings below.
- Async upsert uses Kafka. It creates the topics `save-localization-messages` and `localization-upsert-reply` with replication factor 1 by default; raise this in production.
- Related HCM settings:
  - `LOCALIZATION_SEARCH_MODULE_ABSENT_MAX_MESSAGES=200000`
  - `LOCALIZATION_CACHE_MAX_ENTRY_BYTES=10485760`
  - `LOCALIZATION_UPSERT_ASYNC_ENABLED=true`

### New features in core

- **egov-user:**
  - Bulk user create (`/users/v2/_create`, up to `egov.user.bulk.max`, default 100, always enabled).
  - Search by lists of usernames or mobile numbers.
  - SSO/OIDC login (`jwt_exchange`), off by default.
- **egov-persister:** One bad record no longer fails the batch; DB errors classified as duplicate, temporary, or bad; dead-letter and parking topics; consumer paused while the DB is down or read-only.
- **boundary-service:** Bulk boundary-relationship create API, published on the new topic `boundary-relationship-bulk-create-job`. The persister must load the updated `boundary-persister.yml` to save these records.
- **egov-idgen:** MDMS ID-format cache, off by default.
- **egov-malware-detection:** Azure Blob storage option.
- **egov-workflow-v2 / egov-otp / mdms-v2:** Central-instance support.

### Behaviour changes to note

- **gateway:**
  - MDMS search (`/mdms-v2/v1/_search`, `/egov-mdms-service/v1/_search`) is added to `egov.mixed-mode-endpoints-whitelist`, so it can be called without login by default.
  - Tenant propagation (`egov.gateway.tenant.propagation.enabled`) is on.
  - The default `egov.auth-service-host` changes from `http://localhost:8081/` to `http://localhost:6081/`; check your Helm value.
- **egov-persister:**
  - Kafka offset auto-commit is off, so a message can be processed again after a failure. Inserts that are not idempotent can be duplicated.
  - The producer uses `acks=all` with idempotence.
  - The topics `egov-persister-deadletter` and `egov-persister-deadletter-processed` must exist.
- **egov-user:**
  - The migration adds IdP columns to `eg_user` and a new table `eg_user_idp_details`, even when SSO is off.
  - A client that sent `isInternal=true` on the password grant is no longer trusted.
- **egov-pg-service:** in the default `log` mode, payer mobile number, username and email are masked for citizens who are not the payer. Requests are rejected only in `enforce` mode.
- **pdf-service:** no longer uses `STATE_LEVEL_TENANT_ID`.

### Configuration and properties

**HCM settings that restore current HCM behaviour (`master` defaults differ):**

- `IS_ENVIRONMENT_CENTRAL_INSTANCE=true` where central instance is used
- `LOCALIZATION_SEARCH_MODULE_ABSENT_MAX_MESSAGES=200000` (egov-localization)
- `LOCALIZATION_CACHE_MAX_ENTRY_BYTES=10485760` (egov-localization)
- `LOCALIZATION_UPSERT_ASYNC_ENABLED=true` (egov-localization)
- `IDGEN_MDMS_CACHE_TTL_MINUTES=60` (egov-idgen)
- `SPRING_KAFKA_PRODUCER_RETRIES=3` (boundary-service)
- `SPRING_KAFKA_PRODUCER_PROPERTIES_LINGER_MS=1` (boundary-service)
- `SPRING_KAFKA_PRODUCER_PROPERTIES_MAX_BLOCK_MS=15000` (boundary-service)
- `FUNCTION_MAPPING_ERROR_AS_NA=true` (pdf-service)

**New required settings:** `DATA_CONFIG_URLS` and `FORMAT_CONFIG_URLS` (pdf-service).

**New property:** `pg.search.authz.mode` (off | log | enforce; default `log`) in egov-pg-service.

**Other:** `SCHEMA_NAME` selects the Flyway schema in several DB images. In egov-enc-service it defaults to `public`. In egov-otp, egov-workflow-v2 and mdms-v2 it is a comma-separated list, with one migration run per schema; when it is not set, the schema in `DB_URL` is used.

### Migrations and database changes

- **SQL migrations:**
  - egov-user: `V20260310120000__alter_eg_user_create_idp_details_tables.sql`
  - boundary-service: `V20260616120000__boundary_relationship_search_indexes.sql`
  - egov-enc-service: `V20180607185601__eg_enc.sql` is removed and replaced by `V20250519185601__eg_enc.sql` (`CREATE ... IF NOT EXISTS`). A new `afterMigrate.sql` records the removed version as applied, so an older enc DB image does not re-run its `DROP TABLE`. Use only the new enc DB image.
- **migrate.sh:** Changed in enc-service, workflow-v2, otp, and mdms-v2. In workflow-v2, otp and mdms-v2, with no `SCHEMA_NAME`, the `DB_URL` schema is kept, matching master. In enc-service, with no `SCHEMA_NAME` and no `currentSchema` in `DB_URL`, Flyway uses `public`.
- **DB base image:** Moved to `egovio/flyway:11.14.1-postgres`, referenced by tag rather than digest. This removes a vulnerable PostgreSQL driver.

### Security fixes

- Security fixes across the DIGIT core services.

---

## DIGIT Works v2.2

*Release Documentation: DIGIT-Works services for Health Campaign Management (attendance, muster-roll, expense, health-expense-calculator), plus search and build changes across DIGIT-Works*

DIGIT Works v2.2 hardens the platform for security, makes worker payments correct when attendance changes after a bill is generated, and adds the central DIGIT-DevOps build and library release pipelines.

### For campaign and payment administrators

- **Wage columns on zero-attendance bills.** The bill Excel builds per-day wage columns from the bill's own rate snapshot, prefilled with each worker's saved rate. Before, the sheet had no wage columns when no worker had attended. One-time and per-period heads keep the old rule, so they cannot be paid twice.
- **Saved worker rates survive attendance changes.** The calculator now stores each worker's rate on the bill (`rateBreakup`). Setting attendance to zero no longer overwrites the rate, so restoring attendance pays the correct amount. Bills created before this release take their rates from MDMS instead of showing 0.
- **Corrected amounts are kept.** An amount corrected through a whole-bill update is no longer reverted on the next Excel round trip.
- **Clearer errors in the bill Excel.** A blank or text rate cell is reported as a row error instead of being read as 0.
- **Rate checks on every bill-detail update.** Rates are checked on every bill-detail update, including bills without a project type; the MDMS rate limits still apply only when the bill has a project type. Only rates the user actually changed are judged, so a stored value outside the current limits no longer locks a bill out of approval.
- **Payment editor saves no longer wipe line items.** An empty line-item list sent by a PAYMENT_EDITOR or PAYMENT_REVIEWER no longer deletes the saved rows.

### Security fixes

- Security fixes across the DIGIT Works services.

### For integrators

- **Shared libraries upgraded.** `works-services-common` is upgraded to `1.2.0-SNAPSHOT`, `health-services-models` to `1.0.38-SNAPSHOT`, `health-services-common` to `1.1.10-SNAPSHOT` (attendance) and `services-common` to `2.9.1-SNAPSHOT`. `works-services-common` moves to `tracer` `2.9.3-SNAPSHOT`, which the services already used. Services consuming these libraries must rebuild against the new versions.
- **works-services-common builds again.** `1.2.0-SNAPSHOT` restores the expense, contract and muster-roll models of 1.1.0. These had been broken by merge-conflict markers and by code copied in from health-expense-calculator. The version also carries the Tomcat pin.
- **Rate snapshot on bill details.** `health-expense-calculator` writes each worker's rate to `billDetail.additionalDetails.rateBreakup`, alongside `attendance`, `noOfDaysWorked` and `individualId`. Clients that update `additionalDetails` must keep these keys. The calculator no longer overwrites `additionalDetails`, which used to drop `attendance` and `individualId`.
- **New expense error codes.** `EG_EXPENSE_TEMPLATE_INVALID_RATE` is returned for an invalid rate in the bill Excel. `EG_EXPENSE_AMOUNT_WITHOUT_LINE_ITEMS` is returned for a positive bill-detail total with no line items behind it.
- **Search sort behaviour.** An unsupported `sortBy` in muster-roll, measurement-registry, wms or mukta-ifix-adapter search no longer fails or reaches SQL. It falls back to sorting by created time.
- **Library publishing.** `works-services-common` is published to Nexus through the new Publish Library workflow, which uses the reusable DIGIT-DevOps engine. Nexus does not accept the same version twice, so each release needs a new version number.
- **Central Code Build and Trivy gate.**
  - Services can build through the DIGIT-DevOps Code Build, with options taken from `build/build-config.yml`. The existing Build Pipeline remains available.
  - On the branches listed in `TRIVY_SCAN_BRANCHES` (default: `master`), the build blocks on critical Trivy findings, and results are published to a per-service security dashboard (GitHub Pages must be enabled).
  - A promotion guard can limit which branch opens pull requests into master once `PROMOTION_SOURCE_BRANCH` is set.
- **Pipeline setup.** The new workflows need the repository secrets `BUILD_APP_CLIENT_ID` and `BUILD_APP_PRIVATE_KEY`, and the variables `TRIVY_SCAN_BRANCHES`, `BUILD_RUNNER`, `DELIVERY_MODE`, `KARGO_STAGES`, `PROMOTION_SOURCE_BRANCH` and `LIBRARY_PUBLISH_BRANCHES`.
- **Rebuild images.** Rebuild the Java 17 service images and the DB migration images of attendance, muster-roll, expense and health-expense-calculator, because their base images changed. The user id is unchanged (65532), but the new image is Ubuntu-based and includes a shell, so review any security policy written for the distroless image.

---

*Released from `master` at tag `v2.2`. Previous releases: HCM v2.1, 6 August 2026 (Health Campaign Services); DIGIT Works v2.1, 11 September 2026.*
