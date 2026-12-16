import { RequestInfo, withUserInfo } from "../config/models/requestInfoSchema";
import { CampaignNumber, TenantId } from "../config/models/brandedTypes";
import { logger } from './logger';
import { getSheetDataCount, forEachSheetDataPage, getSheetFetchPageSize } from './excelIngestionUtils';
import { searchProjectTypeCampaignService } from '../service/campaignManageService';
import { getRelatedDataWithCampaign, getMappingDataRelatedToCampaign, prepareProcessesInDb, getRelatedDataWithUniqueIdentifiers, checkCampaignDataCompletionStatus, throwError, getCurrentProcesses, pollUntilCount, pollUntilCountFn, deleteCampaignDataFailedAndInvalid, markSiteLinkWorkerUpdatesFailed, markSiteLinkWorkerUpdatesFailedBySite, markSiteLinkWorkerUpdatesDone, resetFailedSiteLinkWorkerUpdates, markSiteLinksToCreateAgain } from './genericUtils';
import { produceModifiedMessages } from '../kafka/Producer';
import { dataRowStatuses, mappingStatuses, usageColumnStatus, campaignStatuses, allProcesses, processStatuses, additionalDetailKeys, sheetValidationStatuses, errorCodes, errorModules, httpStatusCodes, campaignDataRowFields, sheetDataRowStatuses, outsideHouseholdFacilityFields } from '../config/constants';
import { searchMDMSDataViaV2Api, searchBoundaryRelationshipData } from '../api/coreApis';
import { populateBoundariesRecursively, getLocalizedName, enrichAndPersistCampaignWithError, enrichAndPersistCampaignForCreateViaFlow2, userCredGeneration, markAllToCreateResourcesAsCompleted } from './campaignUtils';
import { getLocalisationModuleName } from './localisationUtils';
import Localisation from '../controllers/localisationController/localisation.controller';
import { enrichProjectDetailsFromCampaignDetails } from './transforms/projectTypeUtils';
import { confirmProjectParentCreation } from '../api/campaignApis';
import { httpRequest } from './request';
import { fetchProjectsWithBoundaryCodeAndReferenceId } from './onGoingCampaignUpdateUtils';
import { v4 as uuidv4 } from 'uuid';
import config from '../config';
import { sendCampaignFailureMessage } from './campaignFailureHandler';
import { triggerUserCredentialEmailFlow } from './mailUtils';
import { runMappingReconciler } from './mappingReconciler';
import { fetchExistingUsersByPhone, selectReconcilableUserRows } from './userBatchHandler';
import { outsideHouseholdLinkAdditionalFields, sameOutsideHouseholdLinkFields } from './outsideHouseholdLinkFields';
import { linksNeedingWorkerUpdate, updateLinkWorkers, duplicateLinkGroups, duplicateLinkFailures, distinctLinks, LinkWorkerUpdateFailure } from './outsideHouseholdLinkWorkerUpdate';
import { OUTSIDE_HOUSEHOLD_DELIVERY_METHOD, normalizeDeliveryMethodCode } from './deliveryMethodUtils';

/**
 * Helper function to get localized sheet name and trim to 31 characters
 */
function getLocalizedSheetName(sheetName: string, localizationMap: Record<string, string>): string {
    const localizedName = getLocalizedName(sheetName, localizationMap);
    // Excel sheet names have a 31 character limit
    return localizedName.substring(0, 31);
}

/**
 * Fetch localization data for hierarchy and admin schemas
 */
async function fetchLocalizationData(tenantId: string, campaignId: string, locale: string = 'en_IN'): Promise<Record<string, string>> {
    try {
        // Get campaign details to fetch hierarchy type
        const campaignResponse = await searchProjectTypeCampaignService({
            tenantId,
            ids: [campaignId]
        });
        const campaignDetails = campaignResponse?.CampaignDetails?.[0];

        if (!campaignDetails) {
            logger.warn('Campaign not found, using empty localization map');
            return {};
        }

        const hierarchyType = campaignDetails.hierarchyType;
        const localisationController = Localisation.getInstance();

        const hierarchyModuleName = getLocalisationModuleName(hierarchyType);
        logger.info(`Fetching localization for hierarchy module: ${hierarchyModuleName}`);
        const hierarchyLocalization = await localisationController.getLocalisedData(
            hierarchyModuleName,
            locale,
            tenantId,
            false
        );

        const adminModuleName = 'hcm-admin-schemas';
        logger.info(`Fetching localization for admin module: ${adminModuleName}`);
        const adminLocalization = await localisationController.getLocalisedData(
            adminModuleName,
            locale,
            tenantId,
            false
        );

        const localizationMap = {
            ...hierarchyLocalization,
            ...adminLocalization
        };
        
        logger.info(`Fetched localization map with ${Object.keys(localizationMap).length} entries`);
        return localizationMap;
        
    } catch (error) {
        logger.error('Error fetching localization data:', error);
        throw error;
    }
}

// Resolve the RequestInfo for background resource creation: keep a real userInfo, else stamp the campaign creator, else leave it for the downstream userInfo guard.
export function resolveCreationRequestInfo(requestInfo: RequestInfo | undefined, campaignCreatedBy: string | undefined, tenantId: string): RequestInfo {
    if (requestInfo?.userInfo?.uuid) {
        return requestInfo;
    }
    if (campaignCreatedBy) {
        return withUserInfo(requestInfo ?? ({} as RequestInfo), { uuid: campaignCreatedBy, tenantId });
    }
    return requestInfo ?? ({} as RequestInfo);
}

/**
 * Handler for HCM processing result messages from excel-ingestion service
 * This handler receives the ProcessResource object after Excel processing is complete
 * @param messageObject - The ProcessResource object from excel-ingestion service
 */
/** The error a campaign fails with when excel-ingestion could not process its file: excel-ingestion's code and message. */
export function processingFailure(messageObject: any): any {
    const details = messageObject?.additionalDetails || {};
    const failure: any = new Error(details.errorMessage || `Excel ingestion processing failed with status: ${messageObject?.status}`);
    failure.status = httpStatusCodes.badRequest;
    failure.code = details.errorCode || errorCodes.processingFailed;
    failure.description = `Excel ingestion processing failed with status: ${messageObject?.status}`;
    logger.error(`Excel ingestion processing failed for ${messageObject?.referenceId}: ${failure.code} - ${failure.message}`);
    return failure;
}

export async function handleProcessingResult(messageObject: any) {
    try {
        logger.info('=== HCM PROCESSING RESULT RECEIVED ===');

        logger.info(`Processing ID: ${messageObject.id}`);
        logger.info(`Tenant ID: ${messageObject.tenantId}`);
        logger.info(`Processing Type: ${messageObject.type}`);
        logger.info(`Status: ${messageObject.status}`);

        if (!messageObject.additionalDetails) {
            logger.warn('No additional details found in message object - cannot validate processing status');
            return;
        }

        const validationStatus = messageObject?.additionalDetails?.validationStatus;
        const totalRowsProcessed = messageObject?.additionalDetails?.totalRowsProcessed || 0;
        const totalErrors = messageObject?.additionalDetails?.totalErrors || 0;
        var createdByEmail = null;
        const locale = messageObject.locale || config.localisation.defaultLocale;

        logger.info(`Validation Status: ${validationStatus}`);
        logger.info(`Total Rows Processed: ${totalRowsProcessed}`);
        logger.info(`Total Errors: ${totalErrors}`);

        // attendanceRegister uploads carry campaignId in additionalDetails; everything else uses referenceId.
        const referenceType = messageObject.referenceType;
        const campaignId = referenceType === 'attendanceRegister'
            ? messageObject?.additionalDetails?.campaignId
            : messageObject.referenceId;

        if (!campaignId) {
            logger.error(`Cannot resolve campaignId from message: referenceType=${referenceType}, referenceId=${messageObject.referenceId}`);
            return;
        }
        logger.info(`Resolved campaignId: ${campaignId} (referenceType: ${referenceType})`);

        logger.info('=== FETCHING CAMPAIGN DETAILS ===');
        const campaignSearchCriteria = {
            tenantId: messageObject.tenantId,
            ids: [campaignId]
        };
        const campaignResponse = await searchProjectTypeCampaignService(campaignSearchCriteria);
        const campaignDetails = campaignResponse?.CampaignDetails?.[0];

                if (!campaignDetails) {
                    logger.error(`No campaign found with campaignId: ${campaignId}`);
                    return;
                }
        
        const campaignCreatedBy = campaignDetails?.auditDetails?.createdBy;
                if (campaignCreatedBy) {
                    const searchUrl = config.host.healthIndividualHost + config.paths.healthIndividualSearch;
                    const params = {
                        limit: 1,
                        offset: 0,
                        tenantId: messageObject.tenantId,
                    };
                    // The processing message carries the RequestInfo; use it when it has a userInfo,
                    // otherwise fall back to one built from the campaign creator uuid.
                    const searchBody = {
                        RequestInfo: messageObject?.requestInfo?.userInfo
                            ? messageObject.requestInfo
                            : { ...(messageObject?.requestInfo ?? {}), userInfo: { uuid: campaignCreatedBy } },
                        Individual: {
                            type: "EMPLOYEE",
                            userUuid: [campaignCreatedBy],
                        },
                    };
                    
                    try {
                        logger.info(`Making individual search call for userUuid: ${campaignCreatedBy}`);
                        const individualResponse = await httpRequest(
                            searchUrl,
                            searchBody,
                            params,
                            undefined,
                            undefined,
                            undefined,
                            undefined,
                            true
                        );
                        if (individualResponse?.Individual?.length > 0) {
                             createdByEmail =  individualResponse.Individual[0]?.email;
                            logger.info(`Individual email found for userUuid: ${campaignCreatedBy}`);
                        }
                    } catch (searchError) {
                        logger.error(`Error in individual search call for userUuid ${campaignCreatedBy}:`, searchError);
                    }
                } else {
                    logger.warn('campaignCreatedBy is not available, skipping individual search call.');
                }

                logger.info(`Found campaign: ${campaignDetails.campaignName} (${campaignDetails.id})`);
        if(campaignDetails.status === campaignStatuses.failed){
            logger.warn('Campaign is already marked as failed, skipping further processing');
            return;
        }

        // Clean up failed/invalid user rows from prior attempts on same-campaign re-upload.
        // Use a positive check: only run for known user-data upload types ('user-microplan-ingestion'
        // or the unified console template whose type name contains 'unified').
        // Attendance register uploads (type contains 'attendance') must never trigger this cleanup
        // even when they arrive with referenceType='campaign' (legacy path in the AR processor).
        const messageType = String(messageObject.type || '').toLowerCase();
        const isUserOrUnifiedUpload =
            messageType.includes('user') || messageType.includes('unified');
        if (isUserOrUnifiedUpload) {
            try {
                await deleteCampaignDataFailedAndInvalid(campaignDetails.campaignNumber, 'user', messageObject.tenantId);
            } catch (cleanupError) {
                logger.error(`Failed to clean up prior failed/invalid rows:`, cleanupError);
                throw cleanupError;
            }
        }

        let parentCampaign = null;
        if (campaignDetails.parentId) {
            logger.info(`Fetching parent campaign with ID: ${campaignDetails.parentId}`);
            try {
                const parentCampaignResponse = await searchProjectTypeCampaignService({
                    tenantId: messageObject.tenantId,
                    ids: [campaignDetails.parentId]
                });
                parentCampaign = parentCampaignResponse?.CampaignDetails?.[0];
                if (parentCampaign) {
                    logger.info(`Found parent campaign: ${parentCampaign.campaignName}`);
                } else {
                    throw new Error(`Parent campaign not found with ID: ${campaignDetails.parentId}`);
                }
            } catch (error) {
                logger.error(`Error fetching parent campaign: ${error}`);
                throw error;
            }
        }
        
        const boundarySheetStatus = messageObject?.additionalDetails?.[additionalDetailKeys.boundarySheetStatus];
        const facilitySheetStatus = messageObject?.additionalDetails?.[additionalDetailKeys.facilitySheetStatus];
        const userSheetStatus = messageObject?.additionalDetails?.[additionalDetailKeys.userSheetStatus];
        const outsideHouseholdSheetStatus = messageObject?.additionalDetails?.[additionalDetailKeys.outsideHouseholdSheetStatus];

        if (messageObject.status !== 'completed') {
            logger.warn('=== MESSAGE STATUS IS NOT COMPLETED - STOPPING PROCESSING ===');
            logger.warn(`Message Status: ${messageObject.status}, cannot proceed with campaign data processing`);
            // The campaign keeps excel-ingestion's own error code and message (e.g. IMMUTABLE_IDENTITY_MISMATCH, which the
            // console shows localized); without a code it is PROCESSING_FAILED, never the unmapped UNKNOWN_ERROR
            throw processingFailure(messageObject);
        }

        // Boundary, facility or sites validation failures hard-block the campaign; user-sheet failures do not.
        const hardBlock =
            boundarySheetStatus === sheetValidationStatuses.invalid ||
            facilitySheetStatus === sheetValidationStatuses.invalid ||
            outsideHouseholdSheetStatus === sheetValidationStatuses.invalid ||
            // Legacy fallback: if no per-sheet keys are set, use overall validationStatus
            (
                boundarySheetStatus === undefined &&
                facilitySheetStatus === undefined &&
                userSheetStatus === undefined &&
                outsideHouseholdSheetStatus === undefined &&
                validationStatus !== sheetValidationStatuses.valid
            );

        if (hardBlock) {
            logger.warn('=== HARD BLOCK: BOUNDARY, FACILITY OR OUTSIDE_HOUSEHOLD VALIDATION FAILED ===');
            logger.warn(`Boundary Status: ${boundarySheetStatus}, Facility Status: ${facilitySheetStatus}, Site Status: ${outsideHouseholdSheetStatus}, overall validationStatus: ${validationStatus}`);

            if (messageObject.additionalDetails?.errorCode) {
                logger.error(`Error Code: ${messageObject.additionalDetails.errorCode}`);
                logger.error(`Error Message: ${messageObject.additionalDetails.errorMessage}`);
            }
            if (messageObject.additionalDetails?.sheetErrorCounts) {
                logger.warn(`Sheet Error Counts: ${JSON.stringify(messageObject.additionalDetails.sheetErrorCounts)}`);
            }
            logger.warn(`additionalDetails keys: ${JSON.stringify(Object.keys(messageObject.additionalDetails || {}))}`);

            throwError(errorModules.common, httpStatusCodes.badRequest, errorCodes.validationErrorUnifiedConsoleTemplate, "Unified console template is not valid. Please correct the errors and try again.");
            return;
        }

        if (userSheetStatus === sheetValidationStatuses.invalid) {
            logger.info(`Proceeding with campaign despite user-sheet validation errors: campaignNumber=${campaignDetails.campaignName}`);
        }

        // Poll until the ingestion service has persisted all rows before reading.
        // Compare against the service's true TotalCount (count-only call) rather than
        // a capped Data.length — the latter silently stalls for files > the fetch limit.
        if (totalRowsProcessed > 0) {
            logger.info(`=== WAITING FOR INGESTION PERSISTER: expecting ${totalRowsProcessed} rows ===`);
            await pollUntilCountFn(
                () => getSheetDataCount(messageObject.tenantId, messageObject.referenceId, messageObject.fileStoreId),
                totalRowsProcessed,
                {
                    label: 'ingestion sheet data',
                    // Wait as long as rows keep landing; fail only if persistence stalls.
                    stallTimeoutMs: config.excelIngestion.persistenceStallTimeoutMs,
                    pollIntervalMs: config.excelIngestion.persistencePollIntervalMs,
                }
            );
        }
        
        if (messageObject.additionalDetails.errorCode) {
            logger.error(`Error Code: ${messageObject.additionalDetails.errorCode}`);
            logger.error(`Error Message: ${messageObject.additionalDetails.errorMessage}`);
        }

        if (messageObject.additionalDetails.sheetErrorCounts) {
            logger.info('Sheet Error Counts:');
            Object.entries(messageObject.additionalDetails.sheetErrorCounts).forEach(([sheet, count]) => {
                logger.info(`  ${sheet}: ${count} errors`);
            });
        }

        logger.info('=== FETCHING LOCALIZATION DATA ===');
        const localizationMap = await fetchLocalizationData(messageObject.tenantId, campaignId, locale);
        logger.info(`Localization data fetched with ${Object.keys(localizationMap).length} keys`);

        logger.info('=== SEARCHING TEMP DATA AND PROCESSING CAMPAIGN DATA ===');

        if (messageObject.referenceId && messageObject.fileStoreId && messageObject.tenantId) {
            // Presence check only — use the true count instead of fetching (and
            // discarding) thousands of rows. The per-type processors below read
            // their own sheets via bounded pagination.
            const tempDataCount = await getSheetDataCount(
                messageObject.tenantId,
                messageObject.referenceId,
                messageObject.fileStoreId
            );

            if (tempDataCount && tempDataCount > 0) {

                logger.info('=== PROCESSING ALL CAMPAIGN DATA TYPES IN PARALLEL ===');
                // RequestInfo for the creation flow: keep the message's userInfo when present, else stamp the
                // campaign creator so user-creation batches and site link updates have a valid user.
                const creationRequestInfo = resolveCreationRequestInfo(messageObject?.requestInfo, campaignCreatedBy, messageObject.tenantId);
                const [expectedBoundaryCount, expectedFacilityCount, expectedUserCount] = await Promise.all([
                    processCampaignBoundariesFromExcelData(
                        messageObject.tenantId,
                        messageObject.fileStoreId,
                        localizationMap,
                        campaignDetails
                    ),
                    processCampaignFacilitiesFromExcelData(
                        messageObject.tenantId,
                        messageObject.fileStoreId,
                        localizationMap,
                        campaignDetails,
                        creationRequestInfo
                    ),
                    processCampaignUsersFromExcelData(
                        messageObject.tenantId,
                        messageObject.fileStoreId,
                        localizationMap,
                        campaignDetails
                    )
                ]);
                logger.info('=== ALL CAMPAIGN DATA PROCESSING COMPLETED ===');

                logger.info('=== TRIGGERING BACKGROUND RESOURCE CREATION FLOW ===');
                await triggerBackgroundResourceCreationFlow(messageObject.tenantId, campaignDetails, parentCampaign, locale, createdByEmail, creationRequestInfo, expectedUserCount, expectedBoundaryCount, expectedFacilityCount);
            } else {
                throw new Error('No temp data found to process for campaign');
            }
        } else {
            throw new Error('Missing referenceId, fileStoreId, or tenantId in message object');
        }
        
        logger.info('=== END OF HCM PROCESSING RESULT ===');
        
    } catch (error) {
        logger.error('Error handling HCM processing result:', error);
        
        // Mark campaign as failed if we have referenceId/campaignId and tenantId
        if (messageObject?.tenantId) {
            const failureCampaignId = messageObject?.referenceType === 'attendanceRegister'
                ? messageObject?.additionalDetails?.campaignId
                : messageObject?.referenceId;
            if (failureCampaignId) {
                try {
                    await sendCampaignFailureMessage(failureCampaignId, messageObject.tenantId, error);
                    logger.info(`Campaign ${failureCampaignId} marked as failed due to processing error`);
                } catch (failureError) {
                    logger.error('Error marking campaign as failed:', failureError);
                }
            }
        }
    }
}

