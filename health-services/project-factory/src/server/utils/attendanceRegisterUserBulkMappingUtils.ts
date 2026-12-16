import config from "../config";
import { attendanceColumnKeys, attendanceSheetNames, sheetDataRowStatuses } from "../config/constants";
import { RequestInfo } from "../config/models/requestInfoSchema";
import { SheetMap } from "../models/SheetMap";
import { getLocalizedName } from "./campaignUtils";
import { logger } from "./logger";
import { httpRequest } from "./request";
import { searchMDMSDataViaV2Api } from "../api/coreApis";
import { formatEpochAsSheetDate } from "./attendanceIdentityUtils";

const INDIVIDUAL_SEARCH_BATCH_SIZE = 100;
const BULK_MAPPING_CONFIG_SCHEMA_CODE = "HCM-ADMIN-CONSOLE.attendanceBulkMappingConfig";
const BULK_MAPPING_CONFIG_ID = "attendanceRegisterUserBulkMapping";
const FALLBACK_INDIVIDUAL_SEARCH_PATH = "individual/v1/_search";

const ALL_ATTENDANCE_SHEETS = [
    attendanceSheetNames.WORKER,
    attendanceSheetNames.MARKER,
    attendanceSheetNames.APPROVER,
];

export const bulkRegisterColumnKeys = {
    registerCode: "HCM_ATTENDANCE_REGISTER_CODE",
    registerName: "HCM_ATTENDANCE_REGISTER_NAME",
    registerUuid: "HCM_ATTENDANCE_REGISTER_UUID",
};

function bulkRegisterDynamicColumns() {
    return {
        [bulkRegisterColumnKeys.registerCode]: { orderNumber: 0.01, width: 22, freezeColumn: true },
        [bulkRegisterColumnKeys.registerName]: { orderNumber: 0.02, width: 36 },
        [bulkRegisterColumnKeys.registerUuid]: { orderNumber: 0.03, width: 42 },
        [attendanceColumnKeys.REGISTER_ID]: { hideColumn: true },
    };
}

export const bulkAttendanceColumnKeys = {
    registerCode: bulkRegisterColumnKeys.registerCode,
    registerName: bulkRegisterColumnKeys.registerName,
    registerUuid: bulkRegisterColumnKeys.registerUuid,
    userName: "HCM_ADMIN_CONSOLE_USER_NAME",
    workerId: "HCM_ADMIN_CONSOLE_USER_WORKER_ID",
    role: "HCM_ADMIN_CONSOLE_USER_ROLE",
    teamCode: attendanceColumnKeys.TEAM_CODE,
    enrollmentDate: attendanceColumnKeys.ENROLLMENT_DATE,
    deenrollmentDate: attendanceColumnKeys.DEENROLLMENT_DATE,
    username: attendanceColumnKeys.USERNAME,
    registerId: attendanceColumnKeys.REGISTER_ID,
};

export interface IndividualProfile {
    username: string;
    displayName: string;
}

export type RowsBySheetName = Map<string, Record<string, any>[]>;

function createEmptyRowsBySheetName(): RowsBySheetName {
    return new Map<string, Record<string, any>[]>(ALL_ATTENDANCE_SHEETS.map((sheetName) => [sheetName, []]));
}

export function cellAsString(value: unknown): string {
    if (value === null || value === undefined) return "";
    return String(value).trim();
}

function hasCellValue(value: unknown): boolean {
    return cellAsString(value).length > 0;
}

function firstNonBlank(...values: unknown[]): string {
    for (const value of values) {
        const normalized = cellAsString(value);
        if (normalized) return normalized;
    }
    return "";
}

function localizedError(
    key: string,
    localizationMap: Record<string, string> | undefined,
    fallback: string
): string {
    if (!localizationMap) return fallback;
    const localized = cellAsString(getLocalizedName(key, localizationMap));
    if (!localized || localized === key) return fallback;
    return localized;
}

function displayNameFromIndividual(individual: Record<string, any>): string {
    const name = individual?.name || {};
    return firstNonBlank(
        [cellAsString(name?.givenName), cellAsString(name?.otherNames), cellAsString(name?.familyName)]
            .filter(Boolean)
            .join(" ")
            .trim(),
        cellAsString(individual?.username)
    );
}

