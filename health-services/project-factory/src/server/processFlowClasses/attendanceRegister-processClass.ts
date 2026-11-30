import { RequestInfo } from "../config/models/requestInfoSchema";
import { getLocalizedName } from "../utils/campaignUtils";
import { SheetMap, SheetRow } from "../models/SheetMap";
import { logger } from "../utils/logger";
import { searchProjectTypeCampaignService } from "../service/campaignManageService";
import { sheetDataRowStatuses, dataRowStatuses } from "../config/constants";
import { httpRequest } from "../utils/request";
import { validateResourceDetailsBeforeProcess } from "../utils/sheetManageUtils";
import config from "../config";
import { getRelatedDataWithCampaign, throwError } from "../utils/genericUtils";
import { produceModifiedMessages } from "../kafka/Producer";
import { searchBoundaryRelationshipDefinition } from "../api/coreApis";
import { CampaignDataRow } from "../config/models/campaignDataRow";

/**
 * Process class for Attendance Register creation — idempotently creates/updates registers
 * per boundary (keyed by serviceCode), persists rows to campaign_data, returns them as a SheetMap.
 */
export class TemplateClass {
    static async process(
        resourceDetails: any,
        wholeSheetData: any,
        localizationMap: Record<string, string>,
        templateConfig: any
    ): Promise<SheetMap> {
        await validateResourceDetailsBeforeProcess("attendanceRegisterValidation", resourceDetails, localizationMap);
        const campaign = await this.getCampaignDetails(resourceDetails);
        const campaignNumber = campaign?.campaignNumber;
        const campaignName = campaign?.campaignName;
        const tenantId = resourceDetails?.tenantId;
        logger.info(`Processing Attendance Register file — tenantId=${tenantId}, campaignId=${resourceDetails?.campaignId}, campaignNumber=${campaignNumber}`);

        const sheetData = wholeSheetData[getLocalizedName("HCM_ATTENDANCE_REGISTER_LIST", localizationMap)];
        if (!sheetData || sheetData.length === 0) {
            logger.warn("No attendance register data found in sheet");
            const emptyBoundaryColumns = await this.getRegisterListBoundaryDynamicColumns(tenantId, campaign.hierarchyType);
            return {
                ["HCM_ATTENDANCE_REGISTER_LIST"]: {
                    data: [],
                    dynamicColumns: emptyBoundaryColumns
                }
            };
        }

        const boundaryProjectMap = await this.buildBoundaryProjectMap(campaignNumber, tenantId, campaign);
        logger.info(`Built boundary to project mapping with ${boundaryProjectMap.size} entries`);

        this.validateProjectsExist(sheetData, boundaryProjectMap);

        const hierarchyLevels = campaign?.hierarchyType || "admin";

        const transformResults = this.transformRowsToRegisterPayloads(
            sheetData,
            boundaryProjectMap,
            campaignName,
            campaignNumber,
            tenantId,
            hierarchyLevels,
            localizationMap,
            resourceDetails
        );

        const validPayloads = transformResults
            .filter(r => r.payload !== null)
            .map(r => r.payload);
        logger.info(`Transformed ${validPayloads.length} valid payloads out of ${sheetData.length} rows`);

        const requestInfo = resourceDetails?.requestInfo;

        // Fetch existing campaign_data rows BEFORE creation for idempotent upsert decision
        const existingDataMap = await this.buildExistingCampaignDataMap(campaignNumber, tenantId);
        logger.info(`Found ${existingDataMap.size} existing campaign_data rows for attendanceRegister`);

        // Idempotent batch creation - check for existing, create new only; classifies by campaign ownership
        const { existingServiceCodes, conflictingServiceCodes, boundaryChangedServiceCodes, serviceCodeToUuidMap, deletedInAttendance } =
            await this.idempotentBatchCreate(validPayloads, campaignNumber, tenantId, requestInfo);

        // Build processed data with per-row status and error details, used for persistence
        const processedData = sheetData.map((row: any, index: number) => {
            const result = transformResults[index];
            let status = result?.status || sheetDataRowStatuses.CREATED;
            let error = result?.error || "";

            if (status === sheetDataRowStatuses.CREATED && result?.serviceCode) {
                if (conflictingServiceCodes.has(result.serviceCode)) {
                    status = sheetDataRowStatuses.INVALID;
                    error = "Service code not available";
                } else if (boundaryChangedServiceCodes.has(result.serviceCode)) {
                    status = sheetDataRowStatuses.INVALID;
                    const originalBoundaryCode = boundaryChangedServiceCodes.get(result.serviceCode);
                    const originalBoundaryName = (originalBoundaryCode && localizationMap[originalBoundaryCode]) || originalBoundaryCode;
                    error = `Boundary code has changed for this Register ID. Original boundary: '${originalBoundaryName}'. Cannot re-ingest with a different boundary.`;
                } else if (existingServiceCodes.has(result.serviceCode)) {
                    status = sheetDataRowStatuses.UPDATED;
                }
            }

            return {
                ...row,
                "#status#": status,
                "#errorDetails#": error
            };
        });

        await this.persistRegistersToCampaignData(
            sheetData,
            transformResults,
            processedData,
            existingDataMap,
            conflictingServiceCodes,
            boundaryChangedServiceCodes,
            serviceCodeToUuidMap,
            deletedInAttendance,
            campaignNumber,
            tenantId
        );

        // Wait for Kafka persistence (same pattern as user-processClass)
        const waitTime = Math.max(3000, sheetData.length * 5);
        logger.info(`Waiting ${waitTime}ms for campaign_data persistence...`);
        await new Promise(res => setTimeout(res, waitTime));

        // Re-fetch ALL rows (includes previous uploads) so the output reflects the full campaign state
        const allRows = await getRelatedDataWithCampaign("attendanceRegister", campaignNumber, tenantId);
        logger.info(`Re-fetched ${allRows.length} rows from campaign_data for attendanceRegister`);

        // Rows without a serviceCode (transform failures: missing boundary code / register ID)
        // are not persisted to DB — append them from in-memory to preserve them in the output
        const unpersistableRows = sheetData
            .map((_: any, i: number) => ({ result: transformResults[i], processed: processedData[i] }))
            .filter(({ result }: any) => !result.serviceCode)
            .map(({ processed }: any) => processed);

        const outputData = TemplateClass.buildOutputData(allRows, unpersistableRows);
        if (unpersistableRows.length > 0) {
            logger.info(`Appended ${unpersistableRows.length} unpersistable INVALID rows to output`);
        }

        const registerListBoundaryColumns = await this.getRegisterListBoundaryDynamicColumns(
            tenantId, campaign.hierarchyType
        );

        const sheetMap: SheetMap = {};
        sheetMap["HCM_ATTENDANCE_REGISTER_LIST"] = {
            data: outputData,
            dynamicColumns: registerListBoundaryColumns
        };

        logger.info(`SheetMap generated for attendance register processing`);
        return sheetMap;
    }