/**
 * Process campaign boundaries from excel data using existing boundary processing logic
 */
async function processCampaignBoundariesFromExcelData(
    tenantId: string,
    fileStoreId: string,
    localizationMap: Record<string, string>,
    campaignDetails: any
): Promise<number> {
    try {
        logger.info('=== PROCESSING CAMPAIGN BOUNDARIES FROM EXCEL DATA ===');
        
        const campaignNumber = campaignDetails.campaignNumber;
        const campaignId = campaignDetails.id;

        const MdmsCriteria = {
            MdmsCriteria: {
                tenantId,
                schemaCode: "HCM-ADMIN-CONSOLE.targetConfigs",
                uniqueIdentifiers: [campaignDetails.projectType]
            }
        };

        const response = await searchMDMSDataViaV2Api(MdmsCriteria, true);
        if (!response?.mdms?.[0]?.data) {
            logger.error(`Target Config not found for ${campaignDetails.projectType}`);
            return 0;
        }

        const targetConfig = response.mdms[0].data;
        const targetColumns: string[] = [];
        
        for (const beneficiary of targetConfig.beneficiaries) {
            for (const col of beneficiary.columns) {
                targetColumns.push(col);
            }
        }

        logger.info(`Target columns from config: ${targetColumns.join(', ')}`);

        const boundaryRelationshipResponse: any = await searchBoundaryRelationshipData(
            tenantId, campaignDetails.hierarchyType, true, true, false
        );

        const boundaries = campaignDetails?.boundaries || [];
        const boundaryChildren: Record<string, boolean> = boundaries.reduce((acc: any, boundary: any) => {
            acc[boundary.code] = boundary.includeAllChildren;
            return acc;
        }, {});
        
        const boundaryCodes: any = new Set(boundaries.map((b: any) => b.code));

        await populateBoundariesRecursively(
            boundaryRelationshipResponse?.TenantBoundary?.[0]?.boundary?.[0],
            boundaries,
            boundaryChildren[boundaryRelationshipResponse?.TenantBoundary?.[0]?.boundary?.[0]?.code],
            boundaryCodes,
            boundaryChildren
        );

        logger.info(`Enriched ${boundaries.length} boundaries with includeChildren=true`);

        // Boundary hierarchy sheet is read paginated to bound memory: only the
        // {boundaryCode, target-columns} projection is retained across pages —
        // never the full rowjson for the whole sheet.
        const boundarySheetName = getLocalizedSheetName('HCM_CONSOLE_BOUNDARY_HIERARCHY', localizationMap);
        logger.info(`Searching ${boundarySheetName} sheet data...`);

        const sheetTargetData: any[] = [];
        const boundaryRowTotal = await forEachSheetDataPage(
            tenantId,
            campaignId,
            fileStoreId,
            boundarySheetName,
            getSheetFetchPageSize(),
            (rows) => { extractTargetDataFromBoundarySheet(rows, targetColumns, sheetTargetData); }
        );

        if (boundaryRowTotal === 0) {
            logger.warn('No boundary hierarchy sheet data found');
            return 0;
        }

        logger.info(`Found ${boundaryRowTotal} records in boundary hierarchy sheet`);

        if (sheetTargetData.length === 0) {
            logger.warn('No boundary target data found in sheets');
            return 0;
        }

        logger.info(`Extracted target data for ${sheetTargetData.length} boundaries from sheet`);

        // Cascade sheet targets from leaf boundaries up to their parents.
        const allBoundaryDataWithTargets = mapTargetsToEnrichedBoundaries(boundaries, sheetTargetData, targetColumns);
        logger.info(`Mapped targets to ${allBoundaryDataWithTargets.length} total boundaries (all hierarchy levels)`);

        const boundaryRowCount = await processBoundaryDataInCampaignTable(campaignNumber, tenantId, allBoundaryDataWithTargets, targetColumns);

        await processResourceBoundaryMappings(campaignNumber, tenantId, boundaries, campaignDetails);

        logger.info('=== CAMPAIGN BOUNDARY PROCESSING COMPLETED ===');
        return boundaryRowCount;

    } catch (error) {
        logger.error('Error processing campaign boundaries from excel data:', error);
        throw error;
    }
}

/**
 * Extract target data from a page of boundary hierarchy sheet records (only
 * lowest-level boundaries carry targets) and push it into `accumulator`.
 *
 * Pushes a lightweight {boundaryCode, target-columns} projection rather than the
 * full rowjson, so the cross-row target cascade can run over the accumulated
 * leaves without retaining the entire sheet in memory.
 */
function extractTargetDataFromBoundarySheet(sheetData: any[], targetColumns: string[], accumulator: any[]): void {
    const BOUNDARY_CODE_COLUMN = 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE';

    sheetData.forEach(record => {
        const rowJson = record.rowjson || record.rowJson || {};
        const boundaryCode = rowJson[BOUNDARY_CODE_COLUMN];

        if (!boundaryCode) {
            logger.warn(`No boundary code found in row`);
            return;
        }

        // Keep only the target columns that have a value (plus the boundary code).
        const projected: any = {};
        let hasTargets = false;
        targetColumns.forEach(targetColumn => {
            const targetValue = rowJson[targetColumn];
            if (targetValue !== undefined && targetValue !== null && targetValue !== '') {
                projected[targetColumn] = targetValue;
                hasTargets = true;
            }
        });

        if (hasTargets) {
            accumulator.push({
                boundaryCode,
                data: projected
            });
            logger.debug(`Extracted boundary: ${boundaryCode} with targets`);
        }
    });
}

/**
 * Map targets to all enriched boundaries with cascading logic
 * Following boundary-processClass enrichDatasForParents pattern
 */
function mapTargetsToEnrichedBoundaries(enrichedBoundaries: any[], sheetTargetData: any[], targetColumns: string[]): any[] {
    const BOUNDARY_CODE_COLUMN = 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE';

    const datas: any[] = [];
    sheetTargetData.forEach(({ boundaryCode, data }) => {
        const targetData: any = { [BOUNDARY_CODE_COLUMN]: boundaryCode };

        targetColumns.forEach(col => {
            if (data[col] !== undefined && data[col] !== null && data[col] !== '') {
                targetData[col] = data[col];
            }
        });

        datas.push(targetData);
    });

    enrichDatasForParents(enrichedBoundaries, datas, targetColumns);

    const allBoundaryDataWithTargets: any[] = [];

    datas.forEach(data => {
        const boundaryCode = data[BOUNDARY_CODE_COLUMN];
        allBoundaryDataWithTargets.push({
            boundaryCode,
            data
        });
    });
    
    return allBoundaryDataWithTargets;
}

/**
 * Enrich data for parent boundaries by cascading targets from children
 * Following boundary-processClass enrichDatasForParents logic
 */
function enrichDatasForParents(boundaries: any[], datas: any[], targetColumns: string[]) {
    const BOUNDARY_CODE_COLUMN = 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE';
    const codeToChildren: Record<string, string[]> = {};
    const codeToTarget: Record<string, Record<string, number>> = {};
    const rootBoundaryCode = boundaries.find((b: any) => !b.parent)?.code;

    for (const b of boundaries) {
        if(!b.parent) continue;
        if (!codeToChildren[b.parent]) codeToChildren[b.parent] = [];
        codeToChildren[b.parent].push(b.code);
    }

    // Seed each leaf node's numeric targets from its sheet row.
    for (const d of datas) {
        const code = d[BOUNDARY_CODE_COLUMN];
        codeToTarget[code] = {};

        for (const key in d) {
            if (key === BOUNDARY_CODE_COLUMN) continue;
            const val = Number(d[key]);
            if (!isNaN(val)) codeToTarget[code][key] = val;
        }
    }

    // DFS from root: each node's targets = its own plus the sum of all descendants'.
    const dfs = (code: string): Record<string, number> => {
        const result: Record<string, number> = { ...(codeToTarget[code] || {}) };

        for (const child of codeToChildren[code] || []) {
            const childData = dfs(child);
            for (const key in childData) {
                result[key] = (result[key] || 0) + childData[key];
            }
        }

        codeToTarget[code] = result;
        return result;
    };

    if (rootBoundaryCode) {
        dfs(rootBoundaryCode);
    }

    // Append the newly-aggregated parent boundaries back into datas.
    for (const code in codeToTarget) {
        if (!datas.find(d => d[BOUNDARY_CODE_COLUMN] === code)) {
            datas.push({
                [BOUNDARY_CODE_COLUMN]: code,
                ...codeToTarget[code],
            });
        }
    }
    
    logger.info(`Enriched data with cascaded targets for ${Object.keys(codeToTarget).length} total boundaries`);
}

/**
 * Process boundary data and update eg_cm_campaign_data table
 */