export function getBulkRowsBySheetName(
    wholeSheetData: Record<string, any>,
    localizationMap: Record<string, string>
): RowsBySheetName {
    const rowsBySheetName = createEmptyRowsBySheetName();
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        const localizedSheetName = getLocalizedName(sheetName, localizationMap);
        const rows = wholeSheetData?.[localizedSheetName];
        rowsBySheetName.set(sheetName, Array.isArray(rows) ? rows : []);
    }
    return rowsBySheetName;
}

export function collectBulkWorkerIds(rowsBySheetName: RowsBySheetName): string[] {
    const ids: string[] = [];
    const seen = new Set<string>();
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        for (const row of rowsBySheetName.get(sheetName) || []) {
            const workerId = cellAsString(row?.[bulkAttendanceColumnKeys.workerId]);
            if (!workerId || seen.has(workerId)) continue;
            seen.add(workerId);
            ids.push(workerId);
        }
    }
    return ids;
}

const profilesByUpload = new WeakMap<object, { known: Map<string, IndividualProfile>; asked: Set<string> }>();

const ATTENDANCE_GENERATE_SCHEMA_CODE = "HCM-ADMIN-CONSOLE.excelIngestionGenerate";
const ATTENDANCE_GENERATE_CONFIG_ID = "attendanceRegisterAttendee";

export const FALLBACK_ATTENDANCE_ROLE_CONFIG: Record<string, string[]> = {
    [attendanceSheetNames.APPROVER]: ["PROXIMITY_SUPERVISOR", "CAMPAIGN_SUPERVISOR"],
    [attendanceSheetNames.MARKER]: ["TEAM_SUPERVISOR", "WAREHOUSE_MANAGER"],
    [attendanceSheetNames.WORKER]: ["DISTRIBUTOR", "REGISTRAR", "FIELD_SUPPORT", "HEALTH_FACILITY_WORKER"],
};

export const FALLBACK_DEFAULT_STAFF_ROLE: Record<string, string> = {
    [attendanceSheetNames.MARKER]: "TEAM_SUPERVISOR",
    [attendanceSheetNames.APPROVER]: "PROXIMITY_SUPERVISOR",
};

export interface AttendanceBoundaryFilter {
    mode?: string;
    levelConfig?: Record<string, string>;
}

export interface AttendanceSheetConfig {
    roleSets: Record<string, Set<string>>;
    defaultStaffRoles: Record<string, string>;
    boundaryFilters: Record<string, AttendanceBoundaryFilter | undefined>;
}

const normalizeRoles = (roles: unknown): string[] =>
    Array.isArray(roles)
        ? Array.from(new Set(roles.map((role) => String(role ?? "").trim().toUpperCase()).filter(Boolean)))
        : [];

function readBoundaryFilters(sheets: unknown): Record<string, AttendanceBoundaryFilter | undefined> {
    const boundaryFilters: Record<string, AttendanceBoundaryFilter | undefined> = {};
    for (const sheet of Array.isArray(sheets) ? sheets : []) {
        const sheetRecord = asRecord(sheet);
        const filter = asRecord(sheetRecord?.boundaryFilter);
        const sheetName = typeof sheetRecord?.sheetName === "string" ? sheetRecord.sheetName : "";
        if (!sheetName || typeof filter?.mode !== "string" || !filter.mode) continue;
        const levelConfig = asRecord(filter.levelConfig) as Record<string, string> | undefined;
        boundaryFilters[sheetName] = levelConfig ? { mode: filter.mode, levelConfig } : { mode: filter.mode };
    }
    return boundaryFilters;
}

/** Sheet keys present in MDMS are used as-is; a missing sheet key keeps its full fallback list. */
export function buildAttendanceSheetConfig(mdmsData: unknown): AttendanceSheetConfig {
    const data = asRecord(mdmsData);
    const rawRoleConfig = asRecord(data?.attendanceRoleConfig);
    const configured: Record<string, string[] | undefined> = {};
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        if (rawRoleConfig && Object.prototype.hasOwnProperty.call(rawRoleConfig, sheetName)) {
            configured[sheetName] = normalizeRoles(rawRoleConfig[sheetName]);
        }
    }
    const roleSets: Record<string, Set<string>> = {};
    const defaultStaffRoles: Record<string, string> = {};
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        const roles = configured[sheetName] ?? FALLBACK_ATTENDANCE_ROLE_CONFIG[sheetName];
        roleSets[sheetName] = new Set(roles);
        if (FALLBACK_DEFAULT_STAFF_ROLE[sheetName]) {
            defaultStaffRoles[sheetName] = configured[sheetName]?.[0] || FALLBACK_DEFAULT_STAFF_ROLE[sheetName];
        }
    }

    const allRoles = new Set(ALL_ATTENDANCE_SHEETS.flatMap((sheetName) => Array.from(roleSets[sheetName])));
    const overlapping = Array.from(allRoles).filter(
        (role) => ALL_ATTENDANCE_SHEETS.filter((sheetName) => roleSets[sheetName].has(role)).length > 1
    );
    if (overlapping.length) {
        logger.warn(`attendanceRoleConfig lists roles under more than one sheet (APPROVER > MARKER > WORKER wins): ${overlapping.join(",")}`);
    }

    return { roleSets, defaultStaffRoles, boundaryFilters: readBoundaryFilters(data?.sheets) };
}

