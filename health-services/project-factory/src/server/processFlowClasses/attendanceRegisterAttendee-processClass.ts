import { RequestInfo } from "../config/models/requestInfoSchema";
import { getLocalizedName } from "../utils/campaignUtils";
import { SheetMap, SheetRow } from "../models/SheetMap";
import { logger } from "../utils/logger";
import { sheetDataRowStatuses, dataRowStatuses, attendanceCacheKeys } from "../config/constants";
import { validateResourceDetailsBeforeProcess } from "../utils/sheetManageUtils";
import { attendeeIdentity, attendeeSheetTypes, AttendeeSheetType } from "../utils/attendanceIdentityUtils";
import { AttendanceRegisterId, CampaignNumber, IndividualId, TenantId } from "../config/models/brandedTypes";
import { CampaignDataRow } from "../config/models/campaignDataRow";
import { attendanceSyncDataKeys } from "../config/constants";
import { httpRequest } from "../utils/request";
import config from "../config";
import { getRelatedDataWithCampaign, throwError } from "../utils/genericUtils";
import { produceModifiedMessages } from "../kafka/Producer";
import { searchProjectTypeCampaignService } from "../service/campaignManageService";
import { decrypt } from "../utils/cryptUtils";
import { searchWorkersByIds } from "../utils/workerRegistryUtils";
import { fetchIndividualProfilesForUpload, resolveCampaignDefaultSheetDates, resolvePrefillForUpload } from "../utils/attendanceRegisterUserBulkMappingUtils";

const WORKER_SHEET = "HCM_REGISTER_WORKER_SHEET";
const MARKER_SHEET = "HCM_REGISTER_MARKER_SHEET";
const APPROVER_SHEET = "HCM_REGISTER_APPROVER_SHEET";

const SHEET_NAMES = [WORKER_SHEET, MARKER_SHEET, APPROVER_SHEET];

// Strict regex: dd-MM-yyyy (dash only) OR dd/MM/yyyy (slash only) — no mixed separators
const DASH_DATE_REGEX = /^(\d{2})-(\d{2})-(\d{4})$/;
const SLASH_DATE_REGEX = /^(\d{2})\/(\d{2})\/(\d{4})$/;

// Excel serial date conversion constants
const EXCEL_EPOCH_MS = Date.UTC(1899, 11, 30); // Excel epoch: Dec 30, 1899
const MS_PER_DAY = 86_400_000;
const EXCEL_SERIAL_THRESHOLD = 100_000_000; // Below = Excel serial, above = epoch ms
const ISO_DATE_PREFIX_REGEX = /^\d{4}-\d{2}-\d{2}/; // Matches YYYY-MM-DD start
const WORKER_ID_COLUMN = "HCM_ADMIN_CONSOLE_USER_WORKER_ID";
const FALLBACK_INDIVIDUAL_SEARCH_PATH = "individual/v1/_search";

/** Maps sheet name constant to a short slug used in uniqueIdentifier and _sheetName */
function sheetTypeOf(sheetName: string): AttendeeSheetType {
    if (sheetName === WORKER_SHEET) return attendeeSheetTypes.worker;
    if (sheetName === MARKER_SHEET) return attendeeSheetTypes.marker;
    return attendeeSheetTypes.approver;
}

/**
 * Process class for Attendance Register Attendee Mapping.
 * Resolves individualIds via HRMS, then creates/updates/deletes attendees and staff
 * with idempotency checks.
 * After all API calls, persists rows to campaign_data table keyed by
 * `${registerServiceCode}_${username}_${sheetType}` and re-fetches to build SheetMap.
 */
export class TemplateClass {
    /** The register search and HRMS return unvalidated shapes, so an id is branded only once checked. */
    private static asRegisterId(value: unknown): AttendanceRegisterId | null {
        return typeof value === "string" && value.trim() !== "" ? (value as AttendanceRegisterId) : null;
    }

    private static asIndividualId(value: unknown): IndividualId | null {
        return typeof value === "string" && value.trim() !== "" ? (value as IndividualId) : null;
    }

    /** Both the register and the individual can move under a stable row key, so the stamp is matched in full. */
    static storedDateBelongsToIdentity(storedStamp: string, expectedIdentity: string | null): boolean {
        if (!expectedIdentity || storedStamp === "") return true;
        return storedStamp === expectedIdentity;
    }

