# Dedupe

This service finds children who are registered two times in one campaign. It links the two records and changes nothing in HCM until a reviewer approves the link.

HCM does not call this service. If dedupe stops, HCM continues to work.

## Flow

1. An HCM event tells dedupe which child changed. Dedupe takes only the ids from the event.
2. After a delay, dedupe reads the current values from the HCM APIs. It stores a cleaned copy in its matching table.
3. Dedupe compares the child with children of the same project, locality and sex.
4. For each possible duplicate, dedupe stores a link with the status `PROPOSED`.
5. A reviewer approves or rejects the link.
6. After approval, the merge job writes the change with the normal HCM APIs. The phones get it with their normal download.

## What a merge changes

The record with the earliest registration stays. The other record is the duplicate.

| HCM record | Change |
|---|---|
| Doses, side effects, referrals of the duplicate | They point to the enrolment of the kept child. |
| Household member and enrolment of the duplicate | They get the extra field `mergedInto` with the `clientReferenceId` of the kept child. |
| Person record | No change. HCM can return masked names, and an update would save them. |

- **Safe to repeat:** The job reads HCM again after each run and sends only what is still different. The status becomes `MERGED` when nothing is different.
- **Late data:** If a phone with old data writes to the duplicate, the merge runs again.
- **Double dose:** The link gets `doubleDose = true` if the kept child has two given doses with the same cycle and dose number. A new dose of the kept child after the merge is checked too. Dedupe does not delete a dose.
- **Undo:** `merge_log` holds the old value of each changed record. The undo writes these values back.

## API

Both calls need a `RequestInfo` with the user. Add `?tenantId=<tenant>` to the address, because the gateway reads the tenant there. The HCM gateway fills it. The user needs the role `DEDUPE_REVIEWER`. The user sees only links in the projects where HCM has them as staff, and below these projects.

`POST /dedupe/v1/link/_search`

```json
{ "RequestInfo": {}, "status": "PROPOSED", "limit": 20, "offset": 0 }
```

`Links` has both children with their doses. `TotalCount` is the number of links with this status in the area of the user. `source` is `HCM`, or `MATCHING_TABLE` when HCM did not answer.

`POST /dedupe/v1/link/_decide`

```json
{ "RequestInfo": {}, "linkId": "<id>", "action": "APPROVE", "note": "same mother" }
```

The actions are `APPROVE`, `REJECT` and `UNDO`.

To decide many links, send `linkIds` with 1 to 100 ids in place of `linkId`. A refused link does not stop the others. Each link has its own result:

```json
{ "Results": [
  { "linkId": "<id>", "status": "MERGING" },
  { "linkId": "<id>", "code": "ALREADY_MERGED", "message": "The duplicate is already merged into another record" }
] }
```

| Status | Meaning |
|---|---|
| `PROPOSED` | A reviewer must decide. |
| `REJECTED` | Different children. The pair is not proposed again. |
| `MERGING`, `UNDOING` | The job works on the link. `reason` holds the last error. |
| `MERGED`, `UNDONE` | HCM has the change. |
| `BLOCKED` | The duplicate is the head of a household with other members. A person must first correct the household. |

## Install

1. Create a database, or use a schema of an existing one. The service creates the schema `dedupe` and the extension `fuzzystrmatch`.
2. Set the properties in the table.
3. Give the Kubernetes service of dedupe the annotation `zuul/route-path: dedupe`. Restart the gateway, so that it finds the route.
4. Add the records in `setup/access-control.json` to MDMS. Each key is a schema code. Replace `<tenant>`. If an action id is in use, take a free id in both lists.
5. Add the messages in `setup/localization.json` with the localization service. Replace `<tenant>` and `<locale>`.
6. Give the role `DEDUPE_REVIEWER` to the reviewers. Add each reviewer to the staff of the project of their area.
7. Use a console build that has the module `health-dedupe`.
8. Set `egov.downsync.changed.family.enabled=true` in `referralmanagement`, or use its matview flow. Without this, a moved dose can stay away from a phone that already has the family.
9. Use a phone app that knows the field `mergedInto`. An older app shows the duplicate without doses.
10. Change the dashboards. See the next section.

### Dashboards

A merge moves a dose and does not add one. The dose counts stay correct without a change.

The member index has one entry for each registered child, also for a merged one. The transformer copies `mergedInto` into this index. Add an alias that leaves out the merged children:

```
POST _aliases
{ "actions": [ { "add": {
  "index": "household-member-index-v1", "alias": "household-member-active-v1",
  "filter": { "bool": { "must_not": { "exists": { "field": "Data.additionalDetails.mergedInto" } } } }
} } ] }
```

Then set `indexName` to the alias in each chart that counts children from the member index. The queries stay the same. Do this only if your transformer version writes a member index.

### Messages to families

The notification service needs no change. It sends a message for a new dose only, and a merge does not make a new dose.

| Property | Use |
|---|---|
| `spring.datasource.*` | Database of this service. The URL needs `currentSchema=dedupe,public`. |
| `spring.kafka.bootstrap-servers` | Kafka of HCM. |
| `dedupe.host.*` | Addresses of the services `individual`, `household`, `project` and `referralmanagement`. |
| `dedupe.service-user.*` | The HCM user that dedupe acts as. It needs a role that reads names without a mask. |
| `dedupe.detect.birth-date-window-days` | Largest difference between birth dates. Default: 365. |
| `dedupe.detect.min-name-score` | Smallest name score for a link. Default: 0.6. |

The first start reads only new events. Children from before the install are compared when they change.

## Limits of this version

- It compares children only in the same project and the same locality.
- It does not compare a child without a birth date.
- It does not change the member count of the household of the duplicate.

## Name rule

`NameCleaner.java` cleans the names. The SQL function `name_score` compares them. The phone app has the same rule in `digit_crud_bloc`. Both sides pass the cases in `src/test/resources/name-rule-cases.csv`. Change both sides together.

## Tests

The flow tests use a real PostgreSQL and a fake HCM. They delete all data in the database, so use a throwaway one. Without the variable, Maven skips them.

```
docker run -d -p 5432:5432 -e POSTGRES_PASSWORD=postgres postgres:14-alpine
DEDUPE_TEST_DB_URL="jdbc:postgresql://localhost:5432/postgres?currentSchema=dedupe,public" mvn test
```