export async function resolveAttendanceSheetConfig(tenantId: string, requestInfo?: RequestInfo): Promise<AttendanceSheetConfig> {
    try {
        const response = await searchMDMSDataViaV2Api({
            tenantId,
            schemaCode: ATTENDANCE_GENERATE_SCHEMA_CODE,
            uniqueIdentifiers: [ATTENDANCE_GENERATE_CONFIG_ID]
        } as any, false, requestInfo);
        const sheetConfig = buildAttendanceSheetConfig(response?.mdms?.[0]?.data);
        logger.info(`Attendance sheet config (tenant=${tenantId}): roles=${JSON.stringify(
            Object.fromEntries(Object.entries(sheetConfig.roleSets).map(([sheet, roles]) => [sheet, Array.from(roles)]))
        )} boundaryFilters=${JSON.stringify(sheetConfig.boundaryFilters)}`);
        return sheetConfig;
    } catch (error: any) {
        logger.warn(`Attendance sheet config lookup failed for tenant ${tenantId}, using fallback roles: ${error?.message}`);
        return buildAttendanceSheetConfig(undefined);
    }
}

export async function resolvePrefillUnmappedRows(tenantId: string, requestInfo?: RequestInfo): Promise<boolean> {
    try {
        const response = await searchMDMSDataViaV2Api({
            tenantId,
            schemaCode: BULK_MAPPING_CONFIG_SCHEMA_CODE,
            uniqueIdentifiers: [BULK_MAPPING_CONFIG_ID]
        } as any, false, requestInfo);
        const value = response?.mdms?.[0]?.data?.prefillUnmappedRows;
        const resolved = typeof value === "boolean" ? value : true;
        logger.info(`Bulk mapping prefillUnmappedRows=${resolved} (tenant=${tenantId}, configured=${String(value)})`);
        return resolved;
    } catch (error: any) {
        logger.warn(`Bulk mapping config lookup failed for tenant ${tenantId}, defaulting prefillUnmappedRows=true: ${error?.message}`);
        return true;
    }
}

const prefillByUpload = new WeakMap<object, Promise<boolean>>();

export function resolvePrefillForUpload(upload: unknown, tenantId: string, requestInfo?: RequestInfo): Promise<boolean> {
    const key = uploadMemoKey(upload);
    if (!key) return resolvePrefillUnmappedRows(tenantId, requestInfo);
    let loading = prefillByUpload.get(key);
    if (!loading) {
        loading = resolvePrefillUnmappedRows(tenantId, requestInfo);
        prefillByUpload.set(key, loading);
    }
    return loading;
}

export function uploadMemoKey(upload: unknown): object | null {
    if (!upload || typeof upload !== "object") return null;
    const additionalDetails = (upload as { additionalDetails?: unknown }).additionalDetails;
    return additionalDetails && typeof additionalDetails === "object" ? additionalDetails : upload;
}

/** Bulk upload, per-register validation and processing all check the same ids; each is fetched once per upload. */
export async function fetchIndividualProfilesForUpload(
    upload: unknown,
    tenantId: string,
    individualIds: string[],
    requestInfo?: RequestInfo
): Promise<Map<string, IndividualProfile>> {
    const key = uploadMemoKey(upload);
    if (!key) {
        return fetchIndividualProfilesById(tenantId, individualIds, requestInfo);
    }
    let memo = profilesByUpload.get(key);
    if (!memo) {
        memo = { known: new Map<string, IndividualProfile>(), asked: new Set<string>() };
        profilesByUpload.set(key, memo);
    }
    const { known, asked } = memo;
    const missing = Array.from(new Set(individualIds.map((id) => cellAsString(id)).filter((id) => id && !asked.has(id))));
    if (missing.length) {
        for (const [id, profile] of await fetchIndividualProfilesById(tenantId, missing, requestInfo, asked)) {
            known.set(id, profile);
        }
    }
    return known;
}