    static async process(
        resourceDetails: any,
        wholeSheetData: any,
        localizationMap: Record<string, string>,
        templateConfig: any
    ): Promise<SheetMap> {
        if (!resourceDetails?.additionalDetails?.skipPreValidation) {
            await validateResourceDetailsBeforeProcess("attendanceRegisterAttendeeValidation", resourceDetails, localizationMap);
        }

        const tenantId = resourceDetails?.tenantId;
        logger.info(`Processing attendance register attendee file — tenantId=${tenantId}, campaignId=${resourceDetails?.campaignId}`);
        const requestInfo = resourceDetails?.requestInfo || {};

        const campaign = await this.getCampaignDetails(resourceDetails);
        const campaignNumber = campaign?.campaignNumber;
        const isBulkMappingFlow = this.isBulkMappingResourceType(resourceDetails?.type);
        const campaignDefaults = isBulkMappingFlow ? resolveCampaignDefaultSheetDates(campaign) : null;
        const campaignStartDate = campaignDefaults ? this.parseDate(campaignDefaults.start) : this.toEpochOrNull(campaign?.startDate);
        const campaignEndDate = campaignDefaults ? this.parseDate(campaignDefaults.end) : this.toEpochOrNull(campaign?.endDate);
        const prefill = isBulkMappingFlow ? await resolvePrefillForUpload(resourceDetails, tenantId, requestInfo) : true;

        const sheetRows: Map<string, any[]> = new Map();
        for (const name of SHEET_NAMES) {
            const localizedKey = getLocalizedName(name, localizationMap);
            sheetRows.set(name, wholeSheetData[localizedKey] || []);
        }

        const usernameToRows: Map<string, Array<{ row: any; sheetName: string }>> = new Map();
        for (const sheetName of SHEET_NAMES) {
            const rows = sheetRows.get(sheetName) || [];
            for (const row of rows) {
                const username = this.getCellAsString(row["UserName"]);
                if (!username) {
                    row["#status#"] = sheetDataRowStatuses.INVALID;
                    row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_ATTENDEE_USER_NOT_FOUND", localizationMap) || "User not found in HRMS";
                    continue;
                }
                if (!usernameToRows.has(username)) usernameToRows.set(username, []);
                usernameToRows.get(username)!.push({ row, sheetName });
            }
        }

        const usernameToIndividualId = await this.resolveUsernamesToIndividualIds(
            resourceDetails,
            usernameToRows,
            campaignNumber,
            tenantId,
            requestInfo
        );

        Array.from(usernameToRows.entries()).forEach(([username, rowEntries]) => {
            if (!usernameToIndividualId.has(username)) {
                for (const { row } of rowEntries) {
                    row["#status#"] = sheetDataRowStatuses.INVALID;
                    row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_ATTENDEE_USER_NOT_FOUND", localizationMap) || "User not found in HRMS";
                }
            }
        });

        // Collect ALL register service codes across all rows (for re-fetch filter — includes INVALID rows)
        const allUploadRegisterServiceCodes = new Set<string>();
        for (const name of SHEET_NAMES) {
            for (const row of sheetRows.get(name) || []) {
                const rid = this.getCellAsString(row["HCM_ATTENDANCE_REGISTER_ID"]);
                if (rid) allUploadRegisterServiceCodes.add(rid);
            }
        }

        // Collect non-INVALID register service codes for attendance API calls only
        const registerServiceCodes = new Set<string>();
        for (const name of SHEET_NAMES) {
            for (const row of sheetRows.get(name) || []) {
                if (row["#status#"] === sheetDataRowStatuses.INVALID) continue;
                const rid = this.getCellAsString(row["HCM_ATTENDANCE_REGISTER_ID"]);
                if (rid) registerServiceCodes.add(rid);
            }
        }

        const totalInputRows = SHEET_NAMES.reduce((sum, name) => sum + (sheetRows.get(name)?.length || 0), 0);
        logger.info(`Attendee processing context — campaignNumber=${campaignNumber}, totalInputRows=${totalInputRows}, validRegisters=${registerServiceCodes.size}, allRegisters=${allUploadRegisterServiceCodes.size}`);

        const registerDataMap = await this.fetchRegistersWithEnrollments(Array.from(registerServiceCodes), tenantId, requestInfo);

        // Per-row idempotency decision — collect operations with their row references
        // Row statuses are set AFTER API calls succeed to keep them accurate
        const attendeesToCreate: Array<{ payload: any; row: any }> = [];
        const attendeesToDelete: Array<{ payload: any; row: any }> = [];
        const attendeesToUpdateTag: Array<{ payload: any; row: any }> = [];
        const staffToCreate: Array<{ payload: any; row: any }> = [];
        const staffToDelete: Array<{ payload: any; row: any }> = [];

        for (const sheetName of SHEET_NAMES) {
            const rows = sheetRows.get(sheetName) || [];
            const isWorkerSheet = sheetName === WORKER_SHEET;
            const isMarkerSheet = sheetName === MARKER_SHEET;

            for (const row of rows) {
                if (row["#status#"] === sheetDataRowStatuses.INVALID) continue;

                const username = this.getCellAsString(row["UserName"]);
                const registerId = this.getCellAsString(row["HCM_ATTENDANCE_REGISTER_ID"]);
                const individualId = usernameToIndividualId.get(username) || "";
                // Pass raw cell values directly to parseDate to preserve Date object type
                const enrollmentDateRaw = row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"];
                const deEnrollmentDateRaw = row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"];
                const teamCode = isWorkerSheet ? this.getCellAsString(row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"]) : undefined;

                if (!individualId || !registerId) {
                    row["#status#"] = sheetDataRowStatuses.SKIPPED;
                    continue;
                }

                const hasEnrollmentDate = enrollmentDateRaw !== null && enrollmentDateRaw !== undefined && enrollmentDateRaw !== "";
                const hasDeEnrollmentDate = deEnrollmentDateRaw !== null && deEnrollmentDateRaw !== undefined && deEnrollmentDateRaw !== "";
                const enrollmentDateEpoch = hasEnrollmentDate ? this.parseDate(enrollmentDateRaw) : null;
                const deEnrollmentDateEpoch = hasDeEnrollmentDate ? this.parseDateEndOfDay(deEnrollmentDateRaw) : null;

                const registerData = registerDataMap.get(registerId);
                if (!registerData) {
                    logger.debug(`Row ${row["!row#number!"]}: register ${registerId} not found in fetched data, sheet=${sheetName}`);
                    row["#status#"] = sheetDataRowStatuses.INVALID;
                    row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_ATTENDEE_REGISTER_NOT_FOUND", localizationMap) || "Register not found";
                    continue;
                }

                // Always use the UUID from the register record for API calls.
                // The sheet stores serviceCode in HCM_ATTENDANCE_REGISTER_ID,
                // but attendance APIs require the internal UUID.
                const registerUuid: string = registerData.register.id;

                if (isWorkerSheet) {
                    const attendeesMap: Map<string, any> = registerData?.attendeesMap || new Map();
                    const existing = attendeesMap.get(individualId);
                    const normalizedDates = this.normalizeBulkPrefilledDatesForExisting(
                        isBulkMappingFlow,
                        existing,
                        enrollmentDateEpoch,
                        deEnrollmentDateEpoch,
                        prefill ? campaignStartDate : null,
                        prefill ? campaignEndDate : null
                    );
                    this.collectAttendeeOperation(
                        existing, normalizedDates.enrollmentDateEpoch, normalizedDates.deEnrollmentDateEpoch, teamCode || "",
                        tenantId, registerUuid, individualId, row,
                        attendeesToCreate, attendeesToDelete, attendeesToUpdateTag, localizationMap,
                        registerData,
                        true
                    );
                } else {
                    const staffType = isMarkerSheet ? "OWNER" : "APPROVER";
                    const staffMap: Map<string, any> = registerData?.staffMap || new Map();
                    const staffKey = `${individualId}_${staffType}`;
                    const existing = staffMap.get(staffKey);
                    const normalizedDates = this.normalizeBulkPrefilledDatesForExisting(
                        isBulkMappingFlow,
                        existing,
                        enrollmentDateEpoch,
                        deEnrollmentDateEpoch,
                        prefill ? campaignStartDate : null,
                        prefill ? campaignEndDate : null
                    );
                    this.collectStaffOperation(
                        existing, normalizedDates.enrollmentDateEpoch, normalizedDates.deEnrollmentDateEpoch,
                        tenantId, registerUuid, individualId, staffType, row,
                        staffToCreate, staffToDelete, localizationMap,
                        registerData,
                        true
                    );
                }
            }
        }

        // Execute batched API calls in sequence: creates → deletes (de-enroll) → updateTag
        // batchApiCall sets INVALID on failed rows; success status set only on rows without status
        if (attendeesToCreate.length > 0) {
            await this.batchApiCall(attendeesToCreate, config.paths.attendanceAttendeeCreate, "attendees", requestInfo);
            attendeesToCreate.filter(e => !e.row["#status#"]).forEach(e => { e.row["#status#"] = sheetDataRowStatuses.CREATED; });
            logger.info(`Created ${attendeesToCreate.length} attendees`);
        }
        if (staffToCreate.length > 0) {
            await this.batchApiCall(staffToCreate, config.paths.attendanceStaffCreate, "staff", requestInfo);
            staffToCreate.filter(e => !e.row["#status#"]).forEach(e => { e.row["#status#"] = sheetDataRowStatuses.CREATED; });
            logger.info(`Created ${staffToCreate.length} staff`);
        }
        if (attendeesToDelete.length > 0) {
            await this.batchApiCall(attendeesToDelete, config.paths.attendanceAttendeeDelete, "attendees", requestInfo);
            attendeesToDelete.filter(e => !e.row["#status#"]).forEach(e => { e.row["#status#"] = sheetDataRowStatuses.UPDATED; });
            logger.info(`De-enrolled ${attendeesToDelete.length} attendees`);
        }
        if (staffToDelete.length > 0) {
            await this.batchApiCall(staffToDelete, config.paths.attendanceStaffDelete, "staff", requestInfo);
            staffToDelete.filter(e => !e.row["#status#"]).forEach(e => { e.row["#status#"] = sheetDataRowStatuses.UPDATED; });
            logger.info(`De-enrolled ${staffToDelete.length} staff`);
        }
        if (attendeesToUpdateTag.length > 0) {
            await this.batchApiCall(attendeesToUpdateTag, config.paths.attendanceAttendeeUpdateTag, "attendees", requestInfo);
            attendeesToUpdateTag.filter(e => !e.row["#status#"]).forEach(e => { e.row["#status#"] = sheetDataRowStatuses.UPDATED; });
            logger.info(`Updated tag for ${attendeesToUpdateTag.length} attendees`);
        }

        const skippedCount = SHEET_NAMES.reduce((sum, name) => sum + (sheetRows.get(name) || []).filter((r: any) => r["#status#"] === sheetDataRowStatuses.SKIPPED).length, 0);
        const invalidCount = SHEET_NAMES.reduce((sum, name) => sum + (sheetRows.get(name) || []).filter((r: any) => r["#status#"] === sheetDataRowStatuses.INVALID).length, 0);
        logger.info(`Attendee API operations complete — created: ${attendeesToCreate.length} attendees, ${staffToCreate.length} staff | de-enrolled: ${attendeesToDelete.length} attendees, ${staffToDelete.length} staff | tagUpdated: ${attendeesToUpdateTag.length} | skipped: ${skippedCount} | invalid: ${invalidCount}`);

        // Signal to processResource that some rows failed — let it upload the processed file first
        // (so users can download and see row-level errors), then mark the resource as FAILED.
        if (invalidCount > 0) {
            if (!resourceDetails.additionalDetails) resourceDetails.additionalDetails = {};
            resourceDetails.additionalDetails.processingFailed = true;
            resourceDetails.additionalDetails.processingFailedMessage = `${invalidCount} row(s) failed during processing. Review the processed file for row-level error details.`;
        }

        // ── Persist rows to campaign_data ──────────────────────────────────────
        // Fetch existing rows for this campaign (for upsert decision)
        const existingAttendeeDataMap = await this.buildExistingAttendeeDataMap(campaignNumber, tenantId);

        await this.persistAttendeesToCampaignData(
            sheetRows,
            existingAttendeeDataMap,
            campaignNumber,
            tenantId,
            usernameToIndividualId,
            registerDataMap
        );

        // Wait for Kafka persistence (same pattern as user-processClass)
        const totalRows = SHEET_NAMES.reduce((sum, name) => sum + (sheetRows.get(name)?.length || 0), 0);
        const waitTime = Math.max(3000, totalRows * 5);
        logger.info(`Waiting ${waitTime}ms for campaign_data attendee persistence...`);
        await new Promise(res => setTimeout(res, waitTime));

        // Re-fetch all attendee rows for this campaign, filter by ALL registers in this upload
        // (uses allUploadRegisterServiceCodes to include rows from INVALID rows too, e.g. HRMS-fail with valid register ID)
        const allStoredRows = await getRelatedDataWithCampaign("attendanceRegisterAttendee", campaignNumber, tenantId);
        const filteredRows = allStoredRows.filter(
            (r: any) => r.data?._registerServiceCode && allUploadRegisterServiceCodes.has(r.data._registerServiceCode)
        );
        logger.info(`Re-fetched ${filteredRows.length} rows from campaign_data for ${allUploadRegisterServiceCodes.size} registers`);

        // Group by _sheetName and build SheetMap — strip internal fields before output
        const sheetMap: SheetMap = {};
        for (const name of SHEET_NAMES) {
            const rowsForSheet = filteredRows
                .filter((row) => row.data?._sheetName === name)
                .map((row) => this.toOutputRow(row));
            // Fall back to in-memory sheetRows if nothing stored yet (should not happen after persistence+wait)
            sheetMap[name] = {
                data: rowsForSheet.length > 0 ? rowsForSheet : (sheetRows.get(name) || []),
                dynamicColumns: null
            };
        }
        return sheetMap;
    }

    private static mergeResolvedIndividualIdsFromCache(
        resourceDetails: any,
        usernameToIndividualId: Map<string, string>,
        rowUsernames: Set<string>
    ): void {
        const cached = resourceDetails?.additionalDetails?.[attendanceCacheKeys.RESOLVED_INDIVIDUAL_IDS];
        if (!cached || typeof cached !== "object") return;

        for (const [username, individualId] of Object.entries(cached as Record<string, unknown>)) {
            const normalizedUsername = this.getCellAsString(username);
            const normalizedIndividualId = this.getCellAsString(individualId);
            if (!normalizedUsername || !normalizedIndividualId) continue;
            if (!rowUsernames.has(normalizedUsername)) continue;
            if (!usernameToIndividualId.has(normalizedUsername)) {
                usernameToIndividualId.set(normalizedUsername, normalizedIndividualId);
            }
        }
    }

    /**
     * One processed-file row from a stored attendee row: internal fields stripped, and the synced
     * de-enrolment date surfaced so a removal done outside the console is visible here too.
     */
    private static toOutputRow(storedRow: CampaignDataRow): SheetRow {
        // eslint-disable-next-line @typescript-eslint/no-unused-vars
        const { _registerServiceCode, _sheetName, _denrollmentDate, ...outputRow } = storedRow.data;
        if (storedRow.denrollmentDate != null) {
            outputRow["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"] =
                this.formatEpochAsDate(storedRow.denrollmentDate);
        }
        return outputRow;
    }

    /**
     * Fetch campaign details to obtain campaignNumber (not present in resourceDetails).
     */
    private static async getCampaignDetails(resourceDetails: any): Promise<any> {
        const response = await searchProjectTypeCampaignService({
            tenantId: resourceDetails.tenantId,
            ids: [resourceDetails?.campaignId],
        });
        const campaign = response?.CampaignDetails?.[0];
        if (!campaign) throwError("CAMPAIGN", 400, "CAMPAIGN_NOT_FOUND", "Campaign not found");
        return campaign;
    }

    /**
     * Returns a Map<uniqueIdentifier, existingRow> for all stored attendanceRegisterAttendee
     * rows for this campaign — used to decide SAVE vs UPDATE Kafka topic.
     */
    private static async buildExistingAttendeeDataMap(campaignNumber: string, tenantId: string): Promise<Map<string, CampaignDataRow>> {
        const rows = await getRelatedDataWithCampaign("attendanceRegisterAttendee", campaignNumber, tenantId);
        const map = new Map<string, CampaignDataRow>();
        for (const row of rows) {
            map.set(row.uniqueIdentifier, row);
        }
        return map;
    }

    /**
     * Persist all processed attendee/staff rows to campaign_data via Kafka.
     * uniqueIdentifier = `${registerServiceCode}_${username}_${sheetType}`
     * data stores `_registerServiceCode` and `_sheetName` for later filtering/grouping.
     * - NEW rows → KAFKA_SAVE_SHEET_DATA_TOPIC
     * - EXISTING rows → KAFKA_UPDATE_SHEET_DATA_TOPIC
     */
    private static async persistAttendeesToCampaignData(
        sheetRows: Map<string, Record<string, unknown>[]>,
        existingDataMap: Map<string, CampaignDataRow>,
        campaignNumber: CampaignNumber,
        tenantId: TenantId,
        usernameToIndividualId: Map<string, string>,
        registerDataMap: Map<string, { register?: { id?: unknown } }>
    ): Promise<void> {
        const toSave: any[] = [];
        const toUpdate: any[] = [];
        const existingByIdentity = new Map<string, CampaignDataRow>();
        for (const existingRow of existingDataMap.values()) {
            const identity = this.getCellAsString(existingRow?.uniqueIdAfterProcess);
            if (!identity) continue;
            if (!existingByIdentity.has(identity)) {
                existingByIdentity.set(identity, existingRow);
            }
        }

        for (const sheetName of SHEET_NAMES) {
            const sheetType = sheetTypeOf(sheetName);
            const rows = sheetRows.get(sheetName) || [];

            for (const row of rows) {
                const username = this.getCellAsString(row["UserName"]);
                const registerServiceCode = this.getCellAsString(row["HCM_ATTENDANCE_REGISTER_ID"]);

                if (!username || !registerServiceCode) continue;

                const uniqueIdentifier = `${registerServiceCode}_${username}_${sheetType}`;
                const rowStatus = row["#status#"];
                const dbStatus = rowStatus === sheetDataRowStatuses.INVALID
                    ? dataRowStatuses.failed
                    : dataRowStatuses.completed;

                const dataToStore = {
                    ...row,
                    _registerServiceCode: registerServiceCode,
                    _sheetName: sheetName
                };

                // Stamp the attendance-side identity so de-enrolment events, which carry only UUIDs,
                // can resolve back to this row. Null when the register or individual is unresolved.
                const registerUuid = this.asRegisterId(registerDataMap.get(registerServiceCode)?.register?.id);
                const individualId = this.asIndividualId(usernameToIndividualId.get(username));
                // Fall back to whatever is already stored: HRMS or the register search can fail
                // transiently, and the persister overwrites this column unconditionally, so a blip
                // would otherwise erase a good identity and break every later de-enrolment event.
                const expectedIdentity = registerUuid && individualId
                    ? attendeeIdentity(registerUuid, individualId, sheetType)
                    : null;
                const matchedExistingRow = existingDataMap.get(uniqueIdentifier)
                    || (expectedIdentity ? existingByIdentity.get(expectedIdentity) : undefined);
                const persistedUniqueIdentifier = matchedExistingRow?.uniqueIdentifier || uniqueIdentifier;
                const uniqueIdAfterProcess = expectedIdentity
                    ?? (matchedExistingRow?.uniqueIdAfterProcess ?? null);

                // The echo event can arrive before this row exists, so the sheet value is stamped directly
                const deEnrolmentRaw = row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"];
                const storedDenrollmentDate = TemplateClass.storedDateBelongsToIdentity(
                    String(matchedExistingRow?.uniqueIdAfterProcess ?? ""), expectedIdentity
                ) ? (matchedExistingRow?.denrollmentDate ?? null) : null;
                // Only a row that actually reached the attendance service may set this. A failed or
                // skipped row keeps whatever is stored, so a date whose API call errored is not made
                // permanent and can still be corrected by re-uploading.
                // A blank cell never clears a stored date: an event may have set it between the
                // register fetch and this write, and de-enrolment is one-way per the truth table.
                const parsedDenrollmentDate = this.getCellAsString(deEnrolmentRaw)
                    ? this.parseDateEndOfDay(deEnrolmentRaw)
                    : null;
                const denrollmentDate = dbStatus === dataRowStatuses.completed
                    ? (parsedDenrollmentDate ?? storedDenrollmentDate)
                    : storedDenrollmentDate;

                const payload = {
                    campaignNumber,
                    type: "attendanceRegisterAttendee",
                    uniqueIdentifier: persistedUniqueIdentifier,
                    // Every write carries the merged date, so a re-upload cannot drop one recorded elsewhere
                    data: { ...dataToStore, [attendanceSyncDataKeys.denrollmentDate]: denrollmentDate },
                    status: dbStatus,
                    uniqueIdAfterProcess
                };

                if (matchedExistingRow) {
                    toUpdate.push(payload);
                } else {
                    toSave.push(payload);
                }
            }
        }

        const BATCH_SIZE = config.attendanceRegister.attendeePersistBatchSize;

        for (let i = 0; i < toSave.length; i += BATCH_SIZE) {
            const batch = toSave.slice(i, i + BATCH_SIZE);
            await produceModifiedMessages({ datas: batch }, config.kafka.KAFKA_SAVE_SHEET_DATA_TOPIC, tenantId);
        }
        for (let i = 0; i < toUpdate.length; i += BATCH_SIZE) {
            const batch = toUpdate.slice(i, i + BATCH_SIZE);
            await produceModifiedMessages({ datas: batch }, config.kafka.KAFKA_UPDATE_SHEET_DATA_TOPIC, tenantId);
        }

        logger.info(`Persisted ${toSave.length} new and ${toUpdate.length} updated attendee rows to campaign_data`);
    }

    /**
     * Determine attendee operation and collect into the appropriate list.
     */
    private static collectAttendeeOperation(
        existing: any,
        enrollmentDateEpoch: number | null,
        deEnrollmentDateEpoch: number | null,
        teamCode: string,
        tenantId: string,
        registerId: string,
        individualId: string,
        row: any,
        attendeesToCreate: Array<{ payload: any; row: any }>,
        attendeesToDelete: Array<{ payload: any; row: any }>,
        attendeesToUpdateTag: Array<{ payload: any; row: any }>,
        localizationMap: Record<string, string>,
        registerData: { register: any; attendeesMap: Map<string, any>; staffMap: Map<string, any> },
        allowEnrollmentDateChangeForExisting: boolean = true
    ): void {
        // Clamp dates to register boundaries
        const regStart = registerData.register.startDate;
        const regEnd = registerData.register.endDate;
        const clampedEnrollment = (enrollmentDateEpoch !== null && regStart != null)
            ? Math.max(enrollmentDateEpoch, regStart) : enrollmentDateEpoch;
        const clampedDeEnrollment = ((deEnrollmentDateEpoch !== null && regEnd != null)
            ? Math.min(deEnrollmentDateEpoch, regEnd) : deEnrollmentDateEpoch) || null;

        if (!existing) {
            // Nothing provided at all — skip silently
            if (!clampedEnrollment && !clampedDeEnrollment && !teamCode) {
                row["#status#"] = sheetDataRowStatuses.SKIPPED;
                return;
            }
            // EnrollmentDate is required to create — can't de-enroll or tag without enrolling first
            if (!clampedEnrollment) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_ENROLLMENT_DATE_REQUIRED", localizationMap) || "Enrollment date is required to enroll a new attendee";
                return;
            }
            const payload: any = {
                registerId,
                individualId,
                enrollmentDate: clampedEnrollment,
                tenantId
            };
            if (teamCode) payload.tag = teamCode;
            if (clampedDeEnrollment) payload.denrollmentDate = clampedDeEnrollment;
            attendeesToCreate.push({ payload, row });
            return;
        }

        // Existing attendee — already de-enrolled
        if (existing.denrollmentDate) {
            // Date immutability: reject if calendar dates differ (tolerates epoch differences from timezone migration)
            if (!allowEnrollmentDateChangeForExisting
                && clampedEnrollment !== null
                && existing.enrollmentDate != null
                && !this.sameDateInTz(clampedEnrollment, existing.enrollmentDate)) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_CANNOT_CHANGE_ENROLLMENT_DATE", localizationMap) || "Cannot change enrollment date for this register";
                return;
            }
            if (clampedDeEnrollment !== null && !this.sameDateInTz(clampedDeEnrollment, existing.denrollmentDate)) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_CANNOT_CHANGE_DEENROLLMENT_DATE", localizationMap) || "Cannot change de-enrollment date for this register";
                return;
            }

