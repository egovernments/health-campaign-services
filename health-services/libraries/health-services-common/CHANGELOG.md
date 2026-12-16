# Change Logs

All notable changes to this module will be documented in this file.
## 1.1.10 - 2026-12-02
- Set `tomcat.version` to 10.1.62 (Spring Boot 3.2.2 ships 10.1.18, which has critical Trivy CVEs); same version the services already use. No code change.
- Upgraded `health-services-models` to 1.0.38-SNAPSHOT (Tomcat pin only).

## 1.1.9 - 2026-11-26
- Upgraded `services-common` from 2.9.0-SNAPSHOT to 2.9.1-SNAPSHOT so `MultiStateInstanceUtil.replaceSchemaPlaceholder` validates the tenantId (each dot-separated part must match `^[a-zA-Z_][a-zA-Z0-9_]{0,62}$`) before using it as a schema name, closing SQL injection through `tenantId` in central-instance mode. An invalid tenantId now raises `InvalidTenantIdFormatException` (a `RuntimeException`) in both central and non-central mode.

## 1.1.8 - 2026-10-28
- Upgraded `health-services-models` to 1.0.37-SNAPSHOT (adds `NEW_SETTLEMENT` user action enum).

## 1.1.7 - 2026-10-13
- Upgraded `health-services-models` to 1.0.36-SNAPSHOT (adds `VACCINATED_ELSEWHERE` task status).

## 1.1.3 - 2026-03-10
- Removed `DataAccessExceptionHandler` `@ControllerAdvice` as tracer 2.9.2 already handles `DataAccessException` in its `ExceptionAdvise`.
- Upgraded tracer from 2.9.0 to 2.9.2 without OTEL exclusions; consuming services manage OTEL versions via Instrumentation BOM.
- Enhanced `CommonUtils.populateErrorDetails` to handle `DataAccessException` with error code `QUERY_EXECUTION_ERROR` and error type `NON_RECOVERABLE` for create/update/delete operations.

## 1.1.0 - 2025-05-07
- Enabled tenant-specific schemas in SQL queries via query builders and placeholder replacements.
- Enhanced Redis caching to use schema-aware keys for multi-tenant isolation.
- Implemented tenant-based Kafka topic routing in message producer logic.
- Refactored repositories to require and validate tenant ID in all operations.
- Added services-common dependency.
- Updated test cases for schema-based queries and added mocks for multi-state utility support.

## 1.0.22 - 2025-06-04

* Introduced BeneficiaryIdGenService to enable integration conditionally with the Beneficiary ID Generation system.
* Search/Update for Beneficiary ID records using `/id/id_pool/_search` and `/id/id_pool/_update`.

## 1.0.21 - 2025-02-28
- Fixed populate error details bug in common utils

## 1.0.18 - 2024-08-09
- Added validateClientReferenceIdsFromDB method to GenericRepository.

## 1.0.16 - 2024-05-29
- Introduced multiple reusable functions to streamline and simplify the codebase.
- Enhanced function modularity for better maintainability and readability.
- Integrated Core 2.9LTS
- Refactored existing code to utilize new reusable functions, reducing redundancy.
- Improved overall code structure for more efficient execution and easier future modifications.
- Changed Dockerfile, base image required for Java 17.

## 1.0.12
- The exception was replaced with CustomException in the service request client.

  
## 1.0.0
- Base version