export async function fetchIndividualProfilesById(
    tenantId: string,
    individualIds: string[],
    requestInfo?: RequestInfo,
    answered?: Set<string>
): Promise<Map<string, IndividualProfile>> {
    const profiles = new Map<string, IndividualProfile>();
    if (individualIds.length === 0) return profiles;

    const uniqueIds = Array.from(new Set(individualIds.map((id) => cellAsString(id)).filter(Boolean)));
    if (!uniqueIds.length) return profiles;

    const primaryUrl = config.host.healthIndividualHost + config.paths.healthIndividualSearch;
    const fallbackUrl = config.host.healthIndividualHost + FALLBACK_INDIVIDUAL_SEARCH_PATH;
    const useFallbackProbe = config.paths.healthIndividualSearch !== FALLBACK_INDIVIDUAL_SEARCH_PATH;
    const RequestInfo = requestInfo || {};

    for (let offset = 0; offset < uniqueIds.length; offset += INDIVIDUAL_SEARCH_BATCH_SIZE) {
        const batch = uniqueIds.slice(offset, offset + INDIVIDUAL_SEARCH_BATCH_SIZE);
        const payload = { RequestInfo, Individual: { id: batch } };
        const params = { tenantId, limit: batch.length + 5, offset: 0 };

        const primary = await httpRequest(primaryUrl, payload, params, "post", "", undefined, false, false, true);
        let individuals = Array.isArray(primary?.Individual) ? primary.Individual : [];
        let gotResponse = Array.isArray(primary?.Individual);

        if (individuals.length === 0 && useFallbackProbe) {
            const fallback = await httpRequest(fallbackUrl, payload, params, "post", "", undefined, false, false, true);
            individuals = Array.isArray(fallback?.Individual) ? fallback.Individual : [];
            gotResponse = gotResponse || Array.isArray(fallback?.Individual);
        }
        if (gotResponse) batch.forEach((id) => answered?.add(id));

        for (const individual of individuals) {
            const individualId = cellAsString(individual?.id);
            if (!individualId) continue;

            const username = firstNonBlank(
                cellAsString(individual?.userDetails?.username),
                cellAsString(individual?.username)
            );
            if (!username) continue;

            profiles.set(individualId, {
                username,
                displayName: firstNonBlank(displayNameFromIndividual(individual), username)
            });
        }
    }

    return profiles;
}

export function normalizeBulkRowsForAttendeeFlow(
    allRowsBySheetName: RowsBySheetName,
    profiles: Map<string, IndividualProfile>,
    localizationMap?: Record<string, string>
): {
    actionableRowsBySheetName: RowsBySheetName;
    resolvedIndividualIds: Record<string, string>;
} {
    const actionableRowsBySheetName = createEmptyRowsBySheetName();
    const resolvedIndividualIds: Record<string, string> = {};

    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        const rows = allRowsBySheetName.get(sheetName) || [];
        for (const row of rows) {
            delete row["#status#"];
            delete row["#errorDetails#"];

            const registerServiceCode = firstNonBlank(
                row?.[bulkRegisterColumnKeys.registerCode],
                row?.[attendanceColumnKeys.REGISTER_ID]
            );

            if (registerServiceCode) {
                row[bulkRegisterColumnKeys.registerCode] = registerServiceCode;
                row[attendanceColumnKeys.REGISTER_ID] = registerServiceCode;
            }

            const workerId = cellAsString(row?.[bulkAttendanceColumnKeys.workerId]);
            let username = cellAsString(row?.[attendanceColumnKeys.USERNAME]);
            let displayName = cellAsString(row?.[bulkAttendanceColumnKeys.userName]);
            const teamCode = sheetName === attendanceSheetNames.WORKER
                ? cellAsString(row?.[bulkAttendanceColumnKeys.teamCode])
                : "";

            if (workerId) {
                const profile = profiles.get(workerId);
                username = firstNonBlank(profile?.username, username, workerId);
                displayName = firstNonBlank(displayName, profile?.displayName, username);
                row[bulkAttendanceColumnKeys.workerId] = workerId;
                row[attendanceColumnKeys.USERNAME] = username;
                row[bulkAttendanceColumnKeys.userName] = displayName;
                // Cache only verified individual ids (i.e. ids that resolved to a profile).
                // Unverified workerIds can be non-individual identifiers and must not bypass
                // downstream lookup validation.
                if (username && profile) {
                    resolvedIndividualIds[username] = workerId;
                }
            }

            const hasUserLookupInput = Boolean(workerId || username);
            const hasDisplayNameInput = Boolean(displayName);
            const hasDateInput = hasCellValue(row?.[bulkAttendanceColumnKeys.enrollmentDate])
                || hasCellValue(row?.[bulkAttendanceColumnKeys.deenrollmentDate]);
            const hasActionInput = hasUserLookupInput || hasDisplayNameInput || hasDateInput || Boolean(teamCode);

            if (!hasActionInput) {
                row["#status#"] = sheetDataRowStatuses.SKIPPED;
                continue;
            }

            if (!registerServiceCode) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = localizedError(
                    "HCM_ATTENDANCE_ATTENDEE_REGISTER_NOT_FOUND",
                    localizationMap,
                    "Register code is required"
                );
                continue;
            }

            if (!hasUserLookupInput) {
                row["#status#"] = sheetDataRowStatuses.INVALID;
                row["#errorDetails#"] = localizedError(
                    "HCM_ATTENDANCE_ATTENDEE_USER_NOT_FOUND",
                    localizationMap,
                    "Worker ID or UserName is required"
                );
                continue;
            }

            actionableRowsBySheetName.get(sheetName)?.push(row);
        }
    }

    return { actionableRowsBySheetName, resolvedIndividualIds };
}

