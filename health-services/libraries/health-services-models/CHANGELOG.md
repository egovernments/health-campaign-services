All notable changes to this module will be documented in this file.

## 1.0.38 - 2026-12-02

- Pinned Tomcat (`tomcat-embed-core`, `-el`, `-websocket`) to 10.1.62; `tracer` brought 10.1.18, which has critical Trivy CVEs. No code change.

## 1.0.37 - 2026-10-28

- Added NEW_SETTLEMENT in userAction Enum for user location capture . 

## 1.0.36 - 2026-10-13

- Added VACCINATED_ELSEWHERE in TaskStatus Enum for project tasks

## 1.0.30 - 2026-02-11

- Added projectId field to Referral model for project tracking

## 1.0.28 - 2025-07-23

- updated generated beneficiary id model

## 1.0.27 - 2025-04-08
- Added Service request models
- Added Relationship model and added for HouseholdMember
- Added field individualClientReferenceId for Individual Identifier
- Added models for beneficiary-idgen

## 1.0.26 - 2025-03-04
- Added INELIGIBLE in TaskStatus Enum for project tasks

## 1.0.25 - 2025-01-03
- Added BeneficiaryType Enum and update in ProjectType, Target models
- Added HouseHoldType Enum and added in Household, HouseholdSearch models
- Added DownsyncCLFHousehold, DownsyncCLFHouseholdResponse, HouseholdMemberMap
- Updated DownsyncCriteria to include householdId

## 1.0.21 - 2024-08-07
- Added UserActionEnum, UserAction Entities, TaskStatus enum
- Added isCascadingProjectDateUpdate in ProjectRequest model
- Removed status field from EgovModel 


## 1.0.20 - 2024-05-29
- Added EgovModel, EgovSearchModel, EgovOfflineModel, EgovOfflineSearchModel
- Updated Lombok to 1.18.22 for SuperBuilder annotation support.
- Upgraded to 2.9 LTS
- Changed Dockerfile, base image required for Java 17.

## 1.0.19 - 2024-02-26
- Updated project staff search to accept a list of staffIds
- Added senderId and receiverId fields to stock information.

## 1.0.18 - 2024-02-13
- Adding user uuid in individual search

## 1.0.11 - 2023-11-15
- Client reference id added for member of household
- revert of household search change

## 1.0.10
- Downsync models added
- Boundarycode changed to localityCode in household search

## 1.0.9
- stock models updated with sender and receiver information fields.

  
## 1.0.0
- Base version