            // Populate row with existing final state (merge)
            const mergedEnrollment = clampedEnrollment ?? existing.enrollmentDate;
            if (mergedEnrollment != null) row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"] = this.formatEpochAsDate(mergedEnrollment);
            if (existing.denrollmentDate != null) row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"] = this.formatEpochAsDate(existing.denrollmentDate);
            const existingTag = existing.tag || "";
            row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"] = teamCode || existingTag || row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"];

            // Allow ONLY tag update if different
            if (teamCode && teamCode !== existingTag) {
                attendeesToUpdateTag.push({
                    payload: { id: existing.id, registerId, individualId, tenantId, tag: teamCode },
                    row
                });
            } else {
                row["#status#"] = sheetDataRowStatuses.CREATED;
            }
            return;
        }

        // Active attendee — date immutability: reject if calendar date of enrollmentDate is changed
        if (!allowEnrollmentDateChangeForExisting
            && clampedEnrollment !== null
            && existing.enrollmentDate != null
            && !this.sameDateInTz(clampedEnrollment, existing.enrollmentDate)) {
            row["#status#"] = sheetDataRowStatuses.INVALID;
            row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_CANNOT_CHANGE_ENROLLMENT_DATE", localizationMap) || "Cannot change enrollment date for this register";
            return;
        }

        // Merge row: new non-empty wins, else keep existing — format as dd/MM/yyyy for the output file
        const mergedEnrollment = clampedEnrollment ?? existing.enrollmentDate;
        row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"] = mergedEnrollment != null
            ? this.formatEpochAsDate(mergedEnrollment)
            : row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"];
        const mergedDeEnrollment = clampedDeEnrollment ?? existing.denrollmentDate;
        row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"] = mergedDeEnrollment != null
            ? this.formatEpochAsDate(mergedDeEnrollment)
            : row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"];
        row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"] = teamCode || existing.tag || row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"];

        // Active attendee — allow de-enroll (_delete) and tag update (_updateTag) as separate operations
        if (clampedDeEnrollment !== null) {
            attendeesToDelete.push({
                payload: { registerId, individualId, denrollmentDate: clampedDeEnrollment, tenantId },
                row
            });
        }
        if (teamCode && teamCode !== (existing.tag || "")) {
            attendeesToUpdateTag.push({
                payload: { id: existing.id, registerId, individualId, tenantId, tag: teamCode },
                row
            });
        }

        // If neither de-enroll nor tag change, no API calls needed
        if (clampedDeEnrollment === null && !(teamCode && teamCode !== (existing.tag || ""))) {
            row["#status#"] = sheetDataRowStatuses.CREATED;
        }
    }

    /**
     * Determine staff operation and collect into the appropriate list.
     */
    private static collectStaffOperation(
        existing: any,
        enrollmentDateEpoch: number | null,
        deEnrollmentDateEpoch: number | null,
        tenantId: string,
        registerId: string,
        individualId: string,
        staffType: string,
        row: any,
        staffToCreate: Array<{ payload: any; row: any }>,
        staffToDelete: Array<{ payload: any; row: any }>,
        localizationMap: Record<string, string>,
        registerData: { register: any; attendeesMap: Map<string, any>; staffMap: Map<string, any> },
        allowEnrollmentDateChangeForExisting: boolean = true
    ): void {
        // Clamp dates to register boundaries
        const regStart = registerData.register.startDate;
        const regEnd = registerData.register.endDate;
        const clampedEnrollment = (enrollmentDateEpoch !== null && regStart != null)
            ? Math.max(enrollmentDateEpoch, regStart) : enrollmentDateEpoch;
        const clampedDeEnrollment = ((deEnrollmentDateEpoch !== null && regEnd != null)
            ? Math.min(deEnrollmentDateEpoch, regEnd) : deEnrollmentDateEpoch) || null;

        if (!existing) {
            // Nothing provided at all — skip silently
            if (!clampedEnrollment && !clampedDeEnrollment) {
                row["#status#"] = sheetDataRowStatuses.SKIPPED;
                return;
            }
            // EnrollmentDate is required to create — can't de-enroll without enrolling first
            if (!clampedEnrollment) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_ENROLLMENT_DATE_REQUIRED", localizationMap) || "Enrollment date is required to enroll new staff";
                return;
            }
            const payload: any = {
                registerId,
                userId: individualId,
                enrollmentDate: clampedEnrollment,
                tenantId,
                staffType
            };
            if (clampedDeEnrollment !== null) payload.denrollmentDate = clampedDeEnrollment;
            staffToCreate.push({ payload, row });
            return;
        }

        // Existing staff — already de-enrolled
        if (existing.denrollmentDate) {
            // Date immutability: reject if calendar dates differ (tolerates epoch differences from timezone migration)
            if (!allowEnrollmentDateChangeForExisting
                && clampedEnrollment !== null
                && existing.enrollmentDate != null
                && !this.sameDateInTz(clampedEnrollment, existing.enrollmentDate)) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_CANNOT_CHANGE_ENROLLMENT_DATE", localizationMap) || "Cannot change enrollment date for this register";
                return;
            }
            if (clampedDeEnrollment !== null && !this.sameDateInTz(clampedDeEnrollment, existing.denrollmentDate)) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_CANNOT_CHANGE_DEENROLLMENT_DATE", localizationMap) || "Cannot change de-enrollment date for this register";
                return;
            }
            const mergedStaffEnrollment = clampedEnrollment ?? existing.enrollmentDate;
            if (mergedStaffEnrollment != null) row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"] = this.formatEpochAsDate(mergedStaffEnrollment);
            if (existing.denrollmentDate != null) row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"] = this.formatEpochAsDate(existing.denrollmentDate);
            row["#status#"] = sheetDataRowStatuses.CREATED;
            return;
        }

        // Active staff — date immutability: reject if calendar date of enrollmentDate is changed
        if (!allowEnrollmentDateChangeForExisting
            && clampedEnrollment !== null
            && existing.enrollmentDate != null
            && !this.sameDateInTz(clampedEnrollment, existing.enrollmentDate)) {
            row["#status#"] = sheetDataRowStatuses.INVALID;
            row["#errorDetails#"] = getLocalizedName("HCM_ATTENDANCE_CANNOT_CHANGE_ENROLLMENT_DATE", localizationMap) || "Cannot change enrollment date for this register";
            return;
        }

        // Merge row: new non-empty wins, else keep existing — format as dd/MM/yyyy for the output file
        const mergedStaffEnrollment = clampedEnrollment ?? existing.enrollmentDate;
        row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"] = mergedStaffEnrollment != null
            ? this.formatEpochAsDate(mergedStaffEnrollment)
            : row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"];
        const mergedStaffDeEnrollment = clampedDeEnrollment ?? existing.denrollmentDate;
        row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"] = mergedStaffDeEnrollment != null
            ? this.formatEpochAsDate(mergedStaffDeEnrollment)
            : row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"];

        // Active staff — allow de-enroll only (_delete)
        if (clampedDeEnrollment !== null) {
            staffToDelete.push({
                payload: { registerId, userId: individualId, denrollmentDate: clampedDeEnrollment, tenantId },
                row
            });
        } else {
            row["#status#"] = sheetDataRowStatuses.CREATED;
        }
    }

    private static async resolveUsernamesToIndividualIds(
        resourceDetails: any,
        usernameToRows: Map<string, Array<{ row: any; sheetName: string }>>,
        campaignNumber: string,
        tenantId: string,
        requestInfo: RequestInfo
    ): Promise<Map<string, string>> {
        const usernames = Array.from(usernameToRows.keys());
        const usernameToIndividualId = new Map<string, string>();
        this.mergeResolvedIndividualIdsFromCache(resourceDetails, usernameToIndividualId, new Set(usernames));
        await this.dropUnverifiedCachedIds(resourceDetails, usernameToIndividualId, tenantId, requestInfo);
        const resolvedFromCache = usernameToIndividualId.size;
        const resolvedFromHrms = await this.resolveIndividualIds(
            usernames.filter((username) => !usernameToIndividualId.has(username)),
            tenantId.split(".")[0],
            requestInfo
        );
        for (const [username, individualId] of resolvedFromHrms) {
            usernameToIndividualId.set(username, individualId);
        }
        await this.resolveIndividualIdsFromCampaignUsers(usernameToRows, usernameToIndividualId, campaignNumber, tenantId);
        await this.resolveIndividualIdsFromWorkerRegistry(usernameToRows, usernameToIndividualId, tenantId, requestInfo);
        await this.resolveMissingIndividualIdsFromRowCandidates(usernameToRows, usernameToIndividualId, tenantId, requestInfo);
        logger.info(`Resolved ${usernameToIndividualId.size}/${usernames.length} usernames (cache=${resolvedFromCache}, hrms=${resolvedFromHrms.size})`);
        return usernameToIndividualId;
    }

    private static async dropUnverifiedCachedIds(
        resourceDetails: any,
        usernameToIndividualId: Map<string, string>,
        tenantId: string,
        requestInfo: RequestInfo
    ): Promise<void> {
        if (!usernameToIndividualId.size) return;
        const profiles = await fetchIndividualProfilesForUpload(
            resourceDetails,
            tenantId.split(".")[0],
            [...new Set(usernameToIndividualId.values())],
            requestInfo
        );
        for (const [username, individualId] of usernameToIndividualId) {
            if (profiles.get(individualId)?.username !== username) usernameToIndividualId.delete(username);
        }
    }

    /**
     * Resolve individualIds from usernames via HRMS employee search.
     */
    private static async resolveIndividualIds(
        usernames: string[],
        rootTenantId: string,
        requestInfo: RequestInfo
    ): Promise<Map<string, string>> {
        const result = new Map<string, string>();
        if (!usernames.length) return result;

        const searchUrl = config.host.hrmsHost + config.paths.hrmsEmployeeSearch;
        const searchBody = { RequestInfo: requestInfo };
        const parallelLimit = Math.min(config.hrms.hrmsParallelSearchLimit, usernames.length);

        for (let i = 0; i < usernames.length; i += parallelLimit) {
            const window = usernames.slice(i, i + parallelLimit);
            const responses = await Promise.all(
                window.map(async (username) => {
                    const params = { tenantId: rootTenantId, limit: 2, offset: 0, codes: username };
                    try {
                        const response = await httpRequest(searchUrl, searchBody, params);
                        return response?.Employees || [];
                    } catch (err: any) {
                        logger.error(`HRMS search failed for user ${username}: ${err?.message}`);
                        return [];
                    }
                })
            );
            for (const employees of responses) {
                for (const emp of employees) {
                    if (emp?.code && emp?.user?.uuid) {
                        result.set(emp.code, emp.user.uuid);
                    }
                }
            }
        }
        return result;
    }

    private static decryptSafe(value: string): string {
        const raw = this.getCellAsString(value);
        if (!raw) return "";
        try {
            return this.getCellAsString(decrypt(raw));
        } catch {
            return raw;
        }
    }

    private static async resolveIndividualIdsFromCampaignUsers(
        usernameToRows: Map<string, Array<{ row: any; sheetName: string }>>,
        usernameToIndividualId: Map<string, string>,
        campaignNumber: string,
        tenantId: string
    ): Promise<void> {
        if (!campaignNumber) return;
        if ([...usernameToRows.keys()].every((username) => usernameToIndividualId.has(username))) return;
        const userRows = await getRelatedDataWithCampaign("user", campaignNumber, tenantId, dataRowStatuses.completed) as CampaignDataRow[];
        if (!Array.isArray(userRows) || userRows.length === 0) return;

        const byWorkerId = new Map<string, string>();
        const byUserName = new Map<string, string>();

        for (const userRow of userRows) {
            if (userRow?.isDeleted) continue;
            const uuid = this.getCellAsString(userRow?.uniqueIdAfterProcess);
            if (!uuid) continue;
            const data = (userRow?.data || {}) as Record<string, unknown>;
            const workerId = this.getCellAsString(data["HCM_ADMIN_CONSOLE_USER_WORKER_ID"]);
            if (workerId && !byWorkerId.has(workerId)) byWorkerId.set(workerId, uuid);
            const userName = this.decryptSafe(this.getCellAsString(data["UserName"]));
            if (userName && !byUserName.has(userName)) byUserName.set(userName, uuid);
        }

        let resolvedFromCampaignUserRows = 0;
        for (const [username, rowEntries] of usernameToRows.entries()) {
            if (usernameToIndividualId.has(username)) continue;
            let resolved = byUserName.get(username);
            if (!resolved) {
                for (const { row } of rowEntries) {
                    const workerId = this.getCellAsString(row?.[WORKER_ID_COLUMN]);
                    if (workerId && byWorkerId.has(workerId)) {
                        resolved = byWorkerId.get(workerId);
                        break;
                    }
                }
            }
            if (!resolved) continue;
            usernameToIndividualId.set(username, resolved);
            resolvedFromCampaignUserRows++;
        }

        if (resolvedFromCampaignUserRows > 0) {
            logger.info(`Resolved ${resolvedFromCampaignUserRows} username(s) via campaign user data`);
        }
    }

    private static async resolveIndividualIdsFromWorkerRegistry(
        usernameToRows: Map<string, Array<{ row: any; sheetName: string }>>,
        usernameToIndividualId: Map<string, string>,
        tenantId: string,
        requestInfo: RequestInfo
    ): Promise<void> {
        const unresolvedEntries = Array.from(usernameToRows.entries()).filter(([username]) => !usernameToIndividualId.has(username));
        if (!unresolvedEntries.length) return;

        const workerIds = Array.from(new Set(
            unresolvedEntries.flatMap(([, rows]) => rows.map(({ row }) => this.getCellAsString(row?.[WORKER_ID_COLUMN])).filter(Boolean))
        ));
        if (!workerIds.length) return;

        let workers: any[] = [];
        try {
            workers = await searchWorkersByIds(workerIds, tenantId, requestInfo);
        } catch (error: any) {
            logger.warn(`Worker registry lookup failed for attendee resolution fallback: ${error?.message}`);
            return;
        }

        const workerIdToIndividualId = new Map<string, string>();
        for (const worker of workers || []) {
            const workerId = this.getCellAsString(worker?.id);
            const individualIds = Array.isArray(worker?.individualIds) ? worker.individualIds : [];
            const resolvedIndividualId = individualIds
                .map((id: unknown) => this.getCellAsString(id))
                .find((id: string) => Boolean(id));
            if (!workerId || !resolvedIndividualId) continue;
            workerIdToIndividualId.set(workerId, resolvedIndividualId);
        }

        let resolvedFromWorkerRegistry = 0;
        for (const [username, rows] of unresolvedEntries) {
            for (const { row } of rows) {
                const workerId = this.getCellAsString(row?.[WORKER_ID_COLUMN]);
                const individualId = workerIdToIndividualId.get(workerId);
                if (!individualId) continue;
                usernameToIndividualId.set(username, individualId);
                resolvedFromWorkerRegistry++;
                break;
            }
        }

        if (resolvedFromWorkerRegistry > 0) {
            logger.info(`Resolved ${resolvedFromWorkerRegistry} username(s) via worker registry data`);
        }
    }

    /**
     * Some downloaded attendee sheets (notably marker rows) may carry Individual UUIDs
     * in UserName when a profile username was unavailable during generation.
     * Resolve those rows by validating candidate individualIds from sheet values.
     */
    private static async resolveMissingIndividualIdsFromRowCandidates(
        usernameToRows: Map<string, Array<{ row: any; sheetName: string }>>,
        usernameToIndividualId: Map<string, string>,
        tenantId: string,
        requestInfo: RequestInfo
    ): Promise<void> {
        const unresolved = Array.from(usernameToRows.entries()).filter(([username]) => !usernameToIndividualId.has(username));
        if (!unresolved.length) return;

        const usernameToCandidates = new Map<string, Set<string>>();
        const candidateIds = new Set<string>();

        for (const [username, rowEntries] of unresolved) {
            const candidates = new Set<string>();
            for (const { row } of rowEntries) {
                const workerId = this.getCellAsString(row?.[WORKER_ID_COLUMN]);
                if (workerId) candidates.add(workerId);
            }
            candidates.add(username);
            usernameToCandidates.set(username, candidates);
            for (const id of candidates) candidateIds.add(id);
        }

        const existingIds = await this.fetchExistingIndividualIds(Array.from(candidateIds), tenantId, requestInfo);
        let fallbackResolvedCount = 0;
        for (const [username, candidates] of usernameToCandidates.entries()) {
            const existingCandidates = Array.from(candidates).filter((id) => existingIds.has(id));
            if (existingCandidates.length !== 1) continue;
            usernameToIndividualId.set(username, existingCandidates[0]);
            fallbackResolvedCount++;
        }

        if (fallbackResolvedCount > 0) {
            logger.info(`Resolved ${fallbackResolvedCount} username(s) via workerId/individualId fallback`);
        }
    }

    private static async fetchExistingIndividualIds(
        candidateIds: string[],
        tenantId: string,
        requestInfo: RequestInfo
    ): Promise<Set<string>> {
        const existing = new Set<string>();
        if (!candidateIds.length) return existing;

        const uniqueIds = Array.from(new Set(candidateIds.map((id) => this.getCellAsString(id)).filter(Boolean)));
        if (!uniqueIds.length) return existing;

        const rootTenantId = tenantId.split(".")[0];
        const primaryUrl = config.host.healthIndividualHost + config.paths.healthIndividualSearch;
        const fallbackUrl = config.host.healthIndividualHost + FALLBACK_INDIVIDUAL_SEARCH_PATH;
        const useFallbackProbe = config.paths.healthIndividualSearch !== FALLBACK_INDIVIDUAL_SEARCH_PATH;
        const batchSize = Math.max(1, config.user?.individualSearchBatchSize || 50);

        for (let offset = 0; offset < uniqueIds.length; offset += batchSize) {
            const batch = uniqueIds.slice(offset, offset + batchSize);
            const payload = { RequestInfo: requestInfo || {}, Individual: { id: batch } };
            const params = { tenantId: rootTenantId, limit: batch.length + 5, offset: 0 };

            let individuals: any[] = [];
            try {
                const primary = await httpRequest(primaryUrl, payload, params, "post", "", undefined, false, false, true);
                individuals = Array.isArray(primary?.Individual) ? primary.Individual : [];
            } catch (error: any) {
                logger.warn(`Primary individual lookup failed for attendee fallback resolution: ${error?.message}`);
            }

            if (individuals.length === 0 && useFallbackProbe) {
                try {
                    const fallback = await httpRequest(fallbackUrl, payload, params, "post", "", undefined, false, false, true);
                    individuals = Array.isArray(fallback?.Individual) ? fallback.Individual : [];
                } catch (error: any) {
                    logger.warn(`Fallback individual lookup failed for attendee fallback resolution: ${error?.message}`);
                }
            }

            for (const individual of individuals) {
                const id = this.getCellAsString(individual?.id);
                if (id) existing.add(id);
            }
        }

        return existing;
    }

    /**
     * Fetch attendance registers and build attendeesMap and staffMap for each.
     */
    private static async fetchRegistersWithEnrollments(
        registerServiceCodes: string[],
        tenantId: string,
        requestInfo: RequestInfo
    ): Promise<Map<string, { register: any; attendeesMap: Map<string, any>; staffMap: Map<string, any> }>> {
        const result = new Map<string, { register: any; attendeesMap: Map<string, any>; staffMap: Map<string, any> }>();
        if (!registerServiceCodes.length) return result;

        const url = config.host.attendanceHost + config.paths.attendanceRegisterSearch;
        const RequestInfo = requestInfo;
        const parallelLimit = config.attendanceRegister.serviceCodeParallelSearchLimit;

        for (let i = 0; i < registerServiceCodes.length; i += parallelLimit) {
            const window = registerServiceCodes.slice(i, i + parallelLimit);
            const responses = await Promise.all(
                window.map(code =>
                    httpRequest(url, { RequestInfo }, {
                        tenantId,
                        serviceCode: code,
                        includeAttendee: true,
                        includeStaff: true
                    })
                        .then((res: any) => ({ code, res }))
                        .catch((err: any) => {
                            logger.warn(`Error fetching register for serviceCode ${code}: ${err?.message}`);
                            return { code, res: null };
                        })
                )
            );
            for (const { code, res } of responses) {
                const register = res?.attendanceRegister?.[0];
                if (!register) {
                    logger.warn(`No register found for serviceCode ${code}`);
                    continue;
                }
                const attendeesMap = new Map<string, any>();
                for (const attendee of register.attendees || []) {
                    if (attendee.individualId) attendeesMap.set(attendee.individualId, attendee);
                }
                const staffMap = new Map<string, any>();
                for (const staff of register.staff || []) {
                    const type = staff.staffType || "OWNER";
                    if (staff.userId) staffMap.set(`${staff.userId}_${type}`, staff);
                }
                result.set(code, { register, attendeesMap, staffMap });
            }
        }
        return result;
    }

    /**
     * Execute items in batches against an attendance API endpoint.
     * On batch failure, sets INVALID + errorDetails on each row in the failed batch.
     */
    private static async batchApiCall(
        items: Array<{ payload: any; row: any }>,
        urlPath: string,
        bodyKey: string,
        requestInfo: RequestInfo
    ): Promise<void> {
        const url = config.host.attendanceHost + urlPath;
        for (let i = 0; i < items.length; i += config.attendanceRegister.batchSize) {
            const batchItems = items.slice(i, i + config.attendanceRegister.batchSize);
            const body: any = { [bodyKey]: batchItems.map(e => e.payload), RequestInfo: requestInfo };
            try {
                await httpRequest(url, body);
            } catch (err: any) {
                const socket = (err as any)?.request?.socket;
                if (socket && !socket.destroyed) socket.destroy();
                logger.error(`Attendance API call failed — endpoint=${urlPath}, batchStart=${i}, batchSize=${batchItems.length}, rowNumbers=[${batchItems.map(item => item.row["!row#number!"] || "?").join(",")}]: ${err?.message}`);
                for (const item of batchItems) {
                    item.row["#status#"] = sheetDataRowStatuses.INVALID;
                    item.row["#errorDetails#"] = err?.message || "API call failed";
                }
            }
        }
    }

    // ── Timezone-aware date utilities ──────────────────────────────────────

    /** Cached Intl formatter for the configured server timezone */
    private static tzFormatter: Intl.DateTimeFormat | null = null;

    private static getTzFormatter(): Intl.DateTimeFormat {
        if (!this.tzFormatter) {
            this.tzFormatter = new Intl.DateTimeFormat('en-US', {
                timeZone: config.appTimezone,
                year: 'numeric', month: '2-digit', day: '2-digit',
                hour: '2-digit', minute: '2-digit', second: '2-digit',
                hour12: false
            });
        }
        return this.tzFormatter;
    }

    /**
     * Returns epoch ms for midnight (00:00:00.000) of the given date in the configured server timezone.
     * Uses Intl.DateTimeFormat to resolve the UTC offset for the target timezone.
     */
    private static midnightEpochInTz(year: number, month: number, day: number): number {
        const utcGuess = Date.UTC(year, month, day);
        const parts = this.getTzFormatter().formatToParts(new Date(utcGuess));
        const get = (type: string) => {
            const part = parts.find(p => p.type === type);
            if (!part) throw new Error(`Intl.DateTimeFormat did not return a '${type}' part for timezone ${config.appTimezone}`);
            return parseInt(part.value, 10);
        };
        const localHour = get('hour') === 24 ? 0 : get('hour');
        const localMinute = get('minute');
        const localSecond = get('second');
        const localYear = get('year');
        const localMonth = get('month') - 1;
        const localDay = get('day');
        const localAsUtc = Date.UTC(localYear, localMonth, localDay, localHour, localMinute, localSecond);
        const offsetMs = localAsUtc - utcGuess;
        return Date.UTC(year, month, day) - offsetMs;
    }

    /**
     * Returns epoch ms for end of day (23:59:59.999) of the given date in the configured server timezone.
     * Computed as midnight of the next day minus 1ms.
     */
    private static endOfDayEpochInTz(year: number, month: number, day: number): number {
        const nextDay = new Date(Date.UTC(year, month, day + 1));
        return this.midnightEpochInTz(nextDay.getUTCFullYear(), nextDay.getUTCMonth(), nextDay.getUTCDate()) - 1;
    }

    /**
     * Extracts calendar date parts {year, month, day} from an epoch ms value in the configured server timezone.
     * Used for date-based comparisons (immutability checks, range validation).
     */
    private static epochToDatePartsInTz(epochMs: number): { year: number; month: number; day: number } {
        const parts = this.getTzFormatter().formatToParts(new Date(epochMs));
        const get = (type: string) => {
            const part = parts.find(p => p.type === type);
            if (!part) throw new Error(`Intl.DateTimeFormat did not return a '${type}' part for timezone ${config.appTimezone}`);
            return parseInt(part.value, 10);
        };
        return { year: get('year'), month: get('month'), day: get('day') };
    }

    /** Compare two date-part objects. Returns true if a and b represent the same calendar date. */
    private static sameDateInTz(aEpoch: number, bEpoch: number): boolean {
        const a = this.epochToDatePartsInTz(aEpoch);
        const b = this.epochToDatePartsInTz(bEpoch);
        return a.year === b.year && a.month === b.month && a.day === b.day;
    }

    /** Format epoch ms as dd/MM/yyyy in server timezone */
    private static formatEpochAsDate(epochMs: number): string {
        const { year, month, day } = this.epochToDatePartsInTz(epochMs);
        const dd = String(day).padStart(2, '0');
        const mm = String(month).padStart(2, '0');
        return `${dd}/${mm}/${year}`;
    }

    // ── Date parsing ────────────────────────────────────────────────────────

    /**
     * Parse date value to epoch ms at start of day (midnight) in the configured server timezone.
     * Supports Date objects, existing epoch numbers, and dd-MM-yyyy / dd/MM/yyyy strings.
     */
    private static parseDate(value: any): number | null {
        if (value instanceof Date) {
            if (isNaN(value.getTime())) return null;
            return this.midnightEpochInTz(value.getFullYear(), value.getMonth(), value.getDate());
        }
        if (typeof value === "number") {
            if (value < EXCEL_SERIAL_THRESHOLD) {
                // Excel serial date: days since Dec 30, 1899
                const utcDate = new Date(EXCEL_EPOCH_MS + value * MS_PER_DAY);
                return this.midnightEpochInTz(utcDate.getUTCFullYear(), utcDate.getUTCMonth(), utcDate.getUTCDate());
            }
            return value;
        }
        const str = String(value).trim();
        // Handle ISO 8601 strings (e.g., "2026-04-05T00:00:00.000Z" from getRawCellValue)
        if (ISO_DATE_PREFIX_REGEX.test(str)) {
            const isoDate = new Date(str);
            if (!isNaN(isoDate.getTime())) {
                const parts = this.epochToDatePartsInTz(isoDate.getTime());
                return this.midnightEpochInTz(parts.year, parts.month - 1, parts.day);
            }
        }
        const match = DASH_DATE_REGEX.exec(str) || SLASH_DATE_REGEX.exec(str);
        if (!match) return null;
        const day = parseInt(match[1], 10);
        const month = parseInt(match[2], 10) - 1;
        const year = parseInt(match[3], 10);
        // Validate date is real (e.g., reject Feb 31)
        const check = new Date(Date.UTC(year, month, day));
        if (check.getUTCFullYear() !== year || check.getUTCMonth() !== month || check.getUTCDate() !== day) {
            return null;
        }
        return this.midnightEpochInTz(year, month, day);
    }

    /**
     * Parse date value to epoch ms at end of day (23:59:59.999) in the configured server timezone.
     * Used for de-enrollment dates so they represent the last moment of the given day.
     */
    private static parseDateEndOfDay(value: any): number | null {
        if (value instanceof Date) {
            if (isNaN(value.getTime())) return null;
            return this.endOfDayEpochInTz(value.getFullYear(), value.getMonth(), value.getDate());
        }
        if (typeof value === "number") {
            if (value < EXCEL_SERIAL_THRESHOLD) {
                const utcDate = new Date(EXCEL_EPOCH_MS + value * MS_PER_DAY);
                return this.endOfDayEpochInTz(utcDate.getUTCFullYear(), utcDate.getUTCMonth(), utcDate.getUTCDate());
            }
            return value;
        }
        const str = String(value).trim();
        if (ISO_DATE_PREFIX_REGEX.test(str)) {
            const isoDate = new Date(str);
            if (!isNaN(isoDate.getTime())) {
                const parts = this.epochToDatePartsInTz(isoDate.getTime());
                return this.endOfDayEpochInTz(parts.year, parts.month - 1, parts.day);
            }
        }
        const match = DASH_DATE_REGEX.exec(str) || SLASH_DATE_REGEX.exec(str);
        if (!match) return null;
        const day = parseInt(match[1], 10);
        const month = parseInt(match[2], 10) - 1;
        const year = parseInt(match[3], 10);
        const check = new Date(Date.UTC(year, month, day));
        if (check.getUTCFullYear() !== year || check.getUTCMonth() !== month || check.getUTCDate() !== day) {
            return null;
        }
        return this.endOfDayEpochInTz(year, month, day);
    }

    private static isBulkMappingResourceType(type: unknown): boolean {
        if (typeof type !== "string") return false;
        return type.includes("attendanceRegisterUserBulkMapping");
    }

    private static toEpochOrNull(value: unknown): number | null {
        if (value === null || value === undefined || value === "") return null;
        const parsed = Number(value);
        return Number.isFinite(parsed) ? parsed : null;
    }

    private static normalizeBulkPrefilledDatesForExisting(
        isBulkMappingFlow: boolean,
        existing: any,
        enrollmentDateEpoch: number | null,
        deEnrollmentDateEpoch: number | null,
        campaignStartDate: number | null,
        campaignEndDate: number | null
    ): { enrollmentDateEpoch: number | null; deEnrollmentDateEpoch: number | null } {
        if (!isBulkMappingFlow || !existing) {
            return { enrollmentDateEpoch, deEnrollmentDateEpoch };
        }

        let normalizedEnrollmentDate = enrollmentDateEpoch;
        let normalizedDeEnrollmentDate = deEnrollmentDateEpoch;

        const matches = (date: number, other: unknown): boolean =>
            other !== null && other !== undefined && other !== "" && this.sameDateInTz(date, Number(other));

        if (
            normalizedEnrollmentDate !== null
            && (matches(normalizedEnrollmentDate, campaignStartDate) || matches(normalizedEnrollmentDate, existing.enrollmentDate))
        ) {
            normalizedEnrollmentDate = null;
        }

        if (
            normalizedDeEnrollmentDate !== null
            && (matches(normalizedDeEnrollmentDate, campaignEndDate) || matches(normalizedDeEnrollmentDate, existing.denrollmentDate))
        ) {
            normalizedDeEnrollmentDate = null;
        }

        return {
            enrollmentDateEpoch: normalizedEnrollmentDate,
            deEnrollmentDateEpoch: normalizedDeEnrollmentDate
        };
    }

    private static getCellAsString(value: any): string {
        if (value === null || value === undefined || value === "") return "";
        if (value instanceof Date) return value.toISOString();
        return String(value).trim();
    }
}