export function groupRowsByRegister(rowsBySheetName: RowsBySheetName): Map<string, RowsBySheetName> {
    const groupedRowsByRegister = new Map<string, RowsBySheetName>();

    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        for (const row of rowsBySheetName.get(sheetName) || []) {
            if (row?.["#status#"] === sheetDataRowStatuses.INVALID) continue;
            const registerServiceCode = cellAsString(row?.[attendanceColumnKeys.REGISTER_ID]);
            if (!registerServiceCode) continue;

            let groupedRows = groupedRowsByRegister.get(registerServiceCode);
            if (!groupedRows) {
                groupedRows = createEmptyRowsBySheetName();
                groupedRowsByRegister.set(registerServiceCode, groupedRows);
            }
            groupedRows.get(sheetName)?.push(row);
        }
    }

    return groupedRowsByRegister;
}

export function getLocalizedAttendanceSheetData(
    rowsBySheetName: RowsBySheetName,
    localizationMap: Record<string, string>
): Record<string, Record<string, any>[]> {
    const localizedSheetData: Record<string, Record<string, any>[]> = {};
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        const localizedName = getLocalizedName(sheetName, localizationMap);
        localizedSheetData[localizedName] = rowsBySheetName.get(sheetName) || [];
    }
    return localizedSheetData;
}

export function ensureRowsHaveStatus(rowsBySheetName: RowsBySheetName): void {
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        for (const row of rowsBySheetName.get(sheetName) || []) {
            if (!row["#status#"]) {
                row["#status#"] = sheetDataRowStatuses.SKIPPED;
            }
        }
    }
}

export function collectBulkSheetErrors(rowsBySheetName: RowsBySheetName): { sheetName: string; errorDetails: string }[] {
    const errors: { sheetName: string; errorDetails: string }[] = [];
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        for (const row of rowsBySheetName.get(sheetName) || []) {
            if (row["#status#"] !== sheetDataRowStatuses.INVALID) continue;
            const errorDetails = cellAsString(row["#errorDetails#"]);
            if (!errorDetails) continue;
            errors.push({ sheetName, errorDetails });
        }
    }
    return errors;
}

export function toBulkSheetMap(rowsBySheetName: RowsBySheetName): SheetMap {
    const sheetMap: SheetMap = {};
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        sheetMap[sheetName] = {
            data: rowsBySheetName.get(sheetName) || [],
            dynamicColumns: bulkRegisterDynamicColumns(),
        };
    }
    return sheetMap;
}