    /**
     * Rows of the processed file: every register the campaign still has, plus the rows that could not
     * be persisted. Registers deleted in the attendance service are dropped — the console serves this
     * file as the current register list after an upload, so a deleted one would come straight back.
     */
    /** Attendance marks a deleted register INACTIVE and flags it; either signal means gone. */
    private static isDeletedInAttendance(register: { status?: string; isDeleted?: boolean }): boolean {
        return register?.isDeleted === true || String(register?.status ?? "").toUpperCase() === "INACTIVE";
    }

    private static buildOutputData(
        allRows: Partial<CampaignDataRow>[],
        unpersistableRows: SheetRow[]
    ): SheetRow[] {
        return [
            ...allRows.filter((row) => !row.isDeleted).map((row) => (row.data ?? {}) as SheetRow),
            ...unpersistableRows
        ];
    }

    /**
     * Build a map of existing campaign_data rows keyed by serviceCode (uniqueIdentifier).
     * Used to decide SAVE (new) vs UPDATE (existing) Kafka topic.
     */
    private static async buildExistingCampaignDataMap(campaignNumber: string, tenantId: string): Promise<Map<string, any>> {
        const rows = await getRelatedDataWithCampaign("attendanceRegister", campaignNumber, tenantId);
        const map = new Map<string, any>();
        for (const row of rows) {
            map.set(row.uniqueIdentifier, row);
        }
        return map;
    }