async function processBoundaryDataInCampaignTable(
    campaignNumber: string,
    tenantId: string,
    boundaryDataList: any[],
    targetColumns: string[]
): Promise<number> {
    if (boundaryDataList.length === 0) {
        return 0;
    }

    const BOUNDARY_CODE_COLUMN = 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE';

    const currentBoundaryData = await getRelatedDataWithCampaign('boundary', campaignNumber, tenantId);
    logger.info(`Found ${currentBoundaryData.length} existing boundary records in eg_cm_campaign_data`);

    const existingBoundaryMap = new Map(
        currentBoundaryData.map((d: any) => [d?.data?.[BOUNDARY_CODE_COLUMN], d])
    );

    const newEntries: any[] = [];
    const updatedEntries: any[] = [];

    boundaryDataList.forEach(boundaryData => {
        const { boundaryCode, data } = boundaryData;
        const existingEntry = existingBoundaryMap.get(boundaryCode);

        if (!existingEntry) {
            newEntries.push({
                campaignNumber,
                data,
                type: 'boundary',
                uniqueIdentifier: boundaryCode,
                uniqueIdAfterProcess: null,
                status: dataRowStatuses.pending
            });
            logger.info(`New boundary entry: ${boundaryCode}`);
        } else {
            let hasChanges = false;
            const existingData = existingEntry.data;

            targetColumns.forEach(targetColumn => {
                const newValue = data[targetColumn];
                const existingValue = existingData[targetColumn];
                
                if (newValue !== undefined && newValue !== existingValue) {
                    existingData[targetColumn] = newValue;
                    hasChanges = true;
                    logger.info(`Updated ${targetColumn} for ${boundaryCode}: ${existingValue} -> ${newValue}`);
                }
            });

            if (hasChanges) {
                existingEntry.status = dataRowStatuses.pending;
                updatedEntries.push(existingEntry);
                logger.info(`Updated boundary entry: ${boundaryCode}`);
            }
        }
    });

    if (newEntries.length > 0) {
        logger.info(`Persisting ${newEntries.length} new boundary entries to eg_cm_campaign_data`);
        await persistDataInBatches(newEntries, config.kafka.KAFKA_SAVE_SHEET_DATA_TOPIC, tenantId);
    }

    if (updatedEntries.length > 0) {
        logger.info(`Updating ${updatedEntries.length} existing boundary entries in eg_cm_campaign_data`);
        await persistDataInBatches(updatedEntries, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
    }

    if (newEntries.length === 0 && updatedEntries.length === 0) {
        logger.info('No boundary data changes detected');
    } else {
        logger.info(`Campaign data table updated: ${newEntries.length} new, ${updatedEntries.length} updated`);
    }

    return newEntries.length + updatedEntries.length;
}

/**
 * Process resource-boundary mappings for all campaign resources
 */
async function processResourceBoundaryMappings(
    campaignNumber: string,
    tenantId: string,
    boundaries: any[],
    campaignDetails: any
): Promise<void> {
    try {
        logger.info('=== PROCESSING RESOURCE-BOUNDARY MAPPINGS ===');

        const pvarIds = extractPvarIdsFromCampaign(campaignDetails);

        if (!pvarIds || pvarIds.length === 0) {
            logger.info('No pvar IDs found in campaign delivery rules, skipping resource mapping');
            return;
        }

        logger.info(`Found ${pvarIds.length} unique pvar IDs for resource mapping: ${pvarIds.join(', ')}`);

        const resourceBoundaryMappings: any[] = [];

        const boundaryCodes = boundaries.map(boundary => boundary.code).filter(Boolean);

        // Cartesian product: every pvar id maps to every boundary.
        boundaryCodes.forEach(boundaryCode => {
            pvarIds.forEach(pvarId => {
                resourceBoundaryMappings.push({
                    pvarId,
                    boundaryCode,
                    active: true
                });
            });
        });
        
        logger.info(`Created ${resourceBoundaryMappings.length} resource-boundary mapping entries`);

        if (resourceBoundaryMappings.length > 0) {
            await handleResourceBoundaryMappings(campaignNumber, tenantId, resourceBoundaryMappings);
        }
        
        logger.info('=== RESOURCE-BOUNDARY MAPPINGS PROCESSING COMPLETED ===');
        
    } catch (error) {
        logger.error('Error processing resource-boundary mappings:', error);
        throw error;
    }
}

/**
 * Extract pvar IDs from campaign delivery rules (following campaignMappingUtils.getPvarIds pattern)
 */
function extractPvarIdsFromCampaign(campaignDetails: any): string[] {
    const deliveryRules = campaignDetails?.deliveryRules;
    const uniquePvarIds = new Set<string>();

    if (deliveryRules) {
        for (const deliveryRule of deliveryRules) {
            const products = deliveryRule?.resources;
            if (products) {
                for (const product of products) {
                    if (product?.productVariantId) {
                        uniquePvarIds.add(product.productVariantId);
                    }
                }
            }
        }
    }

    return Array.from(uniquePvarIds);
}

/**
 * Handle resource-boundary mappings - only create new mappings (no demapping)
 */
async function handleResourceBoundaryMappings(
    campaignNumber: string,
    tenantId: string,
    newMappings: any[]
): Promise<void> {
    const existingMappings = await getMappingDataRelatedToCampaign('resource', campaignNumber, tenantId);
    const existingMappingSet = new Set(
        existingMappings.map((m: any) => `${m.uniqueIdentifierForData}#${m.boundaryCode}`)
    );

    // Resource mappings are create-only; unlike facility/user there is no demap step here.
    const mappingsToCreate: any[] = [];

    newMappings.forEach(mapping => {
        const key = `${mapping.pvarId}#${mapping.boundaryCode}`;
        
        if (!existingMappingSet.has(key)) {
            mappingsToCreate.push({
                campaignNumber,
                type: 'resource',
                uniqueIdentifierForData: mapping.pvarId,
                boundaryCode: mapping.boundaryCode,
                mappingId: null,
                status: mappingStatuses.toBeMapped
            });
        }
    });

    if (mappingsToCreate.length > 0) {
        logger.info(`Creating ${mappingsToCreate.length} new resource-boundary mappings`);
        await persistDataInBatches(mappingsToCreate, config.kafka.KAFKA_SAVE_MAPPING_DATA_TOPIC, tenantId);
    } else {
        logger.info('No new resource-boundary mappings to create - all mappings already exist');
    }
}

/**
 * Mark all creation processes as completed
 */
async function markCreationProcessesAsCompleted(
    campaignNumber: string,
    tenantId: string,
    userUuid: string
): Promise<void> {
    try {
        logger.info(`Marking creation processes as completed for campaign: ${campaignNumber}`);

        const creationProcessTypes = [
            allProcesses.facilityCreation,
            allProcesses.userCreation,
            allProcesses.projectCreation
        ];

        const processesToUpdate = [];
        const currentTime = Date.now();

        for (const processType of creationProcessTypes) {
            const processes = await getCurrentProcesses(campaignNumber, tenantId, processType);

            for (const process of processes) {
                if (process.status !== processStatuses.completed) {
                    process.status = processStatuses.completed;
                    process.auditDetails = {
                        createdBy: process.auditDetails?.createdBy || userUuid,
                        createdTime: process.auditDetails?.createdTime || currentTime,
                        lastModifiedBy: userUuid,
                        lastModifiedTime: currentTime
                    };
                    processesToUpdate.push(process);
                }
            }
        }

        if (processesToUpdate.length > 0) {
            logger.info(`Updating ${processesToUpdate.length} creation processes to completed status`);
            await produceModifiedMessages(
                { processes: processesToUpdate }, 
                config.kafka.KAFKA_UPDATE_PROCESS_DATA_TOPIC, 
                tenantId
            );
        } else {
            logger.info('All creation processes are already completed');
        }
        
    } catch (error) {
        logger.error(`Error marking creation processes as completed: ${error}`);
        throwError('COMMON', 500, 'PROCESS_UPDATE_ERROR', 'Error updating the statuses of creation processes');
    }
}

/**
 * Reconcile user rows stuck 'pending' whose user already exists in HRMS/individual — mark them
 * completed so a partially-created campaign converges (pendingRows → 0) instead of timing out.
 * Idempotent and mapping-independent: it writes the terminal status directly rather than relying
 * on the persister deriving it. Returns the number of rows reconciled.
 */
export async function reconcilePendingUserRows(
    campaignNumber: string,
    tenantId: string,
    requestInfo: RequestInfo
): Promise<number> {
    const pendingRows = await getRelatedDataWithCampaign('user', campaignNumber, tenantId, dataRowStatuses.pending);
    if (!pendingRows || pendingRows.length === 0) return 0;

    const phones = pendingRows
        .map((r: any) => String(r?.uniqueIdentifier ?? ''))
        .filter((p: string) => p && p !== 'undefined');
    if (phones.length === 0) return 0;

    const existingByPhone = await fetchExistingUsersByPhone(phones, tenantId, requestInfo);
    const reconciled = selectReconcilableUserRows(pendingRows as any[], existingByPhone);

    if (reconciled.length > 0) {
        await persistDataInBatches(reconciled, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
        logger.info(`Reconciler: marked ${reconciled.length}/${pendingRows.length} pending user row(s) as completed for campaign ${campaignNumber} (user already present in HRMS)`);
    }
    return reconciled.length;
}

/**
 * Monitor campaign data completion status with polling
 */
async function monitorCampaignDataCompletion(
    campaignNumber: string,
    tenantId: string,
    campaignId: string,
    campaignAlreadyFailed: { value: boolean },
    userUuid: string,
    requestInfo: RequestInfo | undefined
): Promise<void> {
    try {
        logger.info(`Starting data completion monitoring for campaign: ${campaignNumber}`);
        
        const maxAttempts = config.resourceCreationConfig.maxAttemptsForResourceCreationOrMapping;
        const waitTimeMs = config.resourceCreationConfig.waitTimeOfEachAttemptOfResourceCreationOrMappping;
        
        for (let attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                const campaignResponse = await searchProjectTypeCampaignService({
                    tenantId: tenantId,
                    ids: [campaignId]
                });
                const campaign = campaignResponse?.CampaignDetails?.[0];
                
                if (campaign?.status === campaignStatuses.failed) {
                    logger.info(`Campaign ${campaignNumber} is already marked as failed. Stopping data monitoring.`);
                    campaignAlreadyFailed.value = true;
                    return;
                }
            } catch (campaignCheckError) {
                logger.warn(`Could not check campaign status, continuing with data monitoring: ${campaignCheckError}`);
            }

            // Converge partially-created campaigns: adopt any 'pending' user row whose user already
            // exists in HRMS so pendingRows can reach 0 (otherwise a retry plateaus below the total
            // and this poller times out). Non-fatal — a failed pass just retries next attempt.
            if (requestInfo) {
                try {
                    await reconcilePendingUserRows(campaignNumber, tenantId, requestInfo);
                } catch (reconcileError) {
                    logger.warn(`User reconciliation pass failed (non-fatal), continuing: ${reconcileError}`);
                }
            }

            // Check boundary and facility status (hard-blocking failures)
            const boundaryStatus = await checkCampaignDataCompletionStatus(campaignNumber, tenantId, 'boundary');
            const facilityStatus = await checkCampaignDataCompletionStatus(campaignNumber, tenantId, 'facility');

            // Check user status (non-blocking failures allowed)
            const userStatus = await checkCampaignDataCompletionStatus(campaignNumber, tenantId, 'user');

            const status = await checkCampaignDataCompletionStatus(campaignNumber, tenantId);

            logger.info(`Campaign ${campaignNumber} polling attempt ${attempt}/${maxAttempts}: ${status.completedRows}/${status.totalRows} completed, ${status.failedRows} failed, ${status.pendingRows} pending`);
            logger.info(`  Boundary: ${boundaryStatus.completedRows}/${boundaryStatus.totalRows} completed, ${boundaryStatus.failedRows} failed`);
            logger.info(`  Facility: ${facilityStatus.completedRows}/${facilityStatus.totalRows} completed, ${facilityStatus.failedRows} failed`);
            logger.info(`  User: ${userStatus.completedRows}/${userStatus.totalRows} completed, ${userStatus.failedRows} failed`);

            // Only act once all rows have settled (no pending) — failing immediately while other
            // types are still in progress would create ghost resources that can't be recalled.
            if (status.totalRows > 0 && status.pendingRows === 0) {
                // Hard-block: boundary or facility failures prevent campaign success
                if (boundaryStatus.anyFailed || facilityStatus.anyFailed) {
                    logger.error(`Campaign ${campaignNumber} has hard-blocking failures (boundary: ${boundaryStatus.failedRows} failed, facility: ${facilityStatus.failedRows} failed). Marking campaign as failed.`);
                    const failureError = new Error(`Boundary/Facility creation failed: boundary ${boundaryStatus.failedRows} failed, facility ${facilityStatus.failedRows} failed`);
                    await sendCampaignFailureMessage(campaignId, tenantId, failureError);
                    throw failureError;
                }

                // Non-blocking: user failures are allowed, log them but continue
                if (userStatus.anyFailed) {
                    logger.warn(`Campaign ${campaignNumber} has user-level failures: ${userStatus.failedRows} out of ${userStatus.totalRows} users failed. Failures are non-blocking and visible in error worksheet.`);
                }

                if (status.allCompleted || (status.totalRows > 0 && status.failedRows > 0 && status.pendingRows === 0 && !boundaryStatus.anyFailed && !facilityStatus.anyFailed)) {
                    logger.info(`Campaign ${campaignNumber} data creation completed. Boundary/Facility validation passed. (${status.completedRows} completed, ${status.failedRows} failed)`);
                    await markCreationProcessesAsCompleted(campaignNumber, tenantId, userUuid);
                    return;
                }
            }

            if (attempt < maxAttempts) {
                await new Promise(resolve => setTimeout(resolve, waitTimeMs));
            }
        }

        logger.error(`Campaign ${campaignNumber} data creation timed out after ${maxAttempts} attempts`);
        const timeoutError = new Error(`Data creation timed out: polling exceeded ${maxAttempts} attempts`);
        await sendCampaignFailureMessage(campaignId, tenantId, timeoutError);
        throw timeoutError;
        
    } catch (error) {
        logger.error(`Error monitoring campaign ${campaignNumber} data completion:`, error);
        throw error;
    }
}

/**
 * Mark campaign as completed conditionally (only if not failed) using existing function
 */
async function markCampaignCompletedConditionally(
    campaignDetails: any,
    parentCampaign: any,
    useruuid: string,
    tenantId: string
): Promise<void> {
    try {
        logger.info(`Checking campaign status before marking as completed: ${campaignDetails.id}`);

        const campaignResponse = await searchProjectTypeCampaignService({
            tenantId: tenantId,
            ids: [campaignDetails.id]
        });
        const latestCampaign = campaignResponse?.CampaignDetails?.[0];
        
        if (!latestCampaign) {
            logger.error(`Campaign not found for completion marking: ${campaignDetails.id}`);
            return;
        }
        
        if (latestCampaign.status === campaignStatuses.failed) {
            logger.info(`Campaign ${campaignDetails.id} is already marked as failed. Skipping completion marking.`);
            return;
        }
        
        logger.info(`Campaign ${campaignDetails.id} is not failed. Marking as completed using existing function.`);

        const RequestInfo = {
            userInfo: { uuid: useruuid || campaignDetails?.auditDetails?.createdBy }
        };

        // 'inprogress' is the post-create "done" status here — persister transitions it onward.
        latestCampaign.status = campaignStatuses.inprogress;
        
        await enrichAndPersistCampaignForCreateViaFlow2(
            latestCampaign,
            RequestInfo,
            parentCampaign,
            useruuid
        );
        
        logger.info(`Campaign ${campaignDetails.id} marked as completed successfully`);
        if (parentCampaign) {
            logger.info(`Parent campaign ${parentCampaign.id} marked as inactive successfully`);
        }
        
    } catch (error) {
        logger.error(`Error marking campaign ${campaignDetails.id} as completed:`, error);
        throw error;
    }
}

/**
 * Persist data in batches using Kafka
 */
async function persistDataInBatches(dataList: any[], topic: string, tenantId: string): Promise<void> {
    const batchSize = config.sheetData.persistBatchSize;

    for (let i = 0; i < dataList.length; i += batchSize) {
        const batch = dataList.slice(i, i + batchSize);
        await produceModifiedMessages({ datas: batch }, topic, tenantId);
    }
}

/**
 * Process campaign facilities from excel data (facilities sheet, then the Outside Household sheet as facility rows).
 * Returns how many facility rows the campaign will have in campaign data once every row sent here is saved.
 */
export async function processCampaignFacilitiesFromExcelData(
    tenantId: TenantId,
    fileStoreId: string,
    localizationMap: Record<string, string>,
    campaignDetails: any,
    requestInfo?: RequestInfo
): Promise<number> {
    try {
        logger.info('=== PROCESSING CAMPAIGN FACILITIES FROM EXCEL DATA ===');
        
        const campaignNumber = campaignDetails.campaignNumber;
        const campaignId = campaignDetails.id;
        logger.info(`Processing facilities for campaign: ${campaignDetails.campaignName}`);

        // Facilities sheet is read paginated to bound memory.
        const facilitySheetName = getLocalizedSheetName('HCM_ADMIN_CONSOLE_FACILITIES_LIST', localizationMap);
        logger.info(`Searching ${facilitySheetName} sheet data...`);

        // Existing facilities come from the DB (not the sheet) — fetch once and
        // reuse across every page. Keyed by uniqueIdentifier (name for facility rows,
        // clientReferenceId for site rows), which is also the mapping table's key.
        const existingFacilities = await getRelatedDataWithCampaign('facility', campaignNumber, tenantId);
        logger.info(`Found ${existingFacilities.length} existing facility records in eg_cm_campaign_data`);
        const existingFacilityMap = new Map(
            existingFacilities.map((f: any) => [f?.uniqueIdentifier, f])
        );
        const storedOutsideHouseholdNormalizedIndex = buildStoredOutsideHouseholdNormalizedIndex(existingFacilityMap);
        // A clone that uses its source's file: rows the source typed in carry no clientReferenceId, so they are matched
        // to the source's saved sites too (the clone's own rows win), and the clone links those sites instead of copies.
        await addCloneSourceSites(campaignDetails, tenantId, storedOutsideHouseholdNormalizedIndex);
        // An edit that removed the Outside Household delivery method: the sheet is not read and the stored
        // sites are demapped (their links removed) instead of being kept by the per-sheet guard below.
        const outsideHouseholdDropped = isOutsideHouseholdDeliveryDropped(campaignDetails, existingFacilityMap);
        // A campaign that does not use Outside Household: the sheet is not read even when the uploaded file has it
        // (e.g. a clone that borrowed its source's file), so no site is linked to this campaign.
        const outsideHouseholdNotSelected = !outsideHouseholdDropped && isOutsideHouseholdNotSelected(campaignDetails);

        // Accumulate only the lightweight {facilityName, boundaryCode, active}
        // mappings across pages; the demap diff needs the complete set.
        const facilityBoundaryMappings: any[] = [];
        // Keys of the new rows sent for saving, so facility creation can wait until all of them are saved.
        const newFacilityKeys = new Set<string>();

        const facilityNameOwners = await collectFacilityNameOwners(tenantId, campaignId, fileStoreId, facilitySheetName);
        const facilityRowTotal = await forEachSheetDataPage(
            tenantId,
            campaignId,
            fileStoreId,
            facilitySheetName,
            getSheetFetchPageSize(),
            (rows) => processFacilityDataAndMappings(campaignNumber, tenantId, keepOneFacilityRowPerName(rows, facilityNameOwners),
                existingFacilityMap, facilityBoundaryMappings, newFacilityKeys)
        );
        const facilityMappingCount = facilityBoundaryMappings.length;

        // Outside Household sheet (only for OUTSIDEHOUSEHOLD campaigns): site rows become facility rows and
        // share the existing-row map and the mapping list, so one link diff covers both kinds.
        // Rows are keyed by clientReferenceId, never by name.
        const outsideHouseholdSheetName = getLocalizedSheetName(OUTSIDE_HOUSEHOLD_SHEET_KEY, localizationMap);
        const outsideHouseholdKeysThisUpload = new Set<string>();
        // Active sites whose frontline worker changed on this upload (edit): their existing link is updated below
        const outsideHouseholdWorkerChanges: any[] = [];
        if (outsideHouseholdDropped) {
            logger.info(`Campaign ${campaignNumber}: this edit removed the Outside Household delivery method; ${outsideHouseholdSheetName} is not read and the stored site links are removed`);
        } else if (outsideHouseholdNotSelected) {
            logger.info(`Campaign ${campaignNumber} does not use the Outside Household delivery method; ${outsideHouseholdSheetName} is not read`);
        } else {
            logger.info(`Searching ${outsideHouseholdSheetName} sheet data...`);
        }
        const outsideHouseholdRead = !outsideHouseholdDropped && !outsideHouseholdNotSelected;
        const outsideHouseholdSiteOwners = outsideHouseholdRead
            ? await collectOutsideHouseholdSiteOwners(tenantId, campaignId, fileStoreId, outsideHouseholdSheetName)
            : new Set<string>();
        const repeatedNewInactiveSiteKeys = new Set<string>();
        const outsideHouseholdRowTotal = !outsideHouseholdRead ? 0 : await forEachSheetDataPage(
            tenantId,
            campaignId,
            fileStoreId,
            outsideHouseholdSheetName,
            getSheetFetchPageSize(),
            (rows) => {
                const keptRows = skipRepeatedNewInactiveSites(rows, outsideHouseholdSiteOwners, repeatedNewInactiveSiteKeys);
                const facilityRows = convertOutsideHouseholdRowsToFacilityRows(keptRows, storedOutsideHouseholdNormalizedIndex);
                facilityRows.forEach((r) => outsideHouseholdKeysThisUpload.add(r.rowjson[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY] as string));
                return processFacilityDataAndMappings(campaignNumber, tenantId, facilityRows, existingFacilityMap, facilityBoundaryMappings,
                    newFacilityKeys, outsideHouseholdWorkerChanges);
            }
        );
        const expectedFacilityCount = existingFacilityMap.size + newFacilityKeys.size;

        if (facilityRowTotal === 0 && outsideHouseholdRowTotal === 0 && !outsideHouseholdDropped) {
            logger.info('No facilities or Outside Household sheet data found');
            return expectedFacilityCount;
        }

        logger.info(`Found ${facilityRowTotal} records in facilities sheet and ${outsideHouseholdRowTotal} records in Outside Household sheet`);

        // Per-sheet demap guard: a sheet that gave nothing this upload (absent, empty, or — for
        // facility, as today — no Active row) keeps its stored mapping rows unchanged instead of
        // being demapped, independent of what the other sheet did. A key is classified "site" when
        // this upload converted it from the Outside Household sheet, else by its stored campaign_data marker,
        // else it defaults to "facility" (today's only type, and the common case for a mapping row
        // with no backing campaign_data row at all). A removed Outside Household delivery method counts as the
        // Outside Household sheet contributing nothing on purpose, so every stored site is demapped.
        const facilityContributed = facilityMappingCount > 0;
        const outsideHouseholdContributed = outsideHouseholdRowTotal > 0 || outsideHouseholdDropped;

        if (facilityContributed || outsideHouseholdContributed) {
            let isDemapEligible: ((key: string) => boolean) | undefined;
            if (!(facilityContributed && outsideHouseholdContributed)) {
                isDemapEligible = (key: string) => {
                    const isOutsideHouseholdKey = outsideHouseholdKeysThisUpload.has(key) || Boolean(existingFacilityMap.get(key)?.data?.[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY]);
                    return isOutsideHouseholdKey ? outsideHouseholdContributed : facilityContributed;
                };
            }
            await processFacilityBoundaryMappings(campaignNumber, tenantId, facilityBoundaryMappings, isDemapEligible);
        }

        // A new upload retries the site links whose worker update failed in an earlier run (the reconciler picks them up);
        // only links this upload keeps Active, after the link diff, so a link it removes is never queued for a worker update
        const workerRetries = await resetFailedSiteLinkWorkerUpdates(campaignNumber, tenantId,
            facilityBoundaryMappings.filter((m: any) => m.active).map((m: any) => ({ uniqueIdentifierForData: m.facilityName, boundaryCode: m.boundaryCode })));
        if (workerRetries > 0) {
            logger.info(`Campaign ${campaignNumber}: ${workerRetries} site link worker update(s) from an earlier run will be retried`);
        }

        if (outsideHouseholdWorkerChanges.length > 0) {
            await updateOutsideHouseholdLinkWorkers(campaignNumber, tenantId, outsideHouseholdWorkerChanges, workerRetries > 0, requestInfo);
        }

        logger.info('=== CAMPAIGN FACILITIES PROCESSING COMPLETED ===');
        return expectedFacilityCount;

    } catch (error) {
        logger.error('Error processing campaign facilities from excel data:', error);
        throw error;
    }
}

const OUTSIDE_HOUSEHOLD_SHEET_KEY = 'HCM_ADMIN_CONSOLE_OUTSIDE_HOUSEHOLD_LIST';
const OUTSIDE_HOUSEHOLD_USAGE_KEY = 'HCM_ADMIN_CONSOLE_OUTSIDE_HOUSEHOLD_USAGE';
const OUTSIDE_HOUSEHOLD_NAME_KEY = 'HCM_ADMIN_CONSOLE_OUTSIDE_HOUSEHOLD_NAME';
const OUTSIDE_HOUSEHOLD_TYPE_KEY = 'HCM_ADMIN_CONSOLE_OUTSIDE_HOUSEHOLD_TYPE';
const OUTSIDE_HOUSEHOLD_CATEGORY_KEY = outsideHouseholdFacilityFields.category;
// The one site marker: present (non-blank) on every converted site row, never on a facility row.
const OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY = outsideHouseholdFacilityFields.clientReferenceId;
const OUTSIDE_HOUSEHOLD_BOUNDARY_CODE_KEY = 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE';
// Optional frontline worker columns: kept on this campaign's stored row and its project-facility
// links only, never on the site facility, so they do not reach the next campaign.
const OUTSIDE_HOUSEHOLD_WORKER_KEYS = [outsideHouseholdFacilityFields.workerName, outsideHouseholdFacilityFields.workerPhone];

/**
 * True only when this edit removed the Outside Household delivery method from a campaign that has stored sites.
 * Every guard must hold, else nothing changes: the switch is on, the campaign is an edit (has a parent), its
 * delivery leaves Outside Household out (isOutsideHouseholdLeftOutOfDelivery), and it has stored sites.
 */
export function isOutsideHouseholdDeliveryDropped(campaignDetails: any, existingFacilityMap: Map<any, any>): boolean {
    if (!config.mapping?.outsideHouseholdUnlinkOnDeliveryRemoval || !campaignDetails?.parentId) return false;
    if (!isOutsideHouseholdLeftOutOfDelivery(campaignDetails)) return false;
    return Array.from(existingFacilityMap.values()).some((entry: any) => Boolean(entry?.data?.[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY]));
}

/**
 * True when the campaign does not use Outside Household: the switch is on and its delivery leaves Outside Household
 * out (isOutsideHouseholdLeftOutOfDelivery). A campaign without a readable list keeps reading the sheet as before.
 */
export function isOutsideHouseholdNotSelected(campaignDetails: any): boolean {
    if (!config.mapping?.outsideHouseholdIgnoreSheetWhenNotSelected) return false;
    return isOutsideHouseholdLeftOutOfDelivery(campaignDetails);
}

/**
 * True when the deliveryMethods list is non-empty and every entry is readable (a code or a {code} object) with none
 * being OUTSIDEHOUSEHOLD, and no delivery in its rules names OUTSIDEHOUSEHOLD (the console's fallback source).
 */
function isOutsideHouseholdLeftOutOfDelivery(campaignDetails: any): boolean {
    const methodCodes = readDeliveryMethodCodes(campaignDetails?.additionalDetails?.cycleData?.deliveryMethods);
    if (!methodCodes || methodCodes.length === 0 || methodCodes.includes(OUTSIDE_HOUSEHOLD_DELIVERY_METHOD)) return false;
    const rules = Array.isArray(campaignDetails?.deliveryRules) ? campaignDetails.deliveryRules : [];
    const ruleCodes = rules.flatMap((rule: any) => (Array.isArray(rule?.cycles) ? rule.cycles : []))
        .flatMap((cycle: any) => (Array.isArray(cycle?.deliveries) ? cycle.deliveries : []))
        .map((delivery: any) => normalizeDeliveryMethodCode(delivery?.deliveryMethod));
    return !ruleCodes.includes(OUTSIDE_HOUSEHOLD_DELIVERY_METHOD);
}

/** Normalised codes of a deliveryMethods list; null when it is not a list or any entry cannot be read. */
function readDeliveryMethodCodes(methods: unknown): string[] | null {
    if (!Array.isArray(methods)) return null;
    const codes = methods.map((method: any) => normalizeDeliveryMethodCode(method && typeof method === 'object' ? method.code : method));
    return codes.every(Boolean) ? codes : null;
}

/** Outside Household sheet usage is Active / Inactive like the facility sheet; anything but Active is Inactive. */
function outsideHouseholdUsageToFacilityUsage(outsideHouseholdUsage: unknown): string {
    return outsideHouseholdUsage === usageColumnStatus.active ? usageColumnStatus.active : usageColumnStatus.inactive;
}

/** Lower-case, trimmed, single-spaced join — so the same parts always match. */
export function normalizeForMatch(...parts: unknown[]): string {
    return parts.map(p => String(p ?? '').trim().toLowerCase().replace(/\s+/g, ' ')).join('#');
}

/** A site's match key: its type, category, boundary and name, normalised (excel-ingestion checks the same four). */
export function outsideHouseholdMatchKey(type: unknown, category: unknown, boundaryCode: unknown, name: unknown): string {
    return normalizeForMatch(type, category, boundaryCode, name);
}

/**
 * Index of this campaign's stored, undeleted site rows by normalised (type, category, boundary, name), so a
 * site row with no clientReferenceId of its own can be matched back to the row it is a re-upload of.
 */
export function buildStoredOutsideHouseholdNormalizedIndex(existingFacilityMap: Map<any, any>): Map<string, string> {
    const index = new Map<string, string>();
    existingFacilityMap.forEach((entry: any, uniqueIdentifier: any) => {
        if (!entry?.data?.[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY] || entry?.isDeleted) return;
        const key = outsideHouseholdMatchKey(entry.data['HCM_ADMIN_CONSOLE_FACILITY_TYPE'], entry.data[OUTSIDE_HOUSEHOLD_CATEGORY_KEY],
            entry.data['HCM_ADMIN_CONSOLE_BOUNDARY_CODE'], entry.data['HCM_ADMIN_CONSOLE_FACILITY_NAME']);
        if (!index.has(key)) index.set(key, uniqueIdentifier);
    });
    return index;
}

/**
 * Adds the clone source's saved, undeleted site rows to the index under keys the clone has not got itself. Only for a
 * clone (cloneFrom, no parent) with the switch on; a failed read of the source leaves the index unchanged.
 */
export async function addCloneSourceSites(campaignDetails: any, tenantId: TenantId, index: Map<string, string>): Promise<number> {
    const sourceNumber = campaignDetails?.additionalDetails?.cloneFrom;
    if (!config.mapping?.outsideHouseholdReuseCloneSourceSites || !sourceNumber || campaignDetails?.parentId) return 0;
    try {
        const sourceRows = await getRelatedDataWithCampaign('facility', sourceNumber, tenantId);
        const sourceIndex = buildStoredOutsideHouseholdNormalizedIndex(new Map((sourceRows || []).map((f: any) => [f?.uniqueIdentifier, f])));
        let added = 0;
        sourceIndex.forEach((clientReferenceId, key) => {
            if (!index.has(key)) {
                index.set(key, clientReferenceId);
                added++;
            }
        });
        if (added > 0) logger.info(`Clone ${campaignDetails?.campaignNumber}: ${added} site(s) of ${sourceNumber} can be reused for rows without a clientReferenceId`);
        return added;
    } catch (err: any) {
        logger.warn(`Could not read the sites of clone source ${sourceNumber}; rows without a clientReferenceId create new sites: ${err?.message ?? err}`);
        return 0;
    }
}

/**
 * Resolves a site row's clientReferenceId: the pre-filled hidden column when present; else the
 * stored, undeleted row of this campaign with the same normalised (type, category, boundary, name); else a new
 * UUID. Rows with the same (type, category, boundary, name) share one site, the same way facility rows with
 * the same name share one facility.
 */
function resolveOutsideHouseholdClientReferenceId(
    outsideHouseholdRow: Record<string, unknown>,
    storedOutsideHouseholdNormalizedIndex: Map<string, string>
): string {
    const prefilled = String(outsideHouseholdRow[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY] ?? '').trim();
    if (prefilled) return prefilled;

    const key = outsideHouseholdMatchKey(outsideHouseholdRow[OUTSIDE_HOUSEHOLD_TYPE_KEY], outsideHouseholdRow[OUTSIDE_HOUSEHOLD_CATEGORY_KEY],
        outsideHouseholdRow[OUTSIDE_HOUSEHOLD_BOUNDARY_CODE_KEY], outsideHouseholdRow[OUTSIDE_HOUSEHOLD_NAME_KEY]);
    const candidate = storedOutsideHouseholdNormalizedIndex.get(key);
    if (candidate) return candidate;

    return uuidv4();
}

/**
 * Convert a page of Outside Household sheet rows into facility sheet rows, so sites go through the facility
 * path. Site rows are keyed by clientReferenceId, never by name.
 */
export function convertOutsideHouseholdRowsToFacilityRows(
    outsideHouseholdRecords: any[],
    storedOutsideHouseholdNormalizedIndex: Map<string, string>
): { rowjson: Record<string, unknown> }[] {
    const facilityRows: { rowjson: Record<string, unknown> }[] = [];

    outsideHouseholdRecords.forEach(record => {
        const outsideHouseholdRow = record.rowjson || record.rowJson || {};
        const outsideHouseholdName = outsideHouseholdRow[OUTSIDE_HOUSEHOLD_NAME_KEY];
        if (!outsideHouseholdName) {
            logger.warn('No site name found in row');
            return;
        }

        const clientReferenceId = resolveOutsideHouseholdClientReferenceId(outsideHouseholdRow, storedOutsideHouseholdNormalizedIndex);

        const facilityRow: Record<string, unknown> = {
            ...outsideHouseholdRow,
            HCM_ADMIN_CONSOLE_FACILITY_NAME: outsideHouseholdName,
            HCM_ADMIN_CONSOLE_FACILITY_TYPE: outsideHouseholdRow[OUTSIDE_HOUSEHOLD_TYPE_KEY],
            HCM_ADMIN_CONSOLE_FACILITY_STATUS: outsideHouseholdRow['HCM_ADMIN_CONSOLE_OUTSIDE_HOUSEHOLD_STATUS'],
            HCM_ADMIN_CONSOLE_FACILITY_USAGE: outsideHouseholdUsageToFacilityUsage(outsideHouseholdRow[OUTSIDE_HOUSEHOLD_USAGE_KEY]),
            [OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY]: clientReferenceId
        };
        facilityRows.push({ rowjson: facilityRow });
    });

    return facilityRows;
}

type SheetDataRecord = { rowjson?: Record<string, unknown>; rowJson?: Record<string, unknown> };

const FACILITY_SHEET_NAME_KEY = 'HCM_ADMIN_CONSOLE_FACILITY_NAME';
const FACILITY_SHEET_CODE_KEY = 'HCM_ADMIN_CONSOLE_FACILITY_CODE';
const FACILITY_SHEET_USAGE_KEY = 'HCM_ADMIN_CONSOLE_FACILITY_USAGE';

function sheetRowOf(record: SheetDataRecord): Record<string, unknown> {
    return record.rowjson || record.rowJson || {};
}

/** Facility names of the Facilities sheet held by an Active row, and by a listed row (one with a facility code). */
export interface FacilityNameOwners {
    active: Set<string>;
    listed: Set<string>;
    taken: Set<string>;
}

async function collectFacilityNameOwners(tenantId: TenantId, campaignId: string, fileStoreId: string,
    sheetName: string): Promise<FacilityNameOwners> {
    const owners: FacilityNameOwners = { active: new Set(), listed: new Set(), taken: new Set() };
    await forEachSheetDataPage(tenantId, campaignId, fileStoreId, sheetName, getSheetFetchPageSize(), (rows) => {
        rows.forEach((record: SheetDataRecord) => {
            const row = sheetRowOf(record);
            const name = row[FACILITY_SHEET_NAME_KEY];
            if (!name) return;
            if (row[FACILITY_SHEET_USAGE_KEY] === usageColumnStatus.active) owners.active.add(String(name));
            if (row[FACILITY_SHEET_CODE_KEY]) owners.listed.add(String(name));
        });
    });
    return owners;
}

/**
 * Facility rows are saved keyed by name, so one row is kept per name, across pages: the Active one, else a listed
 * one, else the first. The upload lets Inactive rows share a name; saving two of them would clash on that key.
 */
export function keepOneFacilityRowPerName(rows: SheetDataRecord[], owners: FacilityNameOwners): SheetDataRecord[] {
    const kept = rows.filter((record) => {
        const row = sheetRowOf(record);
        if (!row[FACILITY_SHEET_NAME_KEY]) return true;
        const name = String(row[FACILITY_SHEET_NAME_KEY]);
        const isActive = row[FACILITY_SHEET_USAGE_KEY] === usageColumnStatus.active;
        if (owners.taken.has(name) || (!isActive && owners.active.has(name))
            || (!isActive && !row[FACILITY_SHEET_CODE_KEY] && owners.listed.has(name))) {
            return false;
        }
        owners.taken.add(name);
        return true;
    });
    if (kept.length < rows.length) {
        logger.info(`Skipped ${rows.length - kept.length} facility row(s) whose name another row of the sheet keeps`);
    }
    return kept;
}

function outsideHouseholdRowKey(row: Record<string, unknown>): string {
    return outsideHouseholdMatchKey(row[OUTSIDE_HOUSEHOLD_TYPE_KEY], row[OUTSIDE_HOUSEHOLD_CATEGORY_KEY],
        row[OUTSIDE_HOUSEHOLD_BOUNDARY_CODE_KEY], row[OUTSIDE_HOUSEHOLD_NAME_KEY]);
}

function isNewInactiveSite(row: Record<string, unknown>): boolean {
    return !String(row[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY] ?? '').trim()
        && row[OUTSIDE_HOUSEHOLD_USAGE_KEY] !== usageColumnStatus.active;
}

/** Match keys of the Outside Household sheet's listed rows (with a clientReferenceId) and Active rows. */
async function collectOutsideHouseholdSiteOwners(tenantId: TenantId, campaignId: string, fileStoreId: string,
    sheetName: string): Promise<Set<string>> {
    const owners = new Set<string>();
    await forEachSheetDataPage(tenantId, campaignId, fileStoreId, sheetName, getSheetFetchPageSize(), (rows) => {
        rows.forEach((record: SheetDataRecord) => {
            const row = sheetRowOf(record);
            if (row[OUTSIDE_HOUSEHOLD_NAME_KEY] && !isNewInactiveSite(row)) owners.add(outsideHouseholdRowKey(row));
        });
    });
    return owners;
}

/**
 * A new Inactive site row that repeats a listed or Active row, or an earlier new Inactive row, is not used by the
 * campaign; creating it would add a second site of the same type, category, boundary and name, so it is skipped.
 */
export function skipRepeatedNewInactiveSites(rows: SheetDataRecord[], owners: Set<string>, taken: Set<string>): SheetDataRecord[] {
    const kept = rows.filter((record) => {
        const row = sheetRowOf(record);
        if (!row[OUTSIDE_HOUSEHOLD_NAME_KEY] || !isNewInactiveSite(row)) return true;
        const key = outsideHouseholdRowKey(row);
        if (owners.has(key) || taken.has(key)) return false;
        taken.add(key);
        return true;
    });
    if (kept.length < rows.length) {
        logger.info(`Skipped ${rows.length - kept.length} new Inactive site row(s) that repeat another site row`);
    }
    return kept;
}

/**
 * Process a page of facility sheet rows: classify into new/updated, persist this
 * page, and append this page's boundary mappings to the shared accumulator.
 *
 * `existingFacilityMap` (DB state) and `facilityBoundaryMappings` (cross-page
 * accumulator) are supplied by the caller so the function can run per page while
 * the demap diff still sees the complete mapping set afterwards.
 */
async function processFacilityDataAndMappings(
    campaignNumber: string,
    tenantId: string,
    sheetData: any[],
    existingFacilityMap: Map<any, any>,
    facilityBoundaryMappings: any[],
    newFacilityKeys: Set<string>,
    outsideHouseholdWorkerChanges?: any[]
): Promise<void> {
    const FACILITY_NAME_KEY = 'HCM_ADMIN_CONSOLE_FACILITY_NAME';
    const FACILITY_CODE_KEY = 'HCM_ADMIN_CONSOLE_FACILITY_CODE';
    const BOUNDARY_CODE_KEY = 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE';
    const USAGE_KEY = 'HCM_ADMIN_CONSOLE_FACILITY_USAGE';

    const newFacilities: any[] = [];
    const updatedFacilities: any[] = [];

    sheetData.forEach(record => {
        const rowJson = record.rowjson || record.rowJson || {};
        const facilityName = rowJson[FACILITY_NAME_KEY];
        const facilityCode = rowJson[FACILITY_CODE_KEY];
        const boundaryCodes = rowJson[BOUNDARY_CODE_KEY];
        const usage = rowJson[USAGE_KEY];
        // Facility rows are keyed by name, exactly as today; site rows (carrying the site marker)
        // are keyed by clientReferenceId instead.
        const uniqueIdentifier = (rowJson[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY] as string) || facilityName;
        
        if (!facilityName) {
            logger.warn('No facility name found in row');
            return;
        }
        
        const existingEntry = existingFacilityMap.get(uniqueIdentifier);

        if (!existingEntry) {
            newFacilities.push({
                campaignNumber,
                data: rowJson,
                type: 'facility',
                uniqueIdentifier,
                uniqueIdAfterProcess: facilityCode || null,
                status: facilityCode ? dataRowStatuses.completed : dataRowStatuses.pending
            });
            newFacilityKeys.add(uniqueIdentifier);
            logger.info(`New facility entry: ${facilityName}`);
        } else {
            let hasChanges = false;
            const existingData = existingEntry.data;

            if (facilityCode && existingData[FACILITY_CODE_KEY] !== facilityCode) {
                existingData[FACILITY_CODE_KEY] = facilityCode;
                existingEntry.uniqueIdAfterProcess = facilityCode;
                existingEntry.status = dataRowStatuses.completed;
                hasChanges = true;
            }

            if (boundaryCodes !== existingData[BOUNDARY_CODE_KEY]) {
                existingData[BOUNDARY_CODE_KEY] = boundaryCodes;
                hasChanges = true;
            }

            if (usage !== existingData[USAGE_KEY]) {
                existingData[USAGE_KEY] = usage;
                hasChanges = true;
            }

            if (rowJson[OUTSIDE_HOUSEHOLD_USAGE_KEY] !== undefined && rowJson[OUTSIDE_HOUSEHOLD_USAGE_KEY] !== existingData[OUTSIDE_HOUSEHOLD_USAGE_KEY]) {
                existingData[OUTSIDE_HOUSEHOLD_USAGE_KEY] = rowJson[OUTSIDE_HOUSEHOLD_USAGE_KEY];
                hasChanges = true;
            }

            let workerChanged = false;
            for (const key of OUTSIDE_HOUSEHOLD_WORKER_KEYS) {
                if (rowJson[OUTSIDE_HOUSEHOLD_CLIENT_REFERENCE_ID_KEY] && (rowJson[key] ?? null) !== (existingData[key] ?? null)) {
                    existingData[key] = rowJson[key];
                    hasChanges = true;
                    workerChanged = true;
                }
            }
            if (workerChanged && usage === usageColumnStatus.active && outsideHouseholdWorkerChanges) {
                outsideHouseholdWorkerChanges.push(existingEntry);
            }

            if (hasChanges) {
                updatedFacilities.push(existingEntry);
                logger.info(`Updated facility entry: ${facilityName}`);
            }
        }
        
        if (usage === usageColumnStatus.active && boundaryCodes) {
            const boundaryList = boundaryCodes.split(',').map((b: string) => b.trim()).filter(Boolean);
            boundaryList.forEach((boundaryCode: string) => {
                facilityBoundaryMappings.push({
                    facilityName: uniqueIdentifier,
                    boundaryCode,
                    active: true
                });
            });
        }
    });

    if (newFacilities.length > 0) {
        logger.info(`Persisting ${newFacilities.length} new facility entries`);
        await persistDataInBatches(newFacilities, config.kafka.KAFKA_SAVE_SHEET_DATA_TOPIC, tenantId);
    }

    if (updatedFacilities.length > 0) {
        logger.info(`Updating ${updatedFacilities.length} existing facility entries`);
        await persistDataInBatches(updatedFacilities, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
    }

    // Boundary mappings are accumulated and diffed once by the caller after all
    // pages — the demap step needs the complete sheet-wide mapping set.
    logger.info(`Facility page processed: ${newFacilities.length} new, ${updatedFacilities.length} updated`);
}

/**
 * Process facility-boundary mappings. When `isDemapEligible` is given, only existing mappings it
 * accepts may be marked for demapping (used to freeze one sheet's links while the other sheet's are
 * diffed normally, when that sheet gave nothing this upload — §task 3).
 */
async function processFacilityBoundaryMappings(
    campaignNumber: string,
    tenantId: string,
    mappings: any[],
    isDemapEligible?: (uniqueIdentifierForData: string) => boolean
): Promise<void> {
    const existingMappings = await getMappingDataRelatedToCampaign('facility', campaignNumber, tenantId);
    const existingMappingSet = new Set(
        existingMappings.map((m: any) => `${m.uniqueIdentifierForData}#${m.boundaryCode}`)
    );

    const newMappings: any[] = [];
    const toBeDemapped: any[] = [];

    mappings.forEach(mapping => {
        const key = `${mapping.facilityName}#${mapping.boundaryCode}`;
        if (!existingMappingSet.has(key)) {
            newMappings.push({
                campaignNumber,
                type: 'facility',
                uniqueIdentifierForData: mapping.facilityName,
                boundaryCode: mapping.boundaryCode,
                mappingId: null,
                status: mappingStatuses.toBeMapped
            });
        }
    });

    // Demap mappings present in DB but absent from the current sheet.
    const sheetMappingSet = new Set(
        mappings.map(m => `${m.facilityName}#${m.boundaryCode}`)
    );

    existingMappings.forEach((existing: any) => {
        if (isDemapEligible && !isDemapEligible(existing.uniqueIdentifierForData)) return;
        const key = `${existing.uniqueIdentifierForData}#${existing.boundaryCode}`;
        if (!sheetMappingSet.has(key) && existing.status !== mappingStatuses.toBeDeMapped) {
            toBeDemapped.push({
                ...existing,
                status: mappingStatuses.toBeDeMapped
            });
        }
    });

    if (newMappings.length > 0) {
        logger.info(`Creating ${newMappings.length} new facility-boundary mappings`);
        await persistDataInBatches(newMappings, config.kafka.KAFKA_SAVE_MAPPING_DATA_TOPIC, tenantId);
    }
    
    if (toBeDemapped.length > 0) {
        logger.info(`Marking ${toBeDemapped.length} facility-boundary mappings for demapping`);
        await persistDataInBatches(toBeDemapped, config.kafka.KAFKA_UPDATE_MAPPING_DATA_TOPIC, tenantId);
    }
}

/**
 * Edit of a created campaign: an Active site keeps its existing project-facility link (its mapping does not
 * change), so a changed frontline worker would not reach the link. Write the new worker onto those links.
 * Links that already carry the same worker are left as they are, so a retry repeats nothing. When a call still fails
 * after httpRequest's retries, the failed link and the ones not attempted after it are marked updateFailed on their
 * mapping rows with the reason, and the mapping reconciler retries them like a link it has to create (the campaign fails
 * only if they still fail after those retries); before that, the new workers must be in campaign data, which the
 * reconciler reads. A failure another try cannot change is marked terminal, so the campaign reports it without retries:
 * two links with the same project and site (not sent; one of them has to be removed), or health-project refusing the
 * link for good. A link that no longer exists, whether not found here or refused as gone, has its row marked to be
 * created again, with the worker. A failed link with no mapping row to mark fails the campaign here, as before, unless
 * it is the extra link of a duplicate pair whose other link was marked. rowsWaitingForRetry: this upload queued earlier
 * failures again, so the rows of links written now are marked done.
 */
async function updateOutsideHouseholdLinkWorkers(
    campaignNumber: CampaignNumber,
    tenantId: TenantId,
    changedSites: any[],
    rowsWaitingForRetry: boolean,
    requestInfo?: RequestInfo
): Promise<void> {
    const wantedByFacilityId = new Map<string, Record<string, any>>();
    for (const entry of changedSites) {
        if (entry?.uniqueIdAfterProcess) {
            wantedByFacilityId.set(entry.uniqueIdAfterProcess, outsideHouseholdLinkAdditionalFields(entry.data));
        }
    }
    const boundaryData = await getRelatedDataWithCampaign('boundary', campaignNumber, tenantId);
    const projectIds = Array.from(new Set(boundaryData.map((b: any) => b?.uniqueIdAfterProcess).filter(Boolean)));
    if (wantedByFacilityId.size === 0 || projectIds.length === 0) return;

    // Project facilities live under the root tenant
    const rootTenantId = tenantId.split('.')[0];
    const searchUrl = `${config.host.projectHost}${config.paths.projectFacilitySearch}`;
    const pageSize = config.mapping.searchPageSize;
    let links: any[] = [];
    try {
        for (let offset = 0; ; offset += pageSize) {
            const response = await httpRequest(
                searchUrl,
                { RequestInfo: requestInfo, ProjectFacility: { projectId: projectIds, facilityId: Array.from(wantedByFacilityId.keys()) } },
                { tenantId: rootTenantId, limit: pageSize, offset, includeDeleted: false },
                'post', undefined, undefined, undefined, true
            );
            const page: any[] = response?.ProjectFacilities || [];
            links.push(...page);
            if (page.length < pageSize) break;
        }
    } catch (error) {
        const reason = `Could not read the site links: ${error instanceof Error ? error.message : String(error)}`;
        const marked = await markSiteLinkWorkerUpdatesFailedBySite(campaignNumber, tenantId,
            changedSites.map((entry: any) => entry?.uniqueIdentifier).filter(Boolean), reason);
        if (marked === 0) throw error;
        await waitForStoredWorkers(campaignNumber, tenantId, changedSites);
        logger.warn(`Campaign ${campaignNumber}: ${reason}; ${marked} site link(s) left to the mapping retry`);
        return;
    }

    links = distinctLinks(links);
    // Rows of the changed sites whose link was not found (it no longer exists): created again, with the worker
    const boundaryCodesWithProject = boundaryData.filter((b: any) => b?.uniqueIdAfterProcess).map((b: any) => b.uniqueIdentifier).filter(Boolean);
    const relinked = await markSiteLinksToCreateAgain(campaignNumber, tenantId, {
        uniqueIdentifiers: changedSites.map((entry: any) => entry?.uniqueIdentifier).filter(Boolean),
        boundaryCodes: boundaryCodesWithProject,
        foundLinkIds: links.map((link: any) => link.id)
    }, 'Site link no longer exists; it will be created again with the frontline worker');

    // Two links with the same project and site: health-project refuses the update of all but one, so none is sent
    const duplicateGroups = duplicateLinkGroups(links);
    const duplicateIds = new Set(duplicateGroups.flat().map((link: any) => link.id));
    const toUpdate = linksNeedingWorkerUpdate(links.filter((link: any) => !duplicateIds.has(link.id)), wantedByFacilityId);
    const result = await updateLinkWorkers(toUpdate, wantedByFacilityId, requestInfo, true);
    const failures: LinkWorkerUpdateFailure[] = [...duplicateGroups.flatMap(duplicateLinkFailures), ...result.failures];
    const { updated, notAttempted } = result;
    const unfinished = new Set([...failures.map((failure) => failure.link.id), ...notAttempted.map((link: any) => link.id)]);
    if (rowsWaitingForRetry) {
        await markSiteLinkWorkerUpdatesDone(campaignNumber, tenantId,
            links.filter((link: any) => wantedByFacilityId.has(link?.facilityId) && !unfinished.has(link.id)).map((link: any) => link.id));
    }
    const missing = failures.filter((failure) => failure.kind === 'missing');
    const gone = await markSiteLinksToCreateAgain(campaignNumber, tenantId, { linkIds: missing.map((failure) => failure.link.id) },
        'Site link no longer exists; it will be created again with the frontline worker');
    const toRecord = [
        ...failures.filter((failure) => failure.kind !== 'missing').map((failure) => ({ mappingId: failure.link.id,
            error: `Frontline worker update failed: ${failure.error}`, terminal: failure.kind === 'permanent' })),
        ...notAttempted.map((link: any) => ({ mappingId: link.id, error: 'Frontline worker update not attempted after an earlier failure' })),
    ];
    if (toRecord.length > 0) {
        const marked = await markSiteLinkWorkerUpdatesFailed(campaignNumber, tenantId, toRecord);
        // The extra link of a duplicate pair has no mapping row of its own; the pair is reported on the row that has one
        const reportedPairs = duplicateGroups.filter((group) => group.some((link: any) => marked.has(link.id)));
        const coveredIds = new Set(reportedPairs.flat().map((link: any) => link.id));
        const unrecorded = toRecord.filter((record) => !marked.has(record.mappingId) && !coveredIds.has(record.mappingId));
        if (unrecorded.length > 0) {
            throw new Error(`Frontline worker update failed on site link(s) ${unrecorded.map((record) => record.mappingId).join(', ')}: ${unrecorded[0].error}`);
        }
    }
    if (unfinished.size > 0 || relinked > 0) {
        await waitForStoredWorkers(campaignNumber, tenantId, changedSites);
        logger.warn(`Campaign ${campaignNumber}: frontline worker update failed on ${failures.length - missing.length} site link(s), `
            + `${notAttempted.length} not attempted, ${relinked + gone} link(s) to create again; left to the mapping flow`);
    }
    logger.info(`Frontline worker updated on ${updated.length} site link(s) of campaign ${campaignNumber}`);
}

/**
 * Waits until campaign data holds the new frontline worker of every changed site (it is written through the persister),
 * because the mapping reconciler retries a failed link update from campaign data. Fails the campaign if it never does.
 */
async function waitForStoredWorkers(campaignNumber: CampaignNumber, tenantId: TenantId, changedSites: any[]): Promise<void> {
    const wanted = new Map<string, Record<string, any>>();
    changedSites.forEach((entry: any) => entry?.uniqueIdentifier && wanted.set(entry.uniqueIdentifier, outsideHouseholdLinkAdditionalFields(entry.data)));
    if (wanted.size === 0) return;
    await pollUntilCountFn(async () => {
        const rows = await getRelatedDataWithUniqueIdentifiers('facility', Array.from(wanted.keys()), tenantId);
        return rows.filter((row: any) => row?.campaignNumber === campaignNumber && wanted.has(row.uniqueIdentifier)
            && sameOutsideHouseholdLinkFields(outsideHouseholdLinkAdditionalFields(row.data), wanted.get(row.uniqueIdentifier) as Record<string, any>)).length;
    }, wanted.size, {
        label: `stored frontline workers of campaign ${campaignNumber}`,
        stallTimeoutMs: config.excelIngestion.persistenceStallTimeoutMs,
        pollIntervalMs: config.excelIngestion.persistencePollIntervalMs
    });
}

/**
 * Users of other campaigns an upload may reuse (matched by phone). A clone's own sheet reuses none, except the users of
 * reuseOnlyFromCampaign (its source) when given.
 */
export function reusableOtherCampaignUsers(users: any[], campaignNumber: string, skipOtherCampaignReuse: boolean,
                                           reuseOnlyFromCampaign?: string): any[] {
    return users
        .filter((u: any) => u.campaignNumber !== campaignNumber)
        .filter((u: any) => !skipOtherCampaignReuse || (!!reuseOnlyFromCampaign && u.campaignNumber === reuseOnlyFromCampaign));
}

/**
 * Returns true when the clone campaign has a newly uploaded sheet (filestoreId differs from the source campaign).
 * Returns false when the borrowed sheet is reused (same filestoreId), allowing HRMS account reuse.
 */
async function isNewSheetUploadedForClone(campaignDetails: any, tenantId: string, currentFileStoreId: string): Promise<boolean> {
    const cloneFromNumber = campaignDetails.additionalDetails.cloneFrom;
    try {
        const resp = await searchProjectTypeCampaignService({ tenantId, campaignNumber: cloneFromNumber });
        const cloneFromCampaign = resp?.CampaignDetails?.[0];
        const cloneFromUnified = cloneFromCampaign?.resources?.find((r: any) => r?.type === 'unified-console-resources');
        if (!cloneFromUnified?.filestoreId) {
            logger.warn(`Clone source campaign ${cloneFromNumber} has no unified-console-resources; treating as new sheet`);
            return true;
        }
        const isNew = cloneFromUnified.filestoreId !== currentFileStoreId;
        logger.info(`Clone campaign (cloneFrom=${cloneFromNumber}): isNewSheet=${isNew}`);
        return isNew;
    } catch (err) {
        logger.warn(`Could not fetch cloneFrom campaign ${cloneFromNumber}; defaulting to skip reuse`, err);
        return true;
    }
}

/**
 * Process campaign users from excel data
 */
async function processCampaignUsersFromExcelData(
    tenantId: string,
    fileStoreId: string,
    localizationMap: Record<string, string>,
    campaignDetails: any
): Promise<number> {
    try {
        logger.info('=== PROCESSING CAMPAIGN USERS FROM EXCEL DATA ===');
        
        const campaignNumber = campaignDetails.campaignNumber;
        const campaignId = campaignDetails.id;
        logger.info(`Processing users for campaign: ${campaignDetails.campaignName}`);

        // Search users sheet data. Two-pass paginated to keep memory bounded:
        //   Pass A (here) — collect phone numbers only (cheap strings).
        //   Pass B (processUsersSimple) — classify + persist per page.
        const userSheetName = getLocalizedSheetName('HCM_ADMIN_CONSOLE_USERS_LIST', localizationMap);
        logger.info(`Searching ${userSheetName} sheet data...`);

        const PHONE_KEY = 'HCM_ADMIN_CONSOLE_USER_PHONE_NUMBER';

        // Pass A — collect phone numbers across all pages (no rowjson retained).
        const phoneNumbers: string[] = [];
        const userRowTotal = await forEachSheetDataPage(
            tenantId,
            campaignId,
            fileStoreId,
            userSheetName,
            getSheetFetchPageSize(),
            (rows) => {
                for (const row of rows) {
                    const rowJson = row?.rowjson || {};
                    const phone = rowJson[PHONE_KEY];
                    const trimmed = phone ? String(phone).trim() : null;
                    if (trimmed && trimmed !== "") phoneNumbers.push(trimmed);
                }
            }
        );

        if (userRowTotal === 0) {
            logger.info('No users sheet data found');
            return 0;
        }

        logger.info(`Found ${userRowTotal} records in users sheet`);

        if (phoneNumbers.length === 0) {
            logger.info('No phone numbers found in user sheet data');
            return 0;
        }

        logger.info(`Processing ${phoneNumbers.length} unique phone numbers`);

        let skipOtherCampaignReuse = false;
        let reuseOnlyFromCampaign: string | undefined;
        const isCloneCampaign = !!campaignDetails?.additionalDetails?.cloneFrom && !campaignDetails?.parentId;
        if (isCloneCampaign) {
            skipOtherCampaignReuse = await isNewSheetUploadedForClone(campaignDetails, tenantId, fileStoreId);
            // A clone's own sheet may still carry its source's users (e.g. a template that added or dropped Outside Household)
            if (skipOtherCampaignReuse && config.mapping?.cloneReuseSourceUsersOnNewSheet) {
                reuseOnlyFromCampaign = campaignDetails.additionalDetails.cloneFrom;
            }
        }

        const count = await processUsersSimple(tenantId, campaignId, fileStoreId, userSheetName, phoneNumbers, campaignNumber, skipOtherCampaignReuse, reuseOnlyFromCampaign);

        logger.info('=== CAMPAIGN USERS PROCESSING COMPLETED ===');
        return count;

    } catch (error) {
        logger.error('Error processing campaign users from excel data:', error);
        throw error;
    }
}

/**
 * Simple user processing - handles both data persistence and mappings
 */
async function processUsersSimple(
    tenantId: string,
    referenceId: string,
    fileStoreId: string,
    userSheetName: string,
    phoneNumbers: any[],
    campaignNumber: string,
    skipOtherCampaignReuse: boolean = false,
    reuseOnlyFromCampaign?: string
): Promise<number> {
    const PHONE_KEY = 'HCM_ADMIN_CONSOLE_USER_PHONE_NUMBER';
    const BOUNDARY_KEY = 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE';
    const USAGE_KEY = 'HCM_ADMIN_CONSOLE_USER_USAGE';

    // Existing users from the current campaign plus the cross-campaign reuse map —
    // one batched lookup over all phones collected in Pass A, built once and reused across pages.
    const currentCampaignUsers = await getRelatedDataWithCampaign("user", campaignNumber, tenantId);
    const currentUserMap = new Map(
        currentCampaignUsers.map((u: any) => [String(u?.data?.[PHONE_KEY]), u])
    );

    // With skipOtherCampaignReuse, only users of reuseOnlyFromCampaign (a clone's source) may be reused, if given
    const otherCampaignUsers = skipOtherCampaignReuse && !reuseOnlyFromCampaign
        ? []
        : await getRelatedDataWithUniqueIdentifiers("user", phoneNumbers, tenantId, dataRowStatuses.completed);
    const otherUserMap = new Map(
        reusableOtherCampaignUsers(otherCampaignUsers, campaignNumber, skipOtherCampaignReuse, reuseOnlyFromCampaign)
            .map((u: any) => [String(u?.data?.[PHONE_KEY]), u])
    );

    // Cross-page accumulators: mappings, sheet-invalid phones, and running counts.
    // usersToSave/usersToUpdate are page-local (persisted per page).
    const userBoundaryMappings: any[] = [];
    // Phones whose sheet row is sheet-invalid. handleUserBoundaryMappings uses
    // this to preserve their existing mappings (don't demap a user just because
    // a later sheet upload had a validation error on their row).
    const invalidUserPhones = new Set<string>();
    // Phones explicitly present in this upload with a recognized usage value.
    // handleUserBoundaryMappings only demaps phones in this set — absence from
    // the sheet preserves existing mappings (incl. adopted external staff).
    const sheetUserPhones = new Set<string>();
    let savedCount = 0;
    let updatedCount = 0;

    // Pass B: classify + persist each page using the prebuilt lookups,
    // so the full user sheet is never held in memory at once.
    await forEachSheetDataPage(
        tenantId,
        referenceId,
        fileStoreId,
        userSheetName,
        getSheetFetchPageSize(),
        async (rows) => {
    const usersToSave: any[] = [];
    const usersToUpdate: any[] = [];

    rows.forEach(record => {
        const rowJson = record.rowjson || {};
        const phoneNumber = String(rowJson[PHONE_KEY]).trim();
        const boundaryCode = rowJson[BOUNDARY_KEY];
        const usage = rowJson[USAGE_KEY];

        if (!phoneNumber || phoneNumber === 'undefined') return;

        // excel-ingestion tags rowjson with #status# = INVALID for rows that
        // failed sheet validation. We persist those rows so they appear in the
        // credential sheet, but skip HRMS creation and mapping for them.
        const sheetRowStatus = rowJson?.[campaignDataRowFields.status];
        const isInvalidFromSheet = sheetRowStatus === sheetDataRowStatuses.INVALID;
        if (isInvalidFromSheet) invalidUserPhones.add(phoneNumber);
        if (!isInvalidFromSheet && (usage === usageColumnStatus.active || usage === usageColumnStatus.inactive)) {
            sheetUserPhones.add(phoneNumber);
        }

        const currentUser = currentUserMap.get(phoneNumber);
        const otherUser = otherUserMap.get(phoneNumber);

        if (currentUser) {
            if (isInvalidFromSheet) {
                if (currentUser.status === dataRowStatuses.completed) {
                    // This user already exists in HRMS.  A later re-upload that
                    // has a validation error on their row must NOT overwrite a
                    // working user's boundary/usage or discard their credentials.
                    logger.info(`Sheet-invalid row for completed user (serviceUuid ${currentUser?.uniqueIdAfterProcess}); preserving existing record and mappings`);
                    return;
                }
                // The user is failed or pending and the new sheet row is invalid.
                // Tag their DB record as INVALID so the HRMS dispatch filter
                // (data["#status#"] !== INVALID) blocks any retry attempt.
                const updatedRecord = {
                    ...currentUser,
                    status: dataRowStatuses.failed,
                    data: {
                        ...currentUser.data,
                        [campaignDataRowFields.status]: sheetDataRowStatuses.INVALID,
                        [campaignDataRowFields.errorDetails]:
                            rowJson[campaignDataRowFields.errorDetails] ||
                            currentUser.data[campaignDataRowFields.errorDetails] ||
                            "",
                    },
                };
                usersToUpdate.push(updatedRecord);
                logger.info(`Sheet-invalid row for failed/pending user; updated to INVALID to block HRMS retry`);
                return;
            }
            // User exists in current campaign - check if boundary and usage need to be updated
            const existingBoundary = currentUser.data[BOUNDARY_KEY];
            const existingUsage = currentUser.data[USAGE_KEY];
            if (boundaryCode !== existingBoundary || usage !== existingUsage) {
                const updatedData = { ...currentUser.data, [BOUNDARY_KEY]: boundaryCode, [USAGE_KEY]: usage };
                usersToUpdate.push({
                    ...currentUser,
                    data: updatedData,
                });
                logger.info(`Updated boundary for user (serviceUuid ${currentUser?.uniqueIdAfterProcess}): ${existingBoundary} -> ${boundaryCode}`);
            }
        } else if (otherUser && !isInvalidFromSheet) {
            // User exists in other campaign - reuse with all fields preserved except boundary and usage
            const reusedData = { ...otherUser.data, [BOUNDARY_KEY]: boundaryCode, [USAGE_KEY]: usage };

            usersToSave.push({
                campaignNumber,
                data: reusedData,
                type: 'user',
                uniqueIdentifier: phoneNumber,
                uniqueIdAfterProcess: otherUser.uniqueIdAfterProcess,
                status: dataRowStatuses.completed
            });
            logger.info(`Reused user (serviceUuid ${otherUser?.uniqueIdAfterProcess}) from other campaign with new boundary: ${boundaryCode}`);
        } else if (isInvalidFromSheet) {
            // Sheet-invalid new user — persist as failed (visible in credential sheet),
            // skip HRMS, skip boundary mapping creation.
            usersToSave.push({
                campaignNumber,
                data: rowJson,
                type: 'user',
                uniqueIdentifier: phoneNumber,
                uniqueIdAfterProcess: null,
                status: dataRowStatuses.failed
            });
            logger.info(`Skipping HRMS for invalid user; marked failed for credential sheet visibility`);
        } else {
            // Completely new valid user
            usersToSave.push({
                campaignNumber,
                data: rowJson,
                type: 'user',
                uniqueIdentifier: phoneNumber,
                uniqueIdAfterProcess: null,
                status: dataRowStatuses.pending
            });
            logger.info(`Added new user for boundary ${boundaryCode}`);
        }

        // Boundary mappings: only for valid active users. Invalid rows skip
        // mapping entirely so the staff-creation step doesn't cascade-fail.
        if (!isInvalidFromSheet && usage === usageColumnStatus.active && boundaryCode) {
            const boundaries = boundaryCode.split(',').map((b: string) => b.trim()).filter(Boolean);
            boundaries.forEach((boundary : String ) => {
                userBoundaryMappings.push({
                    phoneNumber,
                    boundaryCode: boundary,
                    active: true
                });
            });
        }
    });

            if (usersToSave.length > 0) {
                logger.info(`Persisting ${usersToSave.length} user records`);
                await persistDataInBatches(usersToSave, config.kafka.KAFKA_SAVE_SHEET_DATA_TOPIC, tenantId);
                savedCount += usersToSave.length;
            }

            if (usersToUpdate.length > 0) {
                logger.info(`Updating ${usersToUpdate.length} user records`);
                await persistDataInBatches(usersToUpdate, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
                updatedCount += usersToUpdate.length;
            }
        }
    );

    // Handle boundary mappings once across all pages — invalidUserPhones lets the
    // helper preserve mappings for users whose sheet row failed validation.
    await handleUserBoundaryMappings(campaignNumber, tenantId, userBoundaryMappings, invalidUserPhones, sheetUserPhones);

    logger.info(`User processing completed: ${savedCount} saved, ${updatedCount} updated, ${userBoundaryMappings.length} mappings processed`);
    return savedCount + updatedCount;
}

/**
 * Handle user boundary mappings — demap is sheet-presence-driven, never
 * absence-driven: only phones in `sheetUserPhones` (explicitly Active or
 * Inactive in this upload) can be demapped. An Inactive phone contributes no
 * new mapping keys so all its mappings demap; an Active phone demaps only
 * stale boundaries. Phones absent from the sheet keep their mappings —
 * including staff adopted from health-project that PF never created.
 * `invalidUserPhones` preserves mappings for sheet-invalid rows.
 */
export async function handleUserBoundaryMappings(
    campaignNumber: string,
    tenantId: string,
    newMappings: any[],
    invalidUserPhones: Set<string> = new Set(),
    sheetUserPhones: Set<string> = new Set()
): Promise<void> {
    // Get existing mappings for this campaign
    const existingMappings = await getMappingDataRelatedToCampaign('user', campaignNumber, tenantId);
    const existingMappingByKey = new Map<string, any>(
        existingMappings.map((m: any) => [`${m.uniqueIdentifierForData}#${m.boundaryCode}`, m])
    );

    // Prepare new mappings to be created, and skipped rows to revive
    const mappingsToCreate: any[] = [];
    // A prior run marks a staff row `skipped` when its user had no HRMS id yet.
    // `skipped` is terminal and the reconciler never revives it, so on retry —
    // once the user is created — the existing row must be flipped back to
    // toBeMapped or the user is never assigned to the project.
    const mappingsToRevive: any[] = [];
    const newMappingSet = new Set();

    newMappings.forEach(mapping => {
        const key = `${mapping.phoneNumber}#${mapping.boundaryCode}`;
        newMappingSet.add(key);

        const existing = existingMappingByKey.get(key);
        if (!existing) {
            mappingsToCreate.push({
                campaignNumber,
                type: 'user',
                uniqueIdentifierForData: mapping.phoneNumber,
                boundaryCode: mapping.boundaryCode,
                mappingId: null,
                status: mappingStatuses.toBeMapped
            });
        } else if (existing.status === mappingStatuses.skipped) {
            mappingsToRevive.push({
                ...existing,
                status: mappingStatuses.toBeMapped
            });
        }
    });

    // Prepare mappings to be demapped — only for phones explicitly present in
    // this upload (Active/Inactive). Absent phones are preserved so partial or
    // target-only updates never tear down mappings PF didn't create.
    const mappingsToDemap: any[] = [];
    existingMappings.forEach((existing: any) => {
        if (invalidUserPhones.has(existing.uniqueIdentifierForData)) return;
        if (!sheetUserPhones.has(existing.uniqueIdentifierForData)) return;
        const key = `${existing.uniqueIdentifierForData}#${existing.boundaryCode}`;
        if (!newMappingSet.has(key) && existing.status !== mappingStatuses.toBeDeMapped) {
            mappingsToDemap.push({
                ...existing,
                status: mappingStatuses.toBeDeMapped
            });
        }
    });
    
    // Persist mapping changes
    if (mappingsToCreate.length > 0) {
        logger.info(`Creating ${mappingsToCreate.length} new user-boundary mappings`);
        await persistDataInBatches(mappingsToCreate, config.kafka.KAFKA_SAVE_MAPPING_DATA_TOPIC, tenantId);
    }

    if (mappingsToRevive.length > 0) {
        logger.info(`Reviving ${mappingsToRevive.length} skipped user-boundary mappings for retry`);
        await persistDataInBatches(mappingsToRevive, config.kafka.KAFKA_UPDATE_MAPPING_DATA_TOPIC, tenantId);
    }

    if (mappingsToDemap.length > 0) {
        logger.info(`Demapping ${mappingsToDemap.length} user-boundary mappings`);
        await persistDataInBatches(mappingsToDemap, config.kafka.KAFKA_UPDATE_MAPPING_DATA_TOPIC, tenantId);
    }
}

/**
 * Trigger background resource creation flow after data processing
 */
async function triggerBackgroundResourceCreationFlow(
    tenantId: string,
    campaignDetails: any,
    parentCampaign: any,
    locale: string,
    createdByEmail?: string,
    requestInfo?: RequestInfo,
    expectedUserCount?: number,
    expectedBoundaryCount?: number,
    expectedFacilityCount?: number,
): Promise<void> {
    try {
        const useruuid = campaignDetails?.auditDetails?.createdBy;
        const campaignNumber = campaignDetails.campaignNumber;
        
        logger.info(`Triggering background resource creation for campaign: ${campaignDetails.campaignName} (${campaignNumber})`);
        if (parentCampaign) {
            logger.info(`With parent campaign: ${parentCampaign.campaignName}`);
        }

        const excludeForUnifiedFlow = [
            allProcesses.attendanceRegisterCreation,
            allProcesses.attendanceRegisterAttendeeCreation,
        ];
        await prepareProcessesInDb(campaignNumber, tenantId, useruuid, excludeForUnifiedFlow);
        
        // Detached via setImmediate: this heavy create flow must NOT block the Kafka handler
        // (a multi-minute eachMessage risks session-timeout rebalance). It is therefore not
        // offset-protected — convergence relies on handler idempotency + the reconciler/poller.
        setImmediate(async () => {
            try {
                logger.info('=== BACKGROUND RESOURCE CREATION FLOW STARTED ===');

                const campaignAlreadyFailed = { value: false };

                logger.info('Creating projects, facilities, and users in parallel with data completion monitoring...');
                await Promise.all([
                    createProjectsFromBoundaryData(campaignDetails, tenantId, requestInfo, expectedBoundaryCount),
                    createFacilitiesFromFacilityData(campaignDetails, tenantId, requestInfo, expectedFacilityCount),
                    createUsersFromUserData(campaignDetails, tenantId, requestInfo, expectedUserCount),
                    monitorCampaignDataCompletion(campaignDetails.campaignNumber, tenantId, campaignDetails.id, campaignAlreadyFailed, useruuid, requestInfo)
                ]);
                
                // Check if campaign failed during data creation
                if (campaignAlreadyFailed.value) {
                    logger.info('Campaign already failed during data creation. Stopping background flow.');
                    return;
                }
                
                // Wait 10 seconds before starting mapping process
                logger.info('=== WAITING 10 SECONDS BEFORE STARTING MAPPING PROCESS ===');
                await new Promise(resolve => setTimeout(resolve, 10000));
                
                // Start mapping process via the convergence-driven reconciler
                logger.info('=== STARTING MAPPING RECONCILIATION ===');
                await runMappingReconciler(campaignDetails, useruuid, tenantId, requestInfo, campaignAlreadyFailed);
                
                // Check if campaign failed during mapping
                if (campaignAlreadyFailed.value) {
                    logger.info('Campaign already failed during mapping. Stopping background flow.');
                    return;
                }
                
                // Generate user credentials and trigger email flow
                logger.info('=== STARTING USER CREDENTIAL GENERATION ===');
                await userCredGeneration(campaignDetails, useruuid, locale);
                
                // Check if campaign failed during credential generation
                if (campaignAlreadyFailed.value) {
                    logger.info('Campaign already failed during credential generation. Stopping background flow.');
                    return;
                }
                
                logger.info('=== TRIGGERING USER CREDENTIAL EMAIL FLOW ===');
                const requestInfoObject = { RequestInfo: { ...(requestInfo || {}), userInfo: { ...((requestInfo as any)?.userInfo || {}), tenantId, uuid: useruuid }, msgId: `${new Date().getTime()}|${locale || config?.localisation?.defaultLocale}` } };

                triggerUserCredentialEmailFlow({
                    RequestInfo: requestInfoObject.RequestInfo,
                    CampaignDetails: campaignDetails,
                    parentCampaign: parentCampaign
                },  createdByEmail
            );
                
                logger.info('=== BACKGROUND RESOURCE CREATION FLOW COMPLETED SUCCESSFULLY ===');

                // Mark any resource detail rows still at toCreate as completed.
                // For unified template child campaigns, resources are copied from the parent
                // with status=toCreate but never go through the task system — close them out here.
                await markAllToCreateResourcesAsCompleted(campaignDetails.id, tenantId, useruuid);

                // Mark campaign as completed if not failed
                await markCampaignCompletedConditionally(campaignDetails, parentCampaign, useruuid, tenantId);
                
            } catch (error) {
                logger.error('Error in background resource creation flow:', error);
                try {
                    const mockRequestBody = {
                        CampaignDetails: campaignDetails,
                        RequestInfo: { userInfo: { uuid: useruuid } }
                    };
                    await enrichAndPersistCampaignWithError(mockRequestBody, error);
                } catch (errorHandlingError) {
                    logger.error('Error in error handling:', errorHandlingError);
                }
            }
        });
        
        logger.info('Background resource creation flow triggered successfully');
        
    } catch (error) {
        logger.error('Error triggering background resource creation flow:', error);
        throw error;
    }
}

/**
 * Create projects from boundary data following the same pattern as boundary-processClass
 */
async function createProjectsFromBoundaryData(campaignDetails: any, tenantId: string, requestInfo?: RequestInfo, expectedBoundaryCount?: number): Promise<void> {
    try {
        const campaignNumber = campaignDetails.campaignNumber;

        const MdmsCriteria = {
            MdmsCriteria: {
                tenantId,
                schemaCode: "HCM-ADMIN-CONSOLE.targetConfigs",
                uniqueIdentifiers: [campaignDetails.projectType]
            }
        };

        const response = await searchMDMSDataViaV2Api(MdmsCriteria, true);
        if (!response?.mdms?.[0]?.data) {
            logger.error(`Target Config not found for ${campaignDetails.projectType}`);
            return;
        }
        const targetConfig = response.mdms[0].data;

        const boundaryRelationshipResponse: any = await searchBoundaryRelationshipData(
            tenantId, campaignDetails.hierarchyType, true, true, false
        );
        const boundaries = campaignDetails?.boundaries || [];
        const boundaryChildren: Record<string, boolean> = boundaries.reduce((acc: any, boundary: any) => {
            acc[boundary.code] = boundary.includeAllChildren;
            return acc;
        }, {});
        const boundaryCodes: any = new Set(boundaries.map((b: any) => b.code));
        await populateBoundariesRecursively(
            boundaryRelationshipResponse?.TenantBoundary?.[0]?.boundary?.[0],
            boundaries,
            boundaryChildren[boundaryRelationshipResponse?.TenantBoundary?.[0]?.boundary?.[0]?.code],
            boundaryCodes,
            boundaryChildren
        );
        
        // Poll until boundary rows are persisted by the Kafka consumer before reading them.
        // Boundary rows are written via Kafka from processBoundaryDataInCampaignTable; without
        // this poll, the rows may not be in DB yet when the setImmediate fires.
        const currentBoundaryData = expectedBoundaryCount && expectedBoundaryCount > 0
            ? await pollUntilCount(
                () => getRelatedDataWithCampaign('boundary', campaignNumber, tenantId),
                expectedBoundaryCount,
                // Stall-based: wait as long as rows keep landing; fail only on no progress.
                { label: 'boundary data', stallTimeoutMs: config.excelIngestion.persistenceStallTimeoutMs, pollIntervalMs: config.excelIngestion.persistencePollIntervalMs }
              )
            : await getRelatedDataWithCampaign('boundary', campaignNumber, tenantId);

        logger.info(`Found ${currentBoundaryData.length} boundary records for project creation`);

        if (currentBoundaryData.length === 0) {
            logger.warn('No boundary data found for project creation');
            return;
        }

        await createAndUpdateProjects(currentBoundaryData, campaignDetails, boundaries, targetConfig, requestInfo);
        
        logger.info('Project creation from boundary data completed successfully');
        
    } catch (error) {
        logger.error('Error creating projects from boundary data:', error);
        throw error;
    }
}

/**
 * Create and update projects following boundary-processClass pattern
 */
async function createAndUpdateProjects(currentBoundaryData: any[], campaignDetails: any, boundaries: any, targetConfig: any, requestInfo?: RequestInfo): Promise<void> {
    try {
        logger.info('Creating and updating projects...');

        const boundaryChildrenToTypeAndParentMap: any = getBoundaryChildrenToTypeAndParentMap(boundaries, currentBoundaryData);

        const { projectCreateBody, Projects } = await prepareProjectCreationContext(campaignDetails, requestInfo);

        // Topological order guarantees parent projects are created before their children.
        const sortedBoundaryData = topologicallySortBoundaries(currentBoundaryData, boundaryChildrenToTypeAndParentMap);

        // Log status summary to diagnose 0-boundary scenarios.
        const statusSummary = sortedBoundaryData.reduce((acc: any, d: any) => {
            const key = `${d?.status || 'unknown'}${d?.uniqueIdAfterProcess ? '+projectId' : ''}`;
            acc[key] = (acc[key] || 0) + 1;
            return acc;
        }, {});
        logger.info(`Boundary data status summary: ${JSON.stringify(statusSummary)}`);

        // No uniqueIdAfterProcess => needs create; has one => needs update.
        const sortedBoundaryDataForCreate = sortedBoundaryData.filter((d: any) => !d?.uniqueIdAfterProcess && (d?.status == dataRowStatuses.pending || d?.status == dataRowStatuses.failed));
        const sortedBoundaryDataForUpdate = sortedBoundaryData.filter((d: any) => d?.uniqueIdAfterProcess && (d?.status == dataRowStatuses.pending || d?.status == dataRowStatuses.failed));
        
        const useruuid = campaignDetails?.auditDetails?.createdBy;
        
        logger.info(`Processing ${sortedBoundaryDataForCreate.length} boundaries for project creation`);
        logger.info(`Processing ${sortedBoundaryDataForUpdate.length} boundaries for project updates`);

        await processProjectCreationInOrder(sortedBoundaryDataForCreate, campaignDetails?.tenantId, campaignDetails?.campaignNumber, targetConfig, projectCreateBody, Projects, boundaryChildrenToTypeAndParentMap, useruuid, requestInfo);

        await processProjectUpdateInOrder(sortedBoundaryDataForUpdate, campaignDetails?.tenantId, campaignDetails?.campaignNumber, targetConfig, useruuid, requestInfo);
        
        logger.info('Project creation and updates completed successfully');
        
    } catch (error) {
        logger.error('Error in createAndUpdateProjects:', error);
        throw error;
    }
}

/**
 * Get boundary children to type and parent map from boundaries and current data
 */
function getBoundaryChildrenToTypeAndParentMap(boundaries: any[], currentBoundaryData: any[]) {
    const boundaryToProjectId = currentBoundaryData.reduce((acc: Record<string, string>, boundary: any) => {
        const code = boundary?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
        const id = boundary?.uniqueIdAfterProcess;

        if (code && id) {
            acc[code] = id;
        }

        return acc;
    }, {});
    
    const boundaryChildrenToTypeAndParentMap = boundaries.reduce(
        (acc: any, boundary: any) => {
            const code = boundary?.code;
            if (code) {
                acc[code] = {
                    type: boundary?.type || "",
                    parent: boundary?.parent || null,
                    projectId: boundaryToProjectId[code] || null
                };
            }
            return acc;
        },
        {}
    );
    return boundaryChildrenToTypeAndParentMap;
}

/**
 * Prepare project creation context with enriched project details
 */
async function prepareProjectCreationContext(campaignDetails: any, requestInfo?: RequestInfo) {
    const MdmsCriteria : any = {
        tenantId: campaignDetails?.tenantId,
        schemaCode: "HCM-PROJECT-TYPES.projectTypes",
        filters: {
            code: campaignDetails?.projectType
        }
    };

    const mdmsResponse = await searchMDMSDataViaV2Api(MdmsCriteria, true);
    if (!mdmsResponse?.mdms?.[0]?.data) {
        throw new Error(`Error in fetching project types from mdms`);
    }

    const Projects = enrichProjectDetailsFromCampaignDetails(campaignDetails, mdmsResponse?.mdms?.[0]?.data);
    const projectCreateBody = {
        RequestInfo: { ...(requestInfo || {}), userInfo: { uuid: campaignDetails?.auditDetails?.createdBy } },
        Projects
    };

    return { projectCreateBody, Projects };
}

/**
 * Topologically sort boundaries to ensure parent projects are created before child projects
 */
function topologicallySortBoundaries(currentBoundaryData: any[], boundaryMap: Record<string, { parent: string | null }>) {
    const graph: Record<string, string[]> = {};
    const inDegree: Record<string, number> = {};

    for (const bd of currentBoundaryData) {
        const code = bd?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
        const parent : any = boundaryMap?.[code]?.parent;

        if (!graph[parent]) graph[parent] = [];
        graph[parent].push(code);

        inDegree[code] = (inDegree[code] || 0) + 1;
        if (!(parent in inDegree)) inDegree[parent] = 0;
    }

    const queue = Object.entries(inDegree)
        .filter(([_, deg]) => deg === 0)
        .map(([code]) => code);

    const sortedCodes: string[] = [];
    while (queue.length) {
        const current = queue.shift();
        if (!current || current === "undefined") continue;
        sortedCodes.push(current);
        for (const neighbor of graph[current] || []) {
            inDegree[neighbor]--;
            if (inDegree[neighbor] === 0) queue.push(neighbor);
        }
    }

    const codeToDataMap = Object.fromEntries(
        currentBoundaryData.map(bd => [bd?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"], bd])
    );

    return sortedCodes.map(code => codeToDataMap[code]).filter(Boolean);
}

/**
 * Process project creation level-wise with batching for performance
 */
async function processProjectCreationInOrder(
    sortedBoundaryData: any[],
    tenantId: string,
    campaignNumber: string,
    targetConfig: any,
    projectCreateBody: any,
    Projects: any,
    boundaryMap: Record<string, { type: string; parent: string | null; projectId?: string }>,
    useruuid: string,
    requestInfo?: RequestInfo
) {
    logger.info("Processing project creation level-wise with batching");

    const boundariesByLevel = groupBoundariesByLevel(sortedBoundaryData, boundaryMap);

    logger.info(`Grouped boundaries into ${boundariesByLevel.length} levels`);

    // Bulk path: one adopt search + array-payload creates per level (parents still created
    // before children). Opt-in via config; the legacy per-boundary loop stays the default.
    if (config.project.bulkCreateChunkSize > 0) {
        await processProjectCreationInOrderBulk(boundariesByLevel, tenantId, campaignNumber, targetConfig, projectCreateBody, Projects, boundaryMap, useruuid, requestInfo);
        return;
    }

    // Levels run sequentially (parents before children); boundaries within a level run in bounded batches.
    for (let levelIndex = 0; levelIndex < boundariesByLevel.length; levelIndex++) {
        const levelBoundaries = boundariesByLevel[levelIndex];
        logger.info(`Processing level ${levelIndex + 1}: ${levelBoundaries.length} boundaries`);

        await processLevelInBatches(
            levelBoundaries,
            tenantId,
            campaignNumber,
            targetConfig,
            projectCreateBody,
            Projects,
            boundaryMap,
            useruuid,
            levelIndex + 1,
            requestInfo
        );
        
        logger.info(`✅ Level ${levelIndex + 1} completed`);
    }
    
    logger.info("All levels project creation completed");
}

const PROJECT_BOUNDARY_CODE = "HCM_ADMIN_CONSOLE_BOUNDARY_CODE";

/** Run a worker over items in bounded-concurrency windows (order not preserved). */
export async function runBoundedProject<T>(items: T[], concurrency: number, worker: (item: T) => Promise<void>, paceDelayMs: number = 0): Promise<void> {
    const size = concurrency > 0 ? concurrency : 1;
    for (let i = 0; i < items.length; i += size) {
        await Promise.all(items.slice(i, i + size).map(worker));
        // Throttle between waves so the async persister/DB write queue drains instead of being flooded.
        if (paceDelayMs > 0 && i + size < items.length) {
            await new Promise(resolve => setTimeout(resolve, paceDelayMs));
        }
    }
}

/**
 * One paginated search for every project already created under this campaign (referenceID),
 * returning boundaryCode -> projectId. Replaces the per-boundary adopt search so a re-drive
 * (redelivery / retry) is idempotent with a handful of calls instead of one per boundary.
 */
export async function fetchAllProjectsByReferenceId(campaignNumber: string, tenantId: string, requestInfo: any): Promise<Map<string, string>> {
    const map = new Map<string, string>();
    const pageSize = config.project.searchPageSize;
    let offset = 0;
    while (true) {
        const body = { RequestInfo: requestInfo, Projects: [{ referenceID: campaignNumber, tenantId }] };
        const params = { tenantId, offset, limit: pageSize };
        const resp = await httpRequest(config.host.projectHost + config.paths.projectSearch, body, params);
        const items: any[] = resp?.Project ?? resp?.Projects ?? [];
        for (const p of items) {
            const boundary = p?.address?.boundary;
            if (boundary && p?.id) map.set(boundary, p.id);
        }
        if (items.length < pageSize) break;
        offset += pageSize;
    }
    return map;
}

/** Build the Project create payload for one boundary (address, parent id, targets, referenceID). */
function buildProjectTemplateForBoundary(boundaryData: any, boundaryMap: Record<string, { type: string; parent: string | null; projectId?: string }>, targetConfig: any, Projects: any, campaignNumber: string, tenantId: string): any {
    const data = boundaryData?.data;
    const boundaryCode = data?.[PROJECT_BOUNDARY_CODE];
    const projectTemplate = JSON.parse(JSON.stringify(Projects[0]));
    projectTemplate.address = { tenantId, boundary: boundaryCode, boundaryType: boundaryMap[boundaryCode]?.type };
    const parent = boundaryMap?.[boundaryCode]?.parent;
    projectTemplate.parent = parent ? (boundaryMap?.[parent]?.projectId ?? null) : null;
    projectTemplate.referenceID = campaignNumber;
    const targetMap: Record<string, number> = {};
    for (const beneficiary of targetConfig.beneficiaries) {
        for (const col of beneficiary.columns) {
            const value = data[col];
            if (value == 0 || value) {
                targetMap[beneficiary.beneficiaryType] = (targetMap[beneficiary.beneficiaryType] || 0) + value;
            } else {
                logger.warn(`Target missing for beneficiary ${beneficiary.beneficiaryType}, column ${col}, boundary ${boundaryCode}`);
            }
        }
    }
    projectTemplate.targets = Object.entries(targetMap).map(([key, val]) => ({ beneficiaryType: key, targetNo: val }));
    return projectTemplate;
}

/**
 * Bulk create every project in one hierarchy level: confirm the (few, distinct) parent projects
 * are persisted, adopt any that already exist, then create the rest via chunked array-payload
 * /project/v1/_create calls (ids returned synchronously, mapped back to boundaries by
 * address.boundary). Row status + sheet updates are preserved; a failed chunk fails only its rows.
 */
export async function createLevelBulk(
    levelBoundaries: any[],
    tenantId: string,
    campaignNumber: string,
    targetConfig: any,
    projectCreateBody: any,
    Projects: any,
    boundaryMap: Record<string, { type: string; parent: string | null; projectId?: string }>,
    useruuid: string,
    existingByBoundary: Map<string, string>,
    requestInfo?: RequestInfo
): Promise<void> {
    // 1. Confirm the distinct parent projects (created in the previous level) are persisted —
    //    once per parent, not once per child, so leaf-heavy levels pay almost nothing.
    if (!config.values.skipParentProjectConfirmation) {
        const parentIds = new Set<string>();
        for (const bd of levelBoundaries) {
            const code = bd?.data?.[PROJECT_BOUNDARY_CODE];
            const parent = boundaryMap?.[code]?.parent;
            const pid = parent ? boundaryMap?.[parent]?.projectId : undefined;
            if (pid) parentIds.add(pid);
        }
        await runBoundedProject([...parentIds], config.project.bulkCreateConcurrency, (pid) =>
            confirmProjectParentCreation(tenantId, useruuid, pid, requestInfo));
    }

    // 2. Partition: adopt existing, fail rows whose parent has no project id, queue the rest.
    const sheetRows: any[] = [];
    const toCreate: { boundaryData: any; code: string; template: any }[] = [];
    for (const boundaryData of levelBoundaries) {
        const code = boundaryData?.data?.[PROJECT_BOUNDARY_CODE];
        const adoptedId = existingByBoundary.get(code) ?? boundaryMap?.[code]?.projectId;
        if (adoptedId) {
            if (boundaryMap[code]) boundaryMap[code].projectId = adoptedId;
            boundaryData.uniqueIdAfterProcess = adoptedId;
            boundaryData.status = dataRowStatuses.completed;
            sheetRows.push(boundaryData);
            continue;
        }
        const parent = boundaryMap?.[code]?.parent;
        if (parent && !boundaryMap?.[parent]?.projectId) {
            logger.error(`Parent ${parent} of boundary ${code} has no project id — cannot create child project`);
            boundaryData.status = dataRowStatuses.failed;
            sheetRows.push(boundaryData);
            continue;
        }
        toCreate.push({ boundaryData, code, template: buildProjectTemplateForBoundary(boundaryData, boundaryMap, targetConfig, Projects, campaignNumber, tenantId) });
    }

    // 3. Chunked array-payload creates. The response carries each created project with its id and
    //    address.boundary, so ids are mapped back by boundary code (no ordering assumption).
    const CHUNK = config.project.bulkCreateChunkSize;
    const chunks: { boundaryData: any; code: string; template: any }[][] = [];
    for (let i = 0; i < toCreate.length; i += CHUNK) chunks.push(toCreate.slice(i, i + CHUNK));
    await runBoundedProject(chunks, config.project.bulkCreateConcurrency, async (chunk) => {
        const requestBody = JSON.parse(JSON.stringify(projectCreateBody));
        requestBody.Projects = chunk.map(c => c.template);
        try {
            const resp = await httpRequest(config.host.projectHost + config.paths.projectCreate, requestBody, undefined, undefined, undefined, undefined, undefined, true);
            const created: any[] = resp?.Project ?? resp?.Projects ?? [];
            const byBoundary = new Map<string, string>();
            for (const p of created) {
                const boundary = p?.address?.boundary;
                if (boundary && p?.id) byBoundary.set(boundary, p.id);
            }
            for (const c of chunk) {
                const id = byBoundary.get(c.code);
                if (id) {
                    if (boundaryMap[c.code]) boundaryMap[c.code].projectId = id;
                    c.boundaryData.uniqueIdAfterProcess = id;
                    c.boundaryData.status = dataRowStatuses.completed;
                } else {
                    logger.error(`Bulk project create: no id returned for boundary ${c.code}`);
                    c.boundaryData.status = dataRowStatuses.failed;
                }
                sheetRows.push(c.boundaryData);
            }
        } catch (error) {
            logger.error(`Bulk project create failed for a chunk of ${chunk.length}: ${error instanceof Error ? error.message : String(error)}`);
            for (const c of chunk) {
                c.boundaryData.status = dataRowStatuses.failed;
                sheetRows.push(c.boundaryData);
            }
        }
    }, config.project.createPaceDelayMs);

    // 4. Persist sheet-row status updates in batches.
    const persistSize = config.project.searchPageSize;
    for (let i = 0; i < sheetRows.length; i += persistSize) {
        await produceModifiedMessages({ datas: sheetRows.slice(i, i + persistSize) }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
    }
}

/**
 * Level-by-level bulk project creation. One adopt search up front, then each level's projects
 * are created before the next (children still reference their parent's returned id).
 */
async function processProjectCreationInOrderBulk(
    boundariesByLevel: any[][],
    tenantId: string,
    campaignNumber: string,
    targetConfig: any,
    projectCreateBody: any,
    Projects: any,
    boundaryMap: Record<string, { type: string; parent: string | null; projectId?: string }>,
    useruuid: string,
    requestInfo?: RequestInfo
): Promise<void> {
    logger.info(`Bulk project creation across ${boundariesByLevel.length} level(s)`);
    const existingByBoundary = await fetchAllProjectsByReferenceId(campaignNumber, tenantId, requestInfo || {});
    for (const [code, id] of existingByBoundary) {
        if (boundaryMap[code]) boundaryMap[code].projectId = id;
    }
    logger.info(`Project adopt pre-pass: ${existingByBoundary.size} existing project(s) for ${campaignNumber}`);
    for (let levelIndex = 0; levelIndex < boundariesByLevel.length; levelIndex++) {
        const level = boundariesByLevel[levelIndex];
        logger.info(`Bulk project level ${levelIndex + 1}/${boundariesByLevel.length}: ${level.length} boundaries`);
        await createLevelBulk(level, tenantId, campaignNumber, targetConfig, projectCreateBody, Projects, boundaryMap, useruuid, existingByBoundary, requestInfo);
        logger.info(`✅ Bulk project level ${levelIndex + 1} completed`);
    }
    logger.info("All levels bulk project creation completed");
}

/**
 * Group boundaries by hierarchy level for parallel processing
 */
function groupBoundariesByLevel(
    sortedBoundaryData: any[], 
    boundaryMap: Record<string, { type: string; parent: string | null; projectId?: string }>
): any[][] {
    const boundariesByLevel: any[][] = [];
    const processedCodes = new Set<string>();

    const boundaryCodesInData = new Set(
        sortedBoundaryData.map(bd => bd?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"]).filter(Boolean)
    );

    // Level 0 = roots: no parent, or a parent that isn't in this data set.
    let currentLevelBoundaries = sortedBoundaryData.filter(bd => {
        const code = bd?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
        const parent = boundaryMap?.[code]?.parent;
        return !parent || !boundaryCodesInData.has(parent);
    });

    while (currentLevelBoundaries.length > 0) {
        boundariesByLevel.push([...currentLevelBoundaries]);

        currentLevelBoundaries.forEach(bd => {
            const code = bd?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
            processedCodes.add(code);
        });

        // Next level = boundaries whose parent was just processed.
        currentLevelBoundaries = sortedBoundaryData.filter(bd => {
            const code = bd?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
            const parent = boundaryMap?.[code]?.parent;
            
            return !processedCodes.has(code) && parent && processedCodes.has(parent);
        });
    }
    
    return boundariesByLevel;
}

/**
 * Process a level of boundaries in batches using Promise.all
 */
async function processLevelInBatches(
    levelBoundaries: any[],
    tenantId: string,
    campaignNumber: string,
    targetConfig: any,
    projectCreateBody: any,
    Projects: any,
    boundaryMap: Record<string, { type: string; parent: string | null; projectId?: string }>,
    useruuid: string,
    levelNumber: number,
    requestInfo?: RequestInfo
) {
    const BATCH_SIZE = config.project.creationBatchSize;

    for (let i = 0; i < levelBoundaries.length; i += BATCH_SIZE) {
        const batch = levelBoundaries.slice(i, i + BATCH_SIZE);
        const batchNumber = Math.floor(i / BATCH_SIZE) + 1;
        const totalBatches = Math.ceil(levelBoundaries.length / BATCH_SIZE);
        
        logger.info(`Processing level ${levelNumber} batch ${batchNumber}/${totalBatches}: ${batch.length} projects`);

        const batchPromises = batch.map(boundaryData =>
            createSingleProject(
                boundaryData,
                tenantId,
                campaignNumber,
                targetConfig,
                projectCreateBody,
                Projects,
                boundaryMap,
                useruuid,
                requestInfo
            )
        );

        const batchResults = await Promise.allSettled(batchPromises);

        let successCount = 0;
        let failureCount = 0;
        
        batchResults.forEach((result, index) => {
            if (result.status === 'fulfilled') {
                successCount++;
            } else {
                failureCount++;
                const boundaryCode = batch[index]?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
                logger.error(`Failed to create project for boundary ${boundaryCode}:`, result.reason);
            }
        });
        
        logger.info(`Level ${levelNumber} batch ${batchNumber}/${totalBatches} completed: ${successCount} success, ${failureCount} failed`);
        
        // Small delay between batches to avoid overwhelming the system
        if (i + BATCH_SIZE < levelBoundaries.length) {
            await new Promise(resolve => setTimeout(resolve, 100));
        }
    }
}

/**
 * Create one project for a boundary, adopting an existing project first so redelivery is idempotent.
 */
async function createSingleProject(
    boundaryData: any,
    tenantId: string,
    campaignNumber: string,
    targetConfig: any,
    projectCreateBody: any,
    Projects: any,
    boundaryMap: Record<string, { type: string; parent: string | null; projectId?: string }>,
    useruuid: string,
    requestInfo?: RequestInfo
): Promise<void> {
    const data = boundaryData?.data;
    const boundaryCode = data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];

    try {
        // Idempotency guard: health-project mints a fresh id per _create with no natural key,
        // so any re-drive (at-least-once redelivery, or the create→async-persist window where
        // the row is still `pending` in DB) would double-create the project for this boundary.
        // Adopt an existing project for boundary+campaignNumber instead of creating a duplicate.
        const existingProjects = await fetchProjectsWithBoundaryCodeAndReferenceId(
            boundaryCode, tenantId, campaignNumber, requestInfo || {}
        );
        const existingProjectId = existingProjects?.Project?.[0]?.id;
        if (existingProjectId) {
            logger.info(`Project already exists for boundary ${boundaryCode} (${existingProjectId}) — adopting instead of creating (redelivery-safe)`);
            boundaryMap[boundaryCode].projectId = existingProjectId;
            boundaryData.uniqueIdAfterProcess = existingProjectId;
            boundaryData.status = dataRowStatuses.completed;
            await produceModifiedMessages({ datas: [boundaryData] }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
            return;
        }

        const projectTemplate = JSON.parse(JSON.stringify(Projects[0]));

        projectTemplate.address = {
            tenantId,
            boundary: boundaryCode,
            boundaryType: boundaryMap[boundaryCode]?.type,
        };

        const parent = boundaryMap?.[boundaryCode]?.parent;
        if (parent && boundaryMap?.[parent]?.projectId) {
            const parentProjectId = boundaryMap?.[parent]?.projectId;
            projectTemplate.parent = parentProjectId;
            if(!config.values.skipParentProjectConfirmation) {
                await confirmProjectParentCreation(tenantId, useruuid, parentProjectId, requestInfo);
            }
        }
        else if (parent && !boundaryMap?.[parent]?.projectId) {
            throw new Error(`Parent ${parent} of boundary ${boundaryCode} not found in boundaryMap`);
        }
        else {
            projectTemplate.parent = null;
        }

        projectTemplate.referenceID = campaignNumber;
        const targetMap: Record<string, number> = {};

        for (const beneficiary of targetConfig.beneficiaries) {
            for (const col of beneficiary.columns) {
                const value = data[col];
                if (value == 0 || value) {
                    targetMap[beneficiary.beneficiaryType] = (targetMap[beneficiary.beneficiaryType] || 0) + value;
                } else {
                    logger.warn(`Target missing for beneficiary ${beneficiary.beneficiaryType}, column ${col}, boundary ${boundaryCode}`);
                }
            }
        }

        projectTemplate.targets = Object.entries(targetMap).map(([key, val]) => ({
            beneficiaryType: key,
            targetNo: val
        }));

        const requestBody = JSON.parse(JSON.stringify(projectCreateBody));
        requestBody.Projects = [projectTemplate];

        const response = await httpRequest(
            config.host.projectHost + config.paths.projectCreate,
            requestBody,
            undefined,
            undefined,
            undefined,
            undefined,
            undefined,
            true
        );

        const createdProjectId = response?.Project?.[0]?.id;
        if (createdProjectId) {
            logger.info(`✅ Project created: ${response?.Project[0]?.name} for boundary ${boundaryCode}`);
            boundaryMap[boundaryCode].projectId = createdProjectId;
            boundaryData.uniqueIdAfterProcess = createdProjectId;
            boundaryData.status = dataRowStatuses.completed;
            await produceModifiedMessages({ datas: [boundaryData] }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
        }
        else {
            throw new Error(`Failed to create project for boundary ${boundaryCode}`);
        }
    } catch (error) {
        logger.error(`Error creating project for boundary ${boundaryCode}:`, error);
        boundaryData.status = dataRowStatuses.failed;
        await produceModifiedMessages({ datas: [boundaryData] }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
        throw error;
    }
}

/**
 * Process project updates in order
 */
async function processProjectUpdateInOrder(
    sortedBoundaryData: any[],
    tenantId: string,
    campaignNumber: string,
    targetConfig: any,
    useruuid: string,
    requestInfo?: RequestInfo
) {
    logger.info("Processing project update in order");
    for (const boundaryData of sortedBoundaryData) {
        const data = boundaryData?.data;
        const boundaryCode = data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
        const RequestInfo = requestInfo || {};
        try {
            const projectSearchResponse =
                await fetchProjectsWithBoundaryCodeAndReferenceId(
                    boundaryCode,
                    tenantId,
                    campaignNumber,
                    RequestInfo
                );
            const projectToUpdate = projectSearchResponse?.Project?.[0];
            const targetMap: Record<string, number> = {};

            for (const beneficiary of targetConfig.beneficiaries) {
                for (const col of beneficiary.columns) {
                    const value = data[col];
                    if (value == 0 || value) {
                        targetMap[beneficiary.beneficiaryType] = (targetMap[beneficiary.beneficiaryType] || 0) + value;
                    } else {
                        logger.warn(`Target missing for beneficiary ${beneficiary.beneficiaryType}, column ${col}, boundary ${boundaryCode}`);
                    }
                }
            }
            if(projectToUpdate?.targets?.length > 0) {
                for (const target of projectToUpdate?.targets) {
                    const beneficiaryType = target?.beneficiaryType;
                    if(targetMap[beneficiaryType]) {
                        target.targetNo = targetMap[beneficiaryType];
                    }
                }
            }

            for(const key in targetMap) {
                if(!projectToUpdate?.targets?.find((target: any) => target.beneficiaryType === key)) {
                    projectToUpdate.targets.push({
                        beneficiaryType: key,
                        targetNo: targetMap[key]
                    });
                }
            }
            const response = await httpRequest(
                config.host.projectHost + config.paths.projectUpdate,
                {
                    RequestInfo,
                    Projects: [projectToUpdate]
                },
                undefined,
                undefined,
                undefined,
                undefined,
                undefined,
                true
            );

            const updatedProjectId = response?.Project?.[0]?.id;
            if (updatedProjectId) {
                logger.info(`Project updated successfully for boundary ${boundaryCode}`);
                boundaryData.status = dataRowStatuses.completed;
                await produceModifiedMessages({ datas: [boundaryData] }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
            }
            else {
                throw new Error(`Failed to update project for boundary ${boundaryCode}`);
            }
        } catch (error) {
            console.error(`Error while updating project for boundary ${boundaryCode}: ${error}`);
            boundaryData.status = dataRowStatuses.failed;
            await produceModifiedMessages({ datas: [boundaryData] }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
            throw error;
        }
    }
    logger.info("Project update in order completed");
}

/**
 * Create facilities via Kafka batch processing
 */
export async function createFacilitiesFromFacilityData(campaignDetails: any, tenantId: string, requestInfo?: RequestInfo, expectedFacilityCount?: number): Promise<void> {
    try {
        const campaignNumber = campaignDetails.campaignNumber;
        const campaignId = campaignDetails.id;
        const parentCampaignId = campaignDetails.parentId;
        const userUuid = campaignDetails?.auditDetails?.createdBy;
        
        logger.info(`Creating facilities for campaign: ${campaignNumber} via Kafka batches`);

        // Poll until all facility rows are persisted before sending Kafka batches; a row saved after a single read
        // would stay pending and the campaign would time out waiting for it.
        const allCurrentFacilities = expectedFacilityCount && expectedFacilityCount > 0
            ? await pollUntilCount(
                () => getRelatedDataWithCampaign("facility", campaignNumber, tenantId),
                expectedFacilityCount,
                // Stall-based: wait as long as rows keep landing; fail only on no progress.
                { label: 'facility data', stallTimeoutMs: config.excelIngestion.persistenceStallTimeoutMs, pollIntervalMs: config.excelIngestion.persistencePollIntervalMs }
              )
            : await getRelatedDataWithCampaign("facility", campaignNumber, tenantId);

        if (allCurrentFacilities.length === 0) {
            logger.info('No facility data found for facility creation');
            return;
        }

        logger.info(`Found ${allCurrentFacilities.length} facility records in campaign data`);

        // Only pending/failed rows need creation.
        const facilitiesToCreate = allCurrentFacilities.filter(
            (f: any) => f?.status === dataRowStatuses.pending || f?.status === dataRowStatuses.failed
        );
        
        if (facilitiesToCreate.length === 0) {
            logger.info('No facilities require creation');
            return;
        }
        
        logger.info(`${facilitiesToCreate.length} facilities to create via Kafka batches`);

        const BATCH_SIZE = config.facility.kafkaCreateBatchSize;
        const totalBatches = Math.ceil(facilitiesToCreate.length / BATCH_SIZE);

        for (let i = 0; i < facilitiesToCreate.length; i += BATCH_SIZE) {
            const batch = facilitiesToCreate.slice(i, i + BATCH_SIZE);
            const batchNumber = Math.floor(i / BATCH_SIZE) + 1;

            const facilityData: Record<string, any> = {};
            batch.forEach(facility => {
                const uniqueIdentifier = facility.uniqueIdentifier;
                facilityData[uniqueIdentifier] = facility;
            });

            const batchMessage = {
                tenantId,
                campaignNumber,
                campaignId,
                parentCampaignId,
                useruuid: userUuid,
                facilityData,
                batchNumber,
                totalBatches,
                requestInfo
            };
            
            logger.info(`Sending facility batch ${batchNumber}/${totalBatches} to Kafka: ${batch.length} facilities`);

            // Random partition key spreads batches across consumers; uniqueness comes from dispatch disjointness, not affinity.
            const partitionKey = uuidv4();
            
            await produceModifiedMessages(
                batchMessage, 
                config.kafka.KAFKA_FACILITY_CREATE_BATCH_TOPIC, 
                tenantId,
                partitionKey
            );
        }
        
        logger.info(`All ${totalBatches} facility batches sent to Kafka for processing`);
        
    } catch (error) {
        logger.error('Error sending facilities to Kafka:', error);
        throw error;
    }
}

/**
 * Create users via Kafka batch processing
 */
export async function createUsersFromUserData(campaignDetails: any, tenantId: string, requestInfo?: RequestInfo, expectedUserCount?: number): Promise<void> {
    try {
        if (!requestInfo?.userInfo) {
            throw new Error('RequestInfo with userInfo is required for user creation batches');
        }
        const campaignNumber = campaignDetails.campaignNumber;
        const campaignId = campaignDetails.id;
        const parentCampaignId = campaignDetails.parentId;
        const userUuid = campaignDetails?.auditDetails?.createdBy;

        logger.info(`Creating users for campaign: ${campaignNumber} via Kafka batches`);

        // Poll until all user rows are persisted before sending Kafka batches
        const allCurrentUsers = expectedUserCount && expectedUserCount > 0
            ? await pollUntilCount(
                () => getRelatedDataWithCampaign("user", campaignNumber, tenantId),
                expectedUserCount,
                // Stall-based: wait as long as rows keep landing; fail only on no progress.
                { label: 'user data', stallTimeoutMs: config.excelIngestion.persistenceStallTimeoutMs, pollIntervalMs: config.excelIngestion.persistencePollIntervalMs }
              )
            : await getRelatedDataWithCampaign("user", campaignNumber, tenantId);
        
        if (allCurrentUsers.length === 0) {
            logger.info('No user data found for user creation');
            return;
        }
        
        logger.info(`Found ${allCurrentUsers.length} user records in campaign data`);
        
        // Filter users that need creation (pending or failed status), but
        // exclude rows flagged as sheet-invalid — those were marked failed
        // upstream as a sheet-validation outcome and must not be retried.
        const usersToCreate = allCurrentUsers.filter(
            (u: any) =>
                (u?.status === dataRowStatuses.pending ||
                 u?.status === dataRowStatuses.failed) &&
                u?.data?.[campaignDataRowFields.status] !== sheetDataRowStatuses.INVALID
        );
        
        if (usersToCreate.length === 0) {
            logger.info('No users require creation');
            return;
        }
        
        logger.info(`${usersToCreate.length} users to create via Kafka batches`);
        
        // Send user batches to Kafka topic for processing
        const BATCH_SIZE = config.user.kafkaCreateBatchSize;
        const totalBatches = Math.ceil(usersToCreate.length / BATCH_SIZE);

        // Producer pacing: with small batch sizes a large campaign emits thousands of batch
        // messages; producing them all back-to-back floods the topic instantly. Pause after
        // every windowSize batches so the topic fills gradually (delay 0 = no pacing).
        const produceWindowSize = config.user.kafkaProduceWindowSize > 0 ? config.user.kafkaProduceWindowSize : 100;
        const produceWindowDelayMs = config.user.kafkaProduceWindowDelayMs > 0 ? config.user.kafkaProduceWindowDelayMs : 0;

        for (let i = 0; i < usersToCreate.length; i += BATCH_SIZE) {
            const batch = usersToCreate.slice(i, i + BATCH_SIZE);
            const batchNumber = Math.floor(i / BATCH_SIZE) + 1;

            const userData: Record<string, any> = {};
            batch.forEach(user => {
                const uniqueIdentifier = user.uniqueIdentifier;
                userData[uniqueIdentifier] = user;
            });

            const batchMessage = {
                tenantId,
                campaignNumber,
                campaignId,
                parentCampaignId,
                useruuid: userUuid,
                userData,
                batchNumber,
                totalBatches,
                requestInfo
            };
            
            logger.info(`Sending user batch ${batchNumber}/${totalBatches} to Kafka: ${batch.length} users`);

            // Random partition key spreads batches across consumers; uniqueness comes from dispatch disjointness, not affinity.
            const partitionKey = uuidv4();
            
            await produceModifiedMessages(
                batchMessage,
                config.kafka.KAFKA_USER_CREATE_BATCH_TOPIC,
                tenantId,
                partitionKey
            );

            // Pace the producer: pause between windows so batches don't all land at once.
            const isLastBatch = i + BATCH_SIZE >= usersToCreate.length;
            if (produceWindowDelayMs > 0 && !isLastBatch && batchNumber % produceWindowSize === 0) {
                logger.info(`Producer pacing: sent ${batchNumber}/${totalBatches} user batches, pausing ${produceWindowDelayMs}ms`);
                await new Promise(resolve => setTimeout(resolve, produceWindowDelayMs));
            }
        }

        logger.info(`All ${totalBatches} user batches sent to Kafka for processing`);
        
    } catch (error) {
        logger.error('Error sending users to Kafka:', error);
        throw error;
    }
}