export function logBulkProjectionSummary(
    allRowsBySheetName: RowsBySheetName,
    actionableRowsBySheetName: RowsBySheetName
): void {
    const totalWorkerRows = allRowsBySheetName.get(attendanceSheetNames.WORKER)?.length || 0;
    const totalMarkerRows = allRowsBySheetName.get(attendanceSheetNames.MARKER)?.length || 0;
    const totalApproverRows = allRowsBySheetName.get(attendanceSheetNames.APPROVER)?.length || 0;
    const actionableWorkerRows = actionableRowsBySheetName.get(attendanceSheetNames.WORKER)?.length || 0;
    const actionableMarkerRows = actionableRowsBySheetName.get(attendanceSheetNames.MARKER)?.length || 0;
    const actionableApproverRows = actionableRowsBySheetName.get(attendanceSheetNames.APPROVER)?.length || 0;

    logger.info(
        `Bulk row normalization complete — workerRows=${totalWorkerRows} (actionable=${actionableWorkerRows}), `
        + `markerRows=${totalMarkerRows} (actionable=${actionableMarkerRows}), `
        + `approverRows=${totalApproverRows} (actionable=${actionableApproverRows})`
    );
}

export function hasActionableRows(rowsBySheetName: RowsBySheetName): boolean {
    for (const sheetName of ALL_ATTENDANCE_SHEETS) {
        if ((rowsBySheetName.get(sheetName) || []).length > 0) return true;
    }
    return false;
}

export function mergeResolvedIndividualIdObjects(
    existing: Record<string, any> | undefined,
    incoming: Record<string, string>
): Record<string, string> {
    const merged: Record<string, string> = {};
    if (existing && typeof existing === "object") {
        for (const [username, individualId] of Object.entries(existing)) {
            const normalizedUsername = cellAsString(username);
            const normalizedIndividualId = cellAsString(individualId);
            if (!normalizedUsername || !normalizedIndividualId) continue;
            merged[normalizedUsername] = normalizedIndividualId;
        }
    }
    for (const [username, individualId] of Object.entries(incoming)) {
        const normalizedUsername = cellAsString(username);
        const normalizedIndividualId = cellAsString(individualId);
        if (!normalizedUsername || !normalizedIndividualId) continue;
        merged[normalizedUsername] = normalizedIndividualId;
    }
    return merged;
}

const DASH_DATE_REGEX = /^(\d{2})-(\d{2})-(\d{4})$/;
const SLASH_DATE_REGEX = /^(\d{2})\/(\d{2})\/(\d{4})$/;
const ONE_DAY_MS = 24 * 60 * 60 * 1000;

function asRecord(value: unknown): Record<string, any> | null {
    if (typeof value !== "object" || value === null || Array.isArray(value)) return null;
    return value as Record<string, any>;
}

function formatEpochIfPresent(value: unknown): string {
    const epoch = parseDateValueToEpoch(value);
    return epoch === null ? "" : formatEpochAsSheetDate(epoch);
}

/** The download's campaign default dates; validation and processing must recognise the same values. */
export function resolveCampaignDefaultSheetDates(campaign: unknown): { start: string; end: string } {
    return { start: resolveCampaignStartDate(campaign), end: resolveCampaignEndDate(campaign) };
}

export function parseDateValueToEpoch(value: unknown): number | null {
    if (value === null || value === undefined || value === "") return null;

    const asNumber = Number(value);
    if (Number.isFinite(asNumber)) {
        return asNumber;
    }

    const raw = cellAsString(value);
    if (!raw) return null;

    const dashDate = DASH_DATE_REGEX.exec(raw);
    if (dashDate) {
        const day = Number(dashDate[1]);
        const month = Number(dashDate[2]);
        const year = Number(dashDate[3]);
        return Date.UTC(year, month - 1, day);
    }

    const slashDate = SLASH_DATE_REGEX.exec(raw);
    if (slashDate) {
        const day = Number(slashDate[1]);
        const month = Number(slashDate[2]);
        const year = Number(slashDate[3]);
        return Date.UTC(year, month - 1, day);
    }

    const parsedEpoch = Date.parse(raw);
    if (Number.isFinite(parsedEpoch)) {
        return parsedEpoch;
    }
    return null;
}