    /**
     * Persist all processed register rows to campaign_data via Kafka.
     * - NEW rows (not in existingDataMap) → KAFKA_SAVE_SHEET_DATA_TOPIC
     * - EXISTING rows (already in campaign_data) → KAFKA_UPDATE_SHEET_DATA_TOPIC
     */
    private static async persistRegistersToCampaignData(
        sheetData: any[],
        transformResults: Array<{ payload: any | null; serviceCode: string | null; status: string; error: string }>,
        processedData: any[],
        existingDataMap: Map<string, any>,
        conflictingServiceCodes: Set<string>,
        boundaryChangedServiceCodes: Map<string, string>,
        serviceCodeToUuidMap: Map<string, string>,
        deletedInAttendance: Set<string>,
        campaignNumber: string,
        tenantId: string
    ): Promise<void> {
        const toSave: any[] = [];
        const toUpdate: any[] = [];

        for (let i = 0; i < sheetData.length; i++) {
            const result = transformResults[i];
            const processedRow = processedData[i];
            const serviceCode = result?.serviceCode;

            // Rows with no serviceCode (transform failures with no Register ID / boundary code)
            // have no stable identity — skip them from persistence. They are genuinely invalid
            // and cannot be re-identified on a subsequent upload.
            if (!serviceCode) continue;

            const isInvalid = conflictingServiceCodes.has(serviceCode) || boundaryChangedServiceCodes.has(serviceCode);
            const dbStatus = isInvalid ? dataRowStatuses.failed : dataRowStatuses.completed;
            // Resolved in this run: attendance either returned the register or created it here.
            const resolvedUuid = isInvalid ? null : (serviceCodeToUuidMap.get(serviceCode) || null);
            // Keep whatever is already stored when this run resolved nothing. The persister overwrites
            // this column unconditionally, so nulling it would unmatch the register from every future
            // delete event, and nothing would ever match it again.
            const uniqueIdAfterProcess = resolvedUuid
                ?? (existingDataMap.get(serviceCode)?.uniqueIdAfterProcess ?? null);

            // This flag only ever mirrors the attendance service. Attendance returning the register as
            // deleted is positive evidence it is gone — the register search carries no status filter,
            // so without this a re-upload would silently undo every deletion. A resolved UUID counts
            // as evidence it is live only when attendance did not report it deleted. Failing both,
            // keep what is stored: a stamp carried over from an earlier upload is evidence of neither.
            const isDeleted = deletedInAttendance.has(serviceCode)
                ? true
                : resolvedUuid
                    ? false
                    : (existingDataMap.get(serviceCode)?.isDeleted ?? false);

            const payload = {
                campaignNumber,
                type: "attendanceRegister",
                uniqueIdentifier: serviceCode,
                data: processedRow,
                status: dbStatus,
                uniqueIdAfterProcess,
                isDeleted
            };

            if (existingDataMap.has(serviceCode)) {
                toUpdate.push(payload);
            } else {
                toSave.push(payload);
            }
        }

        const BATCH_SIZE = config.attendanceRegister.registerPersistBatchSize;

        for (let i = 0; i < toSave.length; i += BATCH_SIZE) {
            const batch = toSave.slice(i, i + BATCH_SIZE);
            await produceModifiedMessages({ datas: batch }, config.kafka.KAFKA_SAVE_SHEET_DATA_TOPIC, tenantId);
        }
        for (let i = 0; i < toUpdate.length; i += BATCH_SIZE) {
            const batch = toUpdate.slice(i, i + BATCH_SIZE);
            await produceModifiedMessages({ datas: batch }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
        }

        logger.info(`Persisted ${toSave.length} new and ${toUpdate.length} updated attendance register rows to campaign_data`);
    }

    /**
     * Get campaign details
     */
    private static async getCampaignDetails(resourceDetails: any): Promise<any> {
        const response = await searchProjectTypeCampaignService({
            tenantId: resourceDetails.tenantId,
            ids: [resourceDetails?.campaignId],
        });
        const campaign = response?.CampaignDetails?.[0];
        if (!campaign) {
            throwError("CAMPAIGN", 400, "CAMPAIGN_NOT_FOUND", "Campaign not found");
        }
        return campaign;
    }

    /**
     * Validate that projects exist for all boundary codes in the sheet data.
     * Fails early with descriptive errors if any boundaries lack project mappings.
     */
    private static validateProjectsExist(
        sheetData: any[],
        boundaryProjectMap: Map<string, any>
    ): void {
        const missingBoundaries: string[] = [];

        for (const row of sheetData) {
            const boundaryCode = row["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
            if (boundaryCode && !boundaryProjectMap.has(boundaryCode)) {
                missingBoundaries.push(boundaryCode);
            }
        }

        if (missingBoundaries.length > 0) {
            const uniqueMissing = Array.from(new Set(missingBoundaries));
            const errorMsg = `No projects found for ${uniqueMissing.length} boundary code(s): ${uniqueMissing.slice(0, 10).join(", ")}${uniqueMissing.length > 10 ? "..." : ""}. Ensure project creation (Phase 1) is completed before creating attendance registers.`;
            logger.error(errorMsg);
            throwError("CAMPAIGN", 400, "PROJECT_CREATION_ERROR", errorMsg);
        }
    }

    /**
     * Build boundary -> project mapping from campaign data.
     * Uses the campaign_data table where boundary rows store the created projectId
     * in `uniqueIdAfterProcess` after project creation completes.
     * Returns Map<boundaryCode, { projectId, startDate, endDate }>
     * Time Complexity: O(n) where n = number of boundary data rows
     */
    private static async buildBoundaryProjectMap(
        campaignNumber: string,
        tenantId: string,
        campaign: any
    ): Promise<Map<string, any>> {
        try {
            logger.info(`Fetching boundary to project mappings for campaign: ${campaignNumber}`);

            // Fetch boundary data rows from campaign_data table
            // Each row has boundaryCode in data["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"]
            // and projectId in uniqueIdAfterProcess (set by boundary-processClass after project creation)
            const boundaryDataRows = await getRelatedDataWithCampaign("boundary", campaignNumber, tenantId);

            const boundaryProjectMap = new Map<string, any>();

            for (const row of boundaryDataRows) {
                const boundaryCode = row?.data?.["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
                const projectId = row?.uniqueIdAfterProcess;

                if (boundaryCode && projectId) {
                    boundaryProjectMap.set(boundaryCode, {
                        projectId: projectId,
                        startDate: campaign?.startDate,
                        endDate: campaign?.endDate
                    });
                }
            }

            logger.info(`Loaded ${boundaryProjectMap.size} boundary to project mappings`);
            return boundaryProjectMap;
        } catch (error: any) {
            logger.error(`Error building boundary project map for campaign ${campaignNumber}: ${error?.message}`);
            throw error;
        }
    }

    /**
     * Transform Excel rows to Attendance Register payloads.
     * Returns per-row results with status and error info.
     * Time Complexity: O(n) where n = number of rows
     */
    private static transformRowsToRegisterPayloads(
        sheetData: any[],
        boundaryProjectMap: Map<string, any>,
        campaignName: string,
        campaignNumber: string,
        tenantId: string,
        hierarchyType: string,
        localizationMap: any,
        resourceDetails: any
    ): { payload: any | null; serviceCode: string | null; status: string; error: string }[] {
        const results: { payload: any | null; serviceCode: string | null; status: string; error: string }[] = [];

        for (const row of sheetData) {
            try {
                const boundaryCode = row["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"];
                if (!boundaryCode) {
                    results.push({ payload: null, serviceCode: null, status: sheetDataRowStatuses.INVALID, error: "Boundary code is missing" });
                    continue;
                }

                const projectInfo = boundaryProjectMap.get(boundaryCode);
                if (!projectInfo) {
                    results.push({ payload: null, serviceCode: null, status: sheetDataRowStatuses.INVALID, error: `No project found for boundary: ${boundaryCode}. Ensure project creation is completed.` });
                    continue;
                }

                const registerId = row["HCM_ATTENDANCE_REGISTER_ID"] ? String(row["HCM_ATTENDANCE_REGISTER_ID"]).trim() : "";
                if (!registerId) {
                    results.push({ payload: null, serviceCode: null, status: sheetDataRowStatuses.INVALID, error: "Register ID is required" });
                    continue;
                }

                const boundaryName = localizationMap[boundaryCode] || boundaryCode;

                const eventType = row["HCM_ATTENDANCE_REGISTER_EVENT_TYPE"];
                const sessions = row["HCM_ATTENDANCE_REGISTER_SESSIONS"];

                const defaultEventType = config.attendanceRegister.defaultEventType;
                const defaultSessions = config.attendanceRegister.defaultSessions;

                const additionalDetails: any = {
                    campaignNumber: campaignNumber,
                    campaignName: campaignName
                };

                // Add eventType: Excel value > Config default > Skip if both empty
                if (eventType !== undefined && eventType !== null && String(eventType).trim() !== "") {
                    additionalDetails.eventType = String(eventType).trim();
                } else if (defaultEventType && defaultEventType !== "") {
                    additionalDetails.eventType = defaultEventType;
                    logger.debug(`Using default eventType from config: ${defaultEventType}`);
                }

                // Add sessions: Excel value > Config default, validated non-negative
                if (sessions !== undefined && sessions !== null && sessions !== "") {
                    const parsedSessions = typeof sessions === 'number' ? sessions : parseInt(sessions, 10);
                    if (!isNaN(parsedSessions) && parsedSessions >= 0) {
                        additionalDetails.sessions = parsedSessions;
                    } else {
                        logger.warn(`Invalid sessions value: ${sessions}, using default: ${defaultSessions}`);
                        additionalDetails.sessions = defaultSessions;
                    }
                } else {
                    additionalDetails.sessions = defaultSessions;
                    logger.debug(`Using default sessions from config: ${defaultSessions}`);
                }

                const payload = {
                    tenantId: tenantId,
                    name: `${campaignName} ${boundaryName}`,
                    referenceId: projectInfo.projectId,
                    campaignNumber: campaignNumber,
                    serviceCode: registerId,
                    startDate: projectInfo.startDate,
                    endDate: projectInfo.endDate,
                    localityCode: boundaryCode,
                    additionalDetails: additionalDetails
                };

                results.push({ payload, serviceCode: registerId, status: sheetDataRowStatuses.CREATED, error: "" });
            } catch (error: any) {
                logger.error(`Error transforming row ${row["!row#number!"] || "?"}: boundaryCode=${row["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"] || "missing"}, registerId=${row["HCM_ATTENDANCE_REGISTER_ID"] || "missing"} — ${error?.message}`);
                results.push({ payload: null, serviceCode: null, status: sheetDataRowStatuses.INVALID, error: error?.message || "Unknown error during transformation" });
            }
        }

        const validCount = results.filter(r => r.payload !== null).length;
        logger.info(`Transformed ${validCount} valid payloads out of ${sheetData.length} rows`);
        return results;
    }

    /**
     * Idempotent batch create/update - check for existing registers, create new ones and update existing same-campaign ones
     * Returns existingServiceCodes, conflictingServiceCodes, and serviceCodeToUuidMap (serviceCode -> UUID)
     */
    private static async idempotentBatchCreate(
        payloads: any[],
        campaignNumber: string,
        tenantId: string,
        requestInfo?: RequestInfo
    ): Promise<{
        existingServiceCodes: Set<string>;
        conflictingServiceCodes: Set<string>;
        boundaryChangedServiceCodes: Map<string, string>;
        serviceCodeToUuidMap: Map<string, string>;
        deletedInAttendance: Set<string>;
    }> {
        const serviceCodeToUuidMap = new Map<string, string>();
        // serviceCodes the attendance service reports as deleted — its search returns those too
        const deletedInAttendance = new Set<string>();

        if (payloads.length === 0) {
            logger.info("No registers to create");
            return {
                existingServiceCodes: new Set<string>(),
                conflictingServiceCodes: new Set<string>(),
                boundaryChangedServiceCodes: new Map<string, string>(),
                serviceCodeToUuidMap,
                deletedInAttendance
            };
        }

        try {
            const serviceCodes = payloads.map(p => p.serviceCode);
            logger.info(`Checking for existing registers with ${serviceCodes.length} serviceCode(s)`);

            const existingRegisters = await this.searchExistingRegisters(serviceCodes, tenantId, requestInfo);

            const existingByServiceCode = new Map<string, any>();
            for (const r of existingRegisters) {
                existingByServiceCode.set(r.serviceCode, r);
                if (r.serviceCode && r.id) {
                    serviceCodeToUuidMap.set(r.serviceCode, r.id);
                    // The search has no status filter, so it returns registers the attendance service
                    // has deleted. Their UUID is still wanted for the stamp, but a hit like this is
                    // evidence the register is gone, not that it is live.
                    if (this.isDeletedInAttendance(r)) deletedInAttendance.add(r.serviceCode);
                }
            }

            const incomingLocalityByServiceCode = new Map<string, string>();
            for (const p of payloads) {
                incomingLocalityByServiceCode.set(p.serviceCode, p.localityCode);
            }

            // Classify registers by campaign ownership and boundary match
            const existingServiceCodes = new Set<string>();                    // same campaign, same boundary — update
            const conflictingServiceCodes = new Set<string>();                 // different campaign — mark INVALID
            const boundaryChangedServiceCodes = new Map<string, string>();     // serviceCode -> original boundary code

            for (const r of existingRegisters) {
                if (r.campaignNumber !== campaignNumber) {
                    conflictingServiceCodes.add(r.serviceCode);
                } else {
                    const incomingLocality = incomingLocalityByServiceCode.get(r.serviceCode);
                    if (incomingLocality && r.localityCode && incomingLocality !== r.localityCode) {
                        boundaryChangedServiceCodes.set(r.serviceCode, r.localityCode);
                        logger.warn(`Boundary changed for register '${r.serviceCode}': existing='${r.localityCode}', incoming='${incomingLocality}' — marking INVALID`);
                    } else {
                        existingServiceCodes.add(r.serviceCode);
                    }
                }
            }

            logger.info(`Found ${existingServiceCodes.size} same-campaign registers to update, ${conflictingServiceCodes.size} cross-campaign conflicts, ${boundaryChangedServiceCodes.size} boundary-changed`);

            const newRegisters = payloads.filter(p =>
                !existingServiceCodes.has(p.serviceCode) &&
                !conflictingServiceCodes.has(p.serviceCode) &&
                !boundaryChangedServiceCodes.has(p.serviceCode)
            );
            const sameCampaignPayloads = payloads.filter(p => existingServiceCodes.has(p.serviceCode));
            const changedPayloads = sameCampaignPayloads.filter(
                p => !this.isUnchangedRegister(p, existingByServiceCode.get(p.serviceCode))
            );
            const registersToUpdate = changedPayloads
                .map(p => this.mergeWithExistingRegister(p, existingByServiceCode.get(p.serviceCode)));
            const unchangedCount = sameCampaignPayloads.length - changedPayloads.length;

            logger.info(`${newRegisters.length} new registers to create, ${registersToUpdate.length} existing to update, ${unchangedCount} unchanged (no update sent)`);

            const BATCH_SIZE = config.attendanceRegister.registerApiBatchSize;

            if (newRegisters.length > 0) {
                for (let i = 0; i < newRegisters.length; i += BATCH_SIZE) {
                    const batch = newRegisters.slice(i, i + BATCH_SIZE);
                    logger.info(`Creating batch of ${batch.length} registers (batch ${Math.floor(i / BATCH_SIZE) + 1})`);
                    const createdRegisters = await this.createAttendanceRegisters(batch, tenantId, requestInfo);
                    for (const reg of createdRegisters) {
                        if (reg.serviceCode && reg.id) {
                            serviceCodeToUuidMap.set(reg.serviceCode, reg.id);
                        }
                    }
                }
                logger.info(`Successfully created ${newRegisters.length} new attendance registers`);
            }

            if (registersToUpdate.length > 0) {
                for (let i = 0; i < registersToUpdate.length; i += BATCH_SIZE) {
                    const batch = registersToUpdate.slice(i, i + BATCH_SIZE);
                    logger.info(`Updating batch of ${batch.length} registers (batch ${Math.floor(i / BATCH_SIZE) + 1})`);
                    await this.updateAttendanceRegisters(batch, requestInfo);
                }
                logger.info(`Successfully updated ${registersToUpdate.length} existing attendance registers`);
            }

            return { existingServiceCodes, conflictingServiceCodes, boundaryChangedServiceCodes, serviceCodeToUuidMap, deletedInAttendance };
        } catch (error: any) {
            logger.error(`Error during idempotent batch create/update: ${error?.message}`);
            throw error;
        }
    }

    /** True when every field the upload sets already matches the stored register, so an update would only re-send stored values. */
    private static isUnchangedRegister(incoming: Record<string, unknown>, stored: Record<string, unknown> | undefined): boolean {
        if (!stored) return false;
        const sameScalar = (a: unknown, b: unknown): boolean => (a ?? null) === (b ?? null) || (a != null && b != null && String(a) === String(b));
        const sameEpoch = (a: unknown, b: unknown): boolean => a != null && b != null && Number(a) === Number(b);
        const incomingDetails = (incoming.additionalDetails ?? {}) as Record<string, unknown>;
        const storedDetails = (stored.additionalDetails ?? {}) as Record<string, unknown>;
        return sameScalar(incoming.name, stored.name)
            && sameScalar(incoming.referenceId, stored.referenceId)
            && sameScalar(incoming.localityCode, stored.localityCode)
            && sameScalar(incoming.campaignNumber, stored.campaignNumber)
            && sameEpoch(incoming.startDate, stored.startDate)
            && sameEpoch(incoming.endDate, stored.endDate)
            && Object.keys(incomingDetails).every((key) => sameScalar(incomingDetails[key], storedDetails[key]));
    }

    /**
     * Merge incoming payload with existing register for update.
     */
    private static mergeWithExistingRegister(payload: any, existingRegister: any): any {
        return {
            ...existingRegister,
            name: payload.name,
            startDate: payload.startDate,
            endDate: payload.endDate,
            referenceId: payload.referenceId,
            status: payload.status !== undefined ? payload.status : existingRegister.status,
            additionalDetails: payload.additionalDetails,
            localityCode: payload.localityCode,
            reviewStatus: payload.reviewStatus !== undefined ? payload.reviewStatus : existingRegister.reviewStatus,
            periodStatuses: payload.periodStatuses !== undefined ? payload.periodStatuses : existingRegister.periodStatuses,
            campaignNumber: payload.campaignNumber,
        };
    }

    /**
     * Search for existing attendance registers by serviceCode
     */
    private static async searchExistingRegisters(serviceCodes: string[], tenantId: string, requestInfo?: RequestInfo): Promise<any[]> {
        if (serviceCodes.length === 0) {
            return [];
        }

        const url = config.host.attendanceHost + config.paths.attendanceRegisterSearch;
        const RequestInfo = requestInfo || {};
        const requestBody = { RequestInfo };

        // serviceCode is type: string in swagger — send one per call, batch in parallel
        const parallelLimit = Math.min(config.attendanceRegister.serviceCodeParallelSearchLimit, serviceCodes.length);
        const allRegisters: any[] = [];

        for (let i = 0; i < serviceCodes.length; i += parallelLimit) {
            const window = serviceCodes.slice(i, i + parallelLimit);
            const results = await Promise.all(
                window.map(code =>
                    httpRequest(url, requestBody, { tenantId, serviceCode: code })
                        .then((r: any) => r?.attendanceRegister || [])
                        .catch((err: any) => {
                            logger.warn(`Error searching for existing registers for serviceCode ${code}: ${err?.message}`);
                            return [];
                        })
                )
            );
            for (const registers of results) {
                allRegisters.push(...registers);
            }
        }

        logger.info(`Found ${allRegisters.length} existing attendance registers across ${serviceCodes.length} serviceCode(s)`);
        return allRegisters;
    }

    /**
     * Create attendance registers via Attendance Service API.
     * Returns the created register objects (with UUIDs) from the response.
     */
    private static async createAttendanceRegisters(registers: any[], tenantId: string, requestInfo?: RequestInfo): Promise<any[]> {
        try {
            const url = config.host.attendanceHost + config.paths.attendanceRegisterCreate;
            const RequestInfo = requestInfo || {};
            const requestBody = {
                RequestInfo,
                attendanceRegister: registers
            };

            logger.debug(`Creating ${registers.length} registers via Attendance Service`);
            const response = await httpRequest(url, requestBody);

            if (response?.ResponseInfo?.status?.toUpperCase() === "SUCCESSFUL") {
                logger.info(`Successfully created ${registers.length} attendance registers`);
                return response?.attendanceRegister || [];
            } else {
                logger.error(`Unexpected response from Attendance Service create — status=${response?.ResponseInfo?.status}, registerCount=${registers.length}`);
                throw new Error("Failed to create attendance registers");
            }
        } catch (error: any) {
            logger.error(`Error creating attendance registers: ${error?.message}`);
            throw error;
        }
    }

    /**
     * Update existing attendance registers via Attendance Service API.
     */
    private static async updateAttendanceRegisters(registers: any[], requestInfo?: RequestInfo): Promise<void> {
        try {
            const url = config.host.attendanceHost + config.paths.attendanceRegisterUpdate;
            const RequestInfo = requestInfo || {};
            const requestBody = {
                RequestInfo,
                attendanceRegister: registers
            };

            logger.debug(`Updating ${registers.length} registers via Attendance Service`);
            const response = await httpRequest(url, requestBody);

            if (response?.ResponseInfo?.status?.toUpperCase() === "SUCCESSFUL") {
                logger.info(`Successfully updated ${registers.length} attendance registers`);
            } else {
                logger.error(`Unexpected response from Attendance Service update — status=${response?.ResponseInfo?.status}, registerCount=${registers.length}`);
                throw new Error("Failed to update attendance registers");
            }
        } catch (error: any) {
            logger.error(`Error updating attendance registers: ${error?.message}`);
            throw error;
        }
    }

    /**
     * Build boundary dynamic columns for the Attendance Register List sheet.
     * Identical to the generate class method — must stay in sync so generate and process
     * produce the same column layout and no stale cells accumulate on re-upload.
     *
     * Column order after merge with MDMS schema:
     *   boundary levels (negative orderNumbers) → boundary code (0, hidden) → schema cols (8+)
     */
    private static async getRegisterListBoundaryDynamicColumns(tenantId: string, hierarchyType: string) {
        const response = await searchBoundaryRelationshipDefinition({
            BoundaryTypeHierarchySearchCriteria: {
                tenantId: tenantId,
                hierarchyType: hierarchyType
            }
        });

        if (response?.BoundaryHierarchy?.[0]?.boundaryHierarchy?.length > 0) {
            const boundaryTypes = response.BoundaryHierarchy[0].boundaryHierarchy.map(
                (hierarchy: any) => hierarchy?.boundaryType
            );

            const total = boundaryTypes.length;
            const result: Record<string, any> = {};

            boundaryTypes.forEach((type: string, index: number) => {
                const key = `${hierarchyType}_${type}`.toUpperCase();
                result[key] = { orderNumber: -1 * (total - index), adjustHeight: true, color: '#93c47d', showInProcessed: true };
            });

            // orderNumber 0: after boundary hierarchy levels (negative), before Register ID (8)
            result["HCM_ADMIN_CONSOLE_BOUNDARY_CODE"] = { orderNumber: 0, width: 80, hideColumn: true, adjustHeight: true };
            logger.info(`Register list boundary columns prepared for attendance register processing.`);
            return result;
        } else {
            throw new Error("Boundary Hierarchy not found");
        }
    }
}