function resolveCampaignStartDate(campaign: any): string {
    const createdEpoch = parseDateValueToEpoch(
        firstNonBlank(
            cellAsString(campaign?.auditDetails?.createdTime),
            cellAsString(campaign?.createdTime)
        )
    );
    const createdDate = createdEpoch !== null ? formatEpochAsSheetDate(createdEpoch) : "";

    const cycleStartEpoch = resolveCampaignDateEpochFromCycles(campaign, "startDate", "min");
    if (cycleStartEpoch !== null) {
        const adjustedCycleStartEpoch = adjustCampaignStartEpochForDateBoundary(cycleStartEpoch, createdEpoch);
        return formatEpochAsSheetDate(adjustedCycleStartEpoch);
    }

    const fromAdditionalDetailsEpoch = parseDateValueToEpoch(asRecord(campaign?.additionalDetails)?.startDate);
    const fromAdditionalDetails = fromAdditionalDetailsEpoch !== null
        ? formatEpochAsSheetDate(fromAdditionalDetailsEpoch)
        : "";
    const fromTopLevelEpoch = parseDateValueToEpoch(campaign?.startDate);
    const fromTopLevel = fromTopLevelEpoch !== null ? formatEpochAsSheetDate(fromTopLevelEpoch) : "";

    if (fromTopLevel && createdDate && fromTopLevel === createdDate) {
        if (fromAdditionalDetails && fromAdditionalDetails !== createdDate) {
            return fromAdditionalDetails;
        }
        if (fromTopLevelEpoch !== null) {
            const adjustedTopLevelEpoch = adjustCampaignStartEpochForDateBoundary(
                fromTopLevelEpoch,
                createdEpoch
            );
            const adjustedTopLevelDate = formatEpochAsSheetDate(adjustedTopLevelEpoch);
            if (adjustedTopLevelDate && adjustedTopLevelDate !== createdDate) {
                return adjustedTopLevelDate;
            }
        }
        logger.warn(
            `Campaign startDate matches createdTime (${createdDate}); ignoring as enrollment prefill source for bulk template`
        );
        return "";
    }

    const selectedEpoch = fromTopLevelEpoch ?? fromAdditionalDetailsEpoch;
    if (selectedEpoch === null) return "";

    const adjustedSelectedEpoch = adjustCampaignStartEpochForDateBoundary(selectedEpoch, createdEpoch);
    return formatEpochAsSheetDate(adjustedSelectedEpoch);
}

function resolveCampaignEndDate(campaign: any): string {
    const fromCycles = resolveCampaignDateFromCycles(campaign, "endDate", "max");
    if (fromCycles) return fromCycles;
    return firstNonBlank(
        formatEpochIfPresent(campaign?.endDate),
        formatEpochIfPresent(asRecord(campaign?.additionalDetails)?.endDate)
    );
}

function resolveCampaignDateFromCycles(
    campaign: any,
    key: "startDate" | "endDate",
    selection: "min" | "max"
): string {
    const selectedEpoch = resolveCampaignDateEpochFromCycles(campaign, key, selection);
    if (selectedEpoch === null) return "";
    return formatEpochAsSheetDate(selectedEpoch);
}

function resolveCampaignDateEpochFromCycles(
    campaign: any,
    key: "startDate" | "endDate",
    selection: "min" | "max"
): number | null {
    const deliveryRules = Array.isArray(campaign?.deliveryRules) ? campaign.deliveryRules : [];
    const cycleEpochs: number[] = [];
    for (const rule of deliveryRules) {
        const cycles = Array.isArray(rule?.cycles) ? rule.cycles : [];
        for (const cycle of cycles) {
            const epoch = parseDateValueToEpoch(cycle?.[key]);
            if (epoch !== null) cycleEpochs.push(epoch);
        }
    }
    if (!cycleEpochs.length) return null;
    return selection === "min"
        ? Math.min(...cycleEpochs)
        : Math.max(...cycleEpochs);
}

function adjustCampaignStartEpochForDateBoundary(startEpoch: number, createdEpoch: number | null): number {
    if (createdEpoch === null) return startEpoch;

    const startDate = formatEpochAsSheetDate(startEpoch);
    const createdDate = formatEpochAsSheetDate(createdEpoch);
    if (!startDate || !createdDate || startDate !== createdDate) return startEpoch;
    if (startEpoch <= createdEpoch) return startEpoch;
    if ((startEpoch - createdEpoch) > ONE_DAY_MS) return startEpoch;

    const adjustedStartEpoch = startEpoch + ONE_DAY_MS;
    logger.info(
        "ENROLL-DEBUG adjusted campaign start epoch by +1 day to preserve date-only boundary "
        + `(startEpoch=${startEpoch}, createdEpoch=${createdEpoch})`
    );
    return adjustedStartEpoch;
}
