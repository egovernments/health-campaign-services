/**
 * TDD tests for collectAttendeeOperation and collectStaffOperation
 * in attendanceRegisterAttendee-processClass.ts
 *
 * Tests the status assignment logic — specifically that existing attendees/staff
 * get CREATED status (with final data) instead of EXISTING.
 */

// ── Mocks (must be before imports) ──────────────────────────────────────────

const mockServerTimezone = { value: "Asia/Kolkata" };

jest.mock('../config', () => ({
    default: {
        host: { healthIndividualHost: "http://individual/", attendanceHost: "http://attendance/" },
        paths: {
            healthIndividualSearch: "health-individual/v1/_search",
            attendanceRegisterSearch: "register/_search",
            attendanceAttendeeCreate: "attendee/_create",
            attendanceAttendeeDelete: "attendee/_delete",
            attendanceAttendeeUpdateTag: "attendee/_updateTag",
            attendanceStaffCreate: "staff/_create",
            attendanceStaffDelete: "staff/_delete",
        },
        user: { individualSearchBatchSize: 50 },
        kafka: { KAFKA_SAVE_SHEET_DATA_TOPIC: 'save-sheet-data', KAFKA_UPDATE_SHEET_DATA_TOPIC: 'update-sheet-data' },
        hrms: { hrmsParallelSearchLimit: 5 },
        attendanceRegister: { serviceCodeParallelSearchLimit: 5, batchSize: 50, attendeePersistBatchSize: 100 },
        get appTimezone() { return mockServerTimezone.value; },
    },
    __esModule: true,
}));

jest.mock('../utils/logger', () => ({
    logger: {
        info: jest.fn(),
        debug: jest.fn(),
        error: jest.fn(),
        warn: jest.fn(),
    },
}));

jest.mock('../utils/campaignUtils', () => ({
    getLocalizedName: jest.fn((key: string) => key),
}));

jest.mock('../utils/sheetManageUtils', () => ({
    validateResourceDetailsBeforeProcess: jest.fn(),
}));

jest.mock('../utils/request', () => ({
    httpRequest: jest.fn(),
}));

jest.mock('../utils/genericUtils', () => ({
    getRelatedDataWithCampaign: jest.fn().mockResolvedValue([]),
    throwError: jest.fn(),
}));

jest.mock('../kafka/Producer', () => ({
    produceModifiedMessages: jest.fn().mockResolvedValue(undefined),
}));

jest.mock('../service/campaignManageService', () => ({
    searchProjectTypeCampaignService: jest.fn(),
}));

jest.mock('../utils/cryptUtils', () => ({
    decrypt: jest.fn((v: string) => v),
    encrypt: jest.fn((v: string) => v),
}));

jest.mock('../utils/workerRegistryUtils', () => ({
    searchWorkersByIds: jest.fn(),
}));

import { sheetDataRowStatuses } from "../config/constants";
import { TemplateClass } from "../processFlowClasses/attendanceRegisterAttendee-processClass";
import { CampaignDataRow } from "../config/models/campaignDataRow";
import { CampaignNumber, TenantId } from "../config/models/brandedTypes";
import { produceModifiedMessages } from "../kafka/Producer";
import { httpRequest } from "../utils/request";
import { searchProjectTypeCampaignService } from "../service/campaignManageService";
import { getRelatedDataWithCampaign } from "../utils/genericUtils";
import { searchWorkersByIds } from "../utils/workerRegistryUtils";

const ENROLLMENT_EPOCH = 1700000000000;   // 2023-11-14
const DEENROLLMENT_EPOCH = 1700100000000; // ~2023-11-15
const OLD_ENROLLMENT_EPOCH = 1690000000000; // 2023-07-22

// registerData with no boundaries — ensures clamping has no effect
const REGISTER_DATA = {
    register: { startDate: null, endDate: null },
    attendeesMap: new Map(),
    staffMap: new Map(),
};

// registerData whose endDate is 0 — de-enrollment clamps to 0 and is treated as absent
const REGISTER_DATA_ZERO_END = {
    register: { startDate: null, endDate: 0 },
    attendeesMap: new Map(),
    staffMap: new Map(),
};

// ─── Helpers ────────────────────────────────────────────────────────────────

function makeRow(overrides: Record<string, any> = {}): any {
    return {
        UserName: "user1",
        HCM_ATTENDANCE_REGISTER_ID: "REG-001",
        HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: null,
        HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: null,
        HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "",
        ...overrides,
    };
}

function callCollectAttendeeOperation(
    existing: any,
    enrollmentDateEpoch: number | null,
    deEnrollmentDateEpoch: number | null,
    teamCode: string,
    row: any,
    registerData: any = REGISTER_DATA,
    allowEnrollmentDateChangeForExisting: boolean = true
): { attendeesToCreate: any[]; attendeesToDelete: any[]; attendeesToUpdateTag: any[] } {
    const attendeesToCreate: any[] = [];
    const attendeesToDelete: any[] = [];
    const attendeesToUpdateTag: any[] = [];
    (TemplateClass as any).collectAttendeeOperation(
        existing,
        enrollmentDateEpoch,
        deEnrollmentDateEpoch,
        teamCode,
        "tenant1",
        "register-uuid-1",
        "individual-1",
        row,
        attendeesToCreate,
        attendeesToDelete,
        attendeesToUpdateTag,
        {},
        registerData,
        allowEnrollmentDateChangeForExisting
    );
    return { attendeesToCreate, attendeesToDelete, attendeesToUpdateTag };
}

function callCollectStaffOperation(
    existing: any,
    enrollmentDateEpoch: number | null,
    deEnrollmentDateEpoch: number | null,
    staffType: string,
    row: any,
    registerData: any = REGISTER_DATA,
    allowEnrollmentDateChangeForExisting: boolean = true
): { staffToCreate: any[]; staffToDelete: any[] } {
    const staffToCreate: any[] = [];
    const staffToDelete: any[] = [];
    (TemplateClass as any).collectStaffOperation(
        existing,
        enrollmentDateEpoch,
        deEnrollmentDateEpoch,
        "tenant1",
        "register-uuid-1",
        "individual-1",
        staffType,
        row,
        staffToCreate,
        staffToDelete,
        {},
        registerData,
        allowEnrollmentDateChangeForExisting
    );
    return { staffToCreate, staffToDelete };
}

describe("bulk campaign-date placeholder normalization", () => {
    beforeEach(() => {
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
    });

    describe("attendee process user fallback resolution", () => {
        beforeEach(() => {
            (httpRequest as jest.Mock).mockReset();
        });

        test("resolves unresolved UserName from workerId candidate when individual exists", async () => {
            (httpRequest as jest.Mock).mockResolvedValue({
                Individual: [{ id: "ind-marker-1" }],
            });

            const usernameToRows = new Map<string, Array<{ row: any; sheetName: string }>>([
                ["ind-marker-1", [{ row: { HCM_ADMIN_CONSOLE_USER_WORKER_ID: "ind-marker-1" }, sheetName: "HCM_REGISTER_MARKER_SHEET" }]],
            ]);
            const usernameToIndividualId = new Map<string, string>();

            await (TemplateClass as any).resolveMissingIndividualIdsFromRowCandidates(
                usernameToRows,
                usernameToIndividualId,
                "bednet",
                { apiId: "hcm" }
            );

            expect(usernameToIndividualId.get("ind-marker-1")).toBe("ind-marker-1");
        });

        test("resolves unresolved UserName via campaign user workerId map", async () => {
            (getRelatedDataWithCampaign as jest.Mock).mockResolvedValue([
                {
                    uniqueIdAfterProcess: "uuid-1",
                    data: {
                        HCM_ADMIN_CONSOLE_USER_WORKER_ID: "BA-DC-0821-2026-10-177593",
                        UserName: "Abuja-Dem-Dis-11",
                    },
                },
            ]);
            const usernameToRows = new Map<string, Array<{ row: any; sheetName: string }>>([
                ["Abuja-Dem-Dis-11", [{ row: { HCM_ADMIN_CONSOLE_USER_WORKER_ID: "BA-DC-0821-2026-10-177593" }, sheetName: "HCM_REGISTER_WORKER_SHEET" }]],
            ]);
            const usernameToIndividualId = new Map<string, string>();

            await (TemplateClass as any).resolveIndividualIdsFromCampaignUsers(
                usernameToRows,
                usernameToIndividualId,
                "CMP-1",
                "bednet"
            );

            expect(usernameToIndividualId.get("Abuja-Dem-Dis-11")).toBe("uuid-1");
        });

        test("resolves unresolved UserName via worker registry workerId map", async () => {
            (searchWorkersByIds as jest.Mock).mockResolvedValue([
                { id: "BA-DC-0821-2026-10-177593", individualIds: ["ind-11"] },
            ]);

            const usernameToRows = new Map<string, Array<{ row: any; sheetName: string }>>([
                ["Abuja-Dem-Dis-11", [{ row: { HCM_ADMIN_CONSOLE_USER_WORKER_ID: "BA-DC-0821-2026-10-177593" }, sheetName: "HCM_REGISTER_WORKER_SHEET" }]],
            ]);
            const usernameToIndividualId = new Map<string, string>();

            await (TemplateClass as any).resolveIndividualIdsFromWorkerRegistry(
                usernameToRows,
                usernameToIndividualId,
                "bednet",
                { apiId: "hcm" }
            );

            expect(usernameToIndividualId.get("Abuja-Dem-Dis-11")).toBe("ind-11");
        });
    });

    test("treats campaign start/end prefill as no-op for existing rows in bulk flow", () => {
        const enrollmentDateEpoch = (TemplateClass as any).parseDate("01/04/2026");
        const deEnrollmentDateEpoch = (TemplateClass as any).parseDateEndOfDay("10/04/2026");
        const normalized = (TemplateClass as any).normalizeBulkPrefilledDatesForExisting(
            true,
            { id: "att-1" },
            enrollmentDateEpoch,
            deEnrollmentDateEpoch,
            Date.UTC(2026, 3, 1, 0, 0, 0, 0),
            Date.UTC(2026, 3, 10, 0, 0, 0, 0)
        );

        expect(normalized).toEqual({
            enrollmentDateEpoch: null,
            deEnrollmentDateEpoch: null
        });
    });

    test("keeps campaign prefill dates for new rows in bulk flow", () => {
        const enrollmentDateEpoch = (TemplateClass as any).parseDate("01/04/2026");
        const deEnrollmentDateEpoch = (TemplateClass as any).parseDateEndOfDay("10/04/2026");
        const normalized = (TemplateClass as any).normalizeBulkPrefilledDatesForExisting(
            true,
            null,
            enrollmentDateEpoch,
            deEnrollmentDateEpoch,
            Date.UTC(2026, 3, 1, 0, 0, 0, 0),
            Date.UTC(2026, 3, 10, 0, 0, 0, 0)
        );

        expect(normalized.enrollmentDateEpoch).toBe(enrollmentDateEpoch);
        expect(normalized.deEnrollmentDateEpoch).toBe(deEnrollmentDateEpoch);
    });

    test("treats the existing record's own dates as unchanged even outside the campaign defaults", () => {
        const enrollmentDateEpoch = (TemplateClass as any).parseDate("03/04/2026");
        const deEnrollmentDateEpoch = (TemplateClass as any).parseDateEndOfDay("20/04/2026");
        const normalized = (TemplateClass as any).normalizeBulkPrefilledDatesForExisting(
            true,
            { id: "att-1", enrollmentDate: (TemplateClass as any).parseDate("03/04/2026"), denrollmentDate: (TemplateClass as any).parseDate("20/04/2026") },
            enrollmentDateEpoch,
            deEnrollmentDateEpoch,
            Date.UTC(2026, 2, 1, 0, 0, 0, 0),
            Date.UTC(2026, 3, 30, 0, 0, 0, 0)
        );

        expect(normalized).toEqual({ enrollmentDateEpoch: null, deEnrollmentDateEpoch: null });
    });

    test("applies a campaign-end de-enrollment when prefill is off, so campaign dates are not passed", () => {
        const deEnrollmentDateEpoch = (TemplateClass as any).parseDateEndOfDay("10/04/2026");
        const normalized = (TemplateClass as any).normalizeBulkPrefilledDatesForExisting(
            true,
            { id: "att-1", enrollmentDate: (TemplateClass as any).parseDate("03/04/2026"), denrollmentDate: null },
            null,
            deEnrollmentDateEpoch,
            null,
            null
        );

        expect(normalized.deEnrollmentDateEpoch).toBe(deEnrollmentDateEpoch);
    });

    test("keeps non-default edited dates for existing rows in bulk flow", () => {
        const enrollmentDateEpoch = (TemplateClass as any).parseDate("05/04/2026");
        const deEnrollmentDateEpoch = (TemplateClass as any).parseDateEndOfDay("09/04/2026");
        const normalized = (TemplateClass as any).normalizeBulkPrefilledDatesForExisting(
            true,
            { id: "att-1" },
            enrollmentDateEpoch,
            deEnrollmentDateEpoch,
            Date.UTC(2026, 3, 1, 0, 0, 0, 0),
            Date.UTC(2026, 3, 10, 0, 0, 0, 0)
        );

        expect(normalized.enrollmentDateEpoch).toBe(enrollmentDateEpoch);
        expect(normalized.deEnrollmentDateEpoch).toBe(deEnrollmentDateEpoch);
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// A. collectAttendeeOperation
// ═══════════════════════════════════════════════════════════════════════════

describe("collectAttendeeOperation", () => {

    // ── New attendees (existing = null) ──────────────────────────────────

    test("A1: New attendee with both dates → pushed to create list", () => {
        const row = makeRow();
        const { attendeesToCreate } = callCollectAttendeeOperation(
            null, ENROLLMENT_EPOCH, DEENROLLMENT_EPOCH, "T1", row
        );
        expect(attendeesToCreate).toHaveLength(1);
        expect(attendeesToCreate[0].payload).toMatchObject({
            registerId: "register-uuid-1",
            individualId: "individual-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            tag: "T1",
            tenantId: "tenant1",
        });
        expect(row["#status#"]).toBeUndefined();
    });

    test("A2: New attendee with enrollment only → pushed to create list", () => {
        const row = makeRow();
        const { attendeesToCreate } = callCollectAttendeeOperation(
            null, ENROLLMENT_EPOCH, null, "T1", row
        );
        expect(attendeesToCreate).toHaveLength(1);
        expect(attendeesToCreate[0].payload.enrollmentDate).toBe(ENROLLMENT_EPOCH);
        expect(attendeesToCreate[0].payload.denrollmentDate).toBeUndefined();
        expect(attendeesToCreate[0].payload.tag).toBe("T1");
    });

    test("A3: New attendee with de-enrollment only → enrollment date is required, row marked INVALID", () => {
        const row = makeRow();
        const { attendeesToCreate } = callCollectAttendeeOperation(
            null, null, DEENROLLMENT_EPOCH, "", row
        );
        expect(attendeesToCreate).toHaveLength(0);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.INVALID);
    });

    test("A4: New attendee with no dates → SKIPPED", () => {
        const row = makeRow();
        callCollectAttendeeOperation(null, null, null, "", row);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.SKIPPED);
    });

    // ── Existing de-enrolled attendees ───────────────────────────────────

    test("A5: Existing de-enrolled, row has no dates → CREATED with existing data populated", () => {
        const row = makeRow();
        const existing = {
            id: "att-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            tag: "T1",
        };
        const { attendeesToCreate, attendeesToDelete } = callCollectAttendeeOperation(
            existing, null, null, "", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        // Dates are formatted as dd/MM/yyyy strings in the configured timezone
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBe("string");
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("string");
        expect(row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"]).toBe("T1");
        expect(attendeesToCreate).toHaveLength(0);
        expect(attendeesToDelete).toHaveLength(0);
    });

    test("A6: Existing de-enrolled, row has dates, different tag → tag update queued", () => {
        const row = makeRow({
            HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "14-11-2023",
            HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "15-11-2023",
            HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "T1",
        });
        const existing = {
            id: "att-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            tag: "T2",
        };
        const { attendeesToCreate, attendeesToDelete, attendeesToUpdateTag } = callCollectAttendeeOperation(
            existing, ENROLLMENT_EPOCH, DEENROLLMENT_EPOCH, "T1", row
        );
        // Tag update is queued; row status is set by caller after API call
        expect(attendeesToCreate).toHaveLength(0);
        expect(attendeesToDelete).toHaveLength(0);
        expect(attendeesToUpdateTag).toHaveLength(1);
        expect(attendeesToUpdateTag[0].payload.tag).toBe("T1");
    });

    // ── Existing active attendees, no changes ────────────────────────────

    test("A7: Existing active, no changes → CREATED (row data already matches)", () => {
        const row = makeRow({
            HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: ENROLLMENT_EPOCH,
            HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "T1",
        });
        const existing = {
            id: "att-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            tag: "T1",
        };
        const { attendeesToCreate, attendeesToDelete, attendeesToUpdateTag } = callCollectAttendeeOperation(
            existing, ENROLLMENT_EPOCH, null, "T1", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(attendeesToCreate).toHaveLength(0);
        expect(attendeesToDelete).toHaveLength(0);
        expect(attendeesToUpdateTag).toHaveLength(0);
    });

    // ── Existing active attendees — enrollment date can be edited ────────

    test("A8: Existing active, enrollment changed → CREATED", () => {
        const row = makeRow();
        const existing = { id: "att-1", enrollmentDate: OLD_ENROLLMENT_EPOCH };
        const { attendeesToCreate, attendeesToDelete, attendeesToUpdateTag } = callCollectAttendeeOperation(
            existing, ENROLLMENT_EPOCH, null, "", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(attendeesToCreate).toHaveLength(0);
        expect(attendeesToDelete).toHaveLength(0);
        expect(attendeesToUpdateTag).toHaveLength(0);
    });

    test("A9: Existing active, de-enrollment added → pushed to delete list", () => {
        const row = makeRow();
        const existing = { id: "att-1", enrollmentDate: ENROLLMENT_EPOCH };
        const { attendeesToDelete } = callCollectAttendeeOperation(
            existing, null, DEENROLLMENT_EPOCH, "", row
        );
        expect(attendeesToDelete).toHaveLength(1);
        expect(attendeesToDelete[0].payload.denrollmentDate).toBe(DEENROLLMENT_EPOCH);
    });

    test("A10: Existing active, team code changed → pushed to updateTag list", () => {
        const row = makeRow();
        const existing = { id: "att-1", enrollmentDate: ENROLLMENT_EPOCH, tag: "T1" };
        const { attendeesToUpdateTag } = callCollectAttendeeOperation(
            existing, ENROLLMENT_EPOCH, null, "T2", row
        );
        expect(attendeesToUpdateTag).toHaveLength(1);
        expect(attendeesToUpdateTag[0].payload.tag).toBe("T2");
    });

    test("A11: Existing active, enrollment + de-enrollment + tag changed → de-enrollment/tag operations queued", () => {
        const row = makeRow();
        const existing = { id: "att-1", enrollmentDate: OLD_ENROLLMENT_EPOCH, tag: "T1" };
        const { attendeesToCreate, attendeesToDelete, attendeesToUpdateTag } = callCollectAttendeeOperation(
            existing, ENROLLMENT_EPOCH, DEENROLLMENT_EPOCH, "T2", row
        );
        expect(row["#status#"]).toBeUndefined();
        expect(attendeesToCreate).toHaveLength(0);
        expect(attendeesToDelete).toHaveLength(1);
        expect(attendeesToUpdateTag).toHaveLength(1);
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// B. collectStaffOperation
// ═══════════════════════════════════════════════════════════════════════════

describe("collectStaffOperation", () => {

    // ── New staff ────────────────────────────────────────────────────────

    test("B1: New staff with both dates → pushed to create list", () => {
        const row = makeRow();
        const { staffToCreate } = callCollectStaffOperation(
            null, ENROLLMENT_EPOCH, DEENROLLMENT_EPOCH, "OWNER", row
        );
        expect(staffToCreate).toHaveLength(1);
        expect(staffToCreate[0].payload).toMatchObject({
            registerId: "register-uuid-1",
            userId: "individual-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            staffType: "OWNER",
            tenantId: "tenant1",
            denrollmentDate: DEENROLLMENT_EPOCH,
        });
    });

    test("B2: New staff with enrollment only → pushed to create list", () => {
        const row = makeRow();
        const { staffToCreate } = callCollectStaffOperation(
            null, ENROLLMENT_EPOCH, null, "APPROVER", row
        );
        expect(staffToCreate).toHaveLength(1);
        expect(staffToCreate[0].payload.staffType).toBe("APPROVER");
        expect(staffToCreate[0].payload.denrollmentDate).toBeUndefined();
    });

    test("B3: New staff with no dates → SKIPPED", () => {
        const row = makeRow();
        callCollectStaffOperation(null, null, null, "OWNER", row);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.SKIPPED);
    });

    // ── Existing de-enrolled staff ───────────────────────────────────────

    test("B4: Existing de-enrolled staff, row has no dates → CREATED with existing data", () => {
        const row = makeRow();
        const existing = {
            id: "staff-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            staffType: "OWNER",
        };
        const { staffToCreate, staffToDelete } = callCollectStaffOperation(
            existing, null, null, "OWNER", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        // Dates are formatted as dd/MM/yyyy strings in the configured timezone
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBe("string");
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("string");
        expect(staffToCreate).toHaveLength(0);
        expect(staffToDelete).toHaveLength(0);
    });

    test("B5: Existing de-enrolled staff, row has dates → CREATED with existing data overwritten", () => {
        const row = makeRow({
            HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "14-11-2023",
            HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "15-11-2023",
        });
        const existing = {
            id: "staff-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            staffType: "OWNER",
        };
        const { staffToCreate, staffToDelete } = callCollectStaffOperation(
            existing, ENROLLMENT_EPOCH, DEENROLLMENT_EPOCH, "OWNER", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBe("string");
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("string");
        expect(staffToCreate).toHaveLength(0);
        expect(staffToDelete).toHaveLength(0);
    });

    // ── Existing active staff, no changes ────────────────────────────────

    test("B6: Existing active staff, no changes → CREATED", () => {
        const row = makeRow();
        const existing = {
            id: "staff-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            staffType: "OWNER",
        };
        const { staffToCreate, staffToDelete } = callCollectStaffOperation(
            existing, ENROLLMENT_EPOCH, null, "OWNER", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(staffToCreate).toHaveLength(0);
        expect(staffToDelete).toHaveLength(0);
    });

    // ── Existing active staff — enrollment date can be edited ────────────

    test("B7: Existing active staff, enrollment changed → CREATED", () => {
        const row = makeRow();
        const existing = { id: "staff-1", enrollmentDate: OLD_ENROLLMENT_EPOCH, staffType: "OWNER" };
        const { staffToCreate, staffToDelete } = callCollectStaffOperation(
            existing, ENROLLMENT_EPOCH, null, "OWNER", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(staffToCreate).toHaveLength(0);
        expect(staffToDelete).toHaveLength(0);
    });

    test("B8: Existing active staff, de-enrollment added → pushed to delete list", () => {
        const row = makeRow();
        const existing = { id: "staff-1", enrollmentDate: ENROLLMENT_EPOCH, staffType: "OWNER" };
        const { staffToDelete } = callCollectStaffOperation(
            existing, null, DEENROLLMENT_EPOCH, "OWNER", row
        );
        expect(staffToDelete).toHaveLength(1);
        expect(staffToDelete[0].payload).toMatchObject({
            registerId: "register-uuid-1",
            userId: "individual-1",
            tenantId: "tenant1",
            denrollmentDate: DEENROLLMENT_EPOCH,
        });
    });

    test("B9: Existing active staff, staffType changed → CREATED (staffType not tracked for active staff)", () => {
        const row = makeRow();
        const existing = { id: "staff-1", enrollmentDate: ENROLLMENT_EPOCH, staffType: "OWNER" };
        const { staffToCreate, staffToDelete } = callCollectStaffOperation(
            existing, ENROLLMENT_EPOCH, null, "APPROVER", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(staffToCreate).toHaveLength(0);
        expect(staffToDelete).toHaveLength(0);
    });

    test("B10: Existing de-enrolled staff, missing staffType on existing → CREATED with data", () => {
        const row = makeRow();
        const existing = {
            id: "staff-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            // staffType intentionally missing
        };
        const { staffToCreate, staffToDelete } = callCollectStaffOperation(
            existing, null, null, "OWNER", row
        );
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBe("string");
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("string");
        expect(staffToCreate).toHaveLength(0);
        expect(staffToDelete).toHaveLength(0);
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// C. Edge cases — data integrity
// ═══════════════════════════════════════════════════════════════════════════

describe("Edge cases — data integrity", () => {

    test("C1: Existing attendee de-enrolled, tag is empty string → team code column not populated", () => {
        const row = makeRow();
        const existing = {
            id: "att-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            tag: "",
        };
        callCollectAttendeeOperation(existing, null, null, "", row);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"]).toBe(""); // unchanged from makeRow default
    });

    test("C2: Existing attendee de-enrolled, tag is undefined → team code column not populated", () => {
        const row = makeRow();
        const existing = {
            id: "att-1",
            enrollmentDate: ENROLLMENT_EPOCH,
            denrollmentDate: DEENROLLMENT_EPOCH,
            // tag intentionally undefined
        };
        callCollectAttendeeOperation(existing, null, null, "", row);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(row["HCM_ATTENDANCE_ATTENDEE_TEAM_CODE"]).toBe(""); // unchanged
    });

    test("C3: Existing attendee de-enrolled, enrollmentDate is epoch 0 → date formatted as string", () => {
        const row = makeRow();
        const existing = {
            id: "att-1",
            enrollmentDate: 0,
            denrollmentDate: DEENROLLMENT_EPOCH,
            tag: "T1",
        };
        callCollectAttendeeOperation(existing, null, null, "", row);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        // epoch 0 (1970-01-01) is valid and should be formatted as a date string
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBe("string");
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("string");
    });

    test("C4: Existing staff de-enrolled, enrollmentDate missing but denrollmentDate exists → only deenrollment populated", () => {
        const row = makeRow();
        const existing = {
            id: "staff-1",
            // enrollmentDate intentionally missing
            denrollmentDate: DEENROLLMENT_EPOCH,
            staffType: "OWNER",
        };
        callCollectStaffOperation(existing, null, null, "OWNER", row);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
        expect(row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBeNull(); // unchanged from makeRow
        expect(typeof row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("string");
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// CZ. Zero-clamp de-enrollment → treated as absent (register endDate = 0)
// ═══════════════════════════════════════════════════════════════════════════

describe("Zero-clamp de-enrollment is skipped", () => {

    test("CZ1: New attendee E+D, register endDate 0 → create has no denrollmentDate, no delete", () => {
        const row = makeRow();
        const { attendeesToCreate, attendeesToDelete } = callCollectAttendeeOperation(
            null, ENROLLMENT_EPOCH, DEENROLLMENT_EPOCH, "T1", row, REGISTER_DATA_ZERO_END
        );
        expect(attendeesToCreate).toHaveLength(1);
        expect(attendeesToCreate[0].payload.enrollmentDate).toBe(ENROLLMENT_EPOCH);
        expect(attendeesToCreate[0].payload.denrollmentDate).toBeUndefined();
        expect(attendeesToDelete).toHaveLength(0);
    });

    test("CZ2: New staff E+D, register endDate 0 → create has no denrollmentDate", () => {
        const row = makeRow();
        const { staffToCreate, staffToDelete } = callCollectStaffOperation(
            null, ENROLLMENT_EPOCH, DEENROLLMENT_EPOCH, "OWNER", row, REGISTER_DATA_ZERO_END
        );
        expect(staffToCreate).toHaveLength(1);
        expect(staffToCreate[0].payload.enrollmentDate).toBe(ENROLLMENT_EPOCH);
        expect(staffToCreate[0].payload.denrollmentDate).toBeUndefined();
        expect(staffToDelete).toHaveLength(0);
    });

    test("CZ3: Existing active staff, D clamps to 0 → no de-enroll, row CREATED", () => {
        const row = makeRow();
        const existing = { id: "staff-1", enrollmentDate: ENROLLMENT_EPOCH, staffType: "OWNER" };
        const { staffToDelete } = callCollectStaffOperation(
            existing, null, DEENROLLMENT_EPOCH, "OWNER", row, REGISTER_DATA_ZERO_END
        );
        expect(staffToDelete).toHaveLength(0);
        expect(row["#status#"]).toBe(sheetDataRowStatuses.CREATED);
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// D. parseDate — unit tests for each input type
// ═══════════════════════════════════════════════════════════════════════════

describe("parseDate", () => {
    function parseDate(value: any): number | null {
        return (TemplateClass as any).parseDate(value);
    }
    function epochToDatePartsInTz(epochMs: number): { year: number; month: number; day: number } {
        return (TemplateClass as any).epochToDatePartsInTz(epochMs);
    }

    beforeEach(() => {
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
    });

    test("D1: Date object → non-null epoch for April 5", () => {
        const result = parseDate(new Date(2026, 3, 5));
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("D2: ISO string → epoch for April 5", () => {
        const result = parseDate("2026-04-05T00:00:00.000Z");
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("D3: Excel serial 46117 (April 5, 2026) → correct epoch", () => {
        const result = parseDate(46117);
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("D4: dd/MM/yyyy string → correct epoch", () => {
        const result = parseDate("05/04/2026");
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("D5: large epoch ms → returned as-is", () => {
        expect(parseDate(1775347200000)).toBe(1775347200000);
    });

    test("D6: invalid string → null", () => {
        expect(parseDate("not-a-date")).toBeNull();
    });

    test("D7: NaN Date → null", () => {
        expect(parseDate(new Date("invalid"))).toBeNull();
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// E. parseDateEndOfDay — end-of-day variant
// ═══════════════════════════════════════════════════════════════════════════

describe("parseDateEndOfDay", () => {
    function parseDateEndOfDay(value: any): number | null {
        return (TemplateClass as any).parseDateEndOfDay(value);
    }
    function epochToDatePartsInTz(epochMs: number): { year: number; month: number; day: number } {
        return (TemplateClass as any).epochToDatePartsInTz(epochMs);
    }
    function parseDate(value: any): number | null {
        return (TemplateClass as any).parseDate(value);
    }

    beforeEach(() => {
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
    });

    test("E1: Date object → end-of-day epoch (later than midnight)", () => {
        const midnight = parseDate(new Date(2026, 3, 5))!;
        const endOfDay = parseDateEndOfDay(new Date(2026, 3, 5))!;
        expect(endOfDay).toBeGreaterThan(midnight);
        const parts = epochToDatePartsInTz(endOfDay);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("E2: Excel serial 46117 → end-of-day for April 5", () => {
        const midnight = parseDate(46117)!;
        const endOfDay = parseDateEndOfDay(46117)!;
        expect(endOfDay).toBeGreaterThan(midnight);
        const parts = epochToDatePartsInTz(endOfDay);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("E3: ISO string → end-of-day for April 5", () => {
        const midnight = parseDate("2026-04-05T00:00:00.000Z")!;
        const endOfDay = parseDateEndOfDay("2026-04-05T00:00:00.000Z")!;
        expect(endOfDay).toBeGreaterThan(midnight);
    });

    test("E4: large epoch ms → returned as-is", () => {
        expect(parseDateEndOfDay(1775347200000)).toBe(1775347200000);
    });

    test("E5: invalid string → null", () => {
        expect(parseDateEndOfDay("not-a-date")).toBeNull();
    });
});

// ─── Processed-file output ───────────────────────────────────────────────────

describe("persisting the de-enrolment date for a recreated register", () => {
    const WORKER_SHEET = "HCM_REGISTER_WORKER_SHEET";
    const CURRENT_UUID = "reg-new";
    const OLD_DATE = 1786579200000;

    const persistInternals = TemplateClass as unknown as {
        persistAttendeesToCampaignData: (
            sheetRows: Map<string, Record<string, unknown>[]>,
            existingDataMap: Map<string, CampaignDataRow>,
            campaignNumber: CampaignNumber,
            tenantId: TenantId,
            usernameToIndividualId: Map<string, string>,
            registerDataMap: Map<string, { register?: { id?: unknown } }>
        ) => Promise<void>;
    };

    const storedRow = (uniqueIdAfterProcess: string): CampaignDataRow => ({
        campaignNumber: "CMP-1",
        type: "attendanceRegisterAttendee",
        data: { UserName: "USR-1", _sheetName: WORKER_SHEET },
        uniqueIdentifier: "REG-001_USR-1_worker",
        status: "completed",
        uniqueIdAfterProcess,
        isDeleted: false,
        denrollmentDate: OLD_DATE,
    });

    const persistWithStoredStamp = async (storedStamp: string) => {
        const uniqueIdentifier = "REG-001_USR-1_worker";
        await persistInternals.persistAttendeesToCampaignData(
            new Map([[WORKER_SHEET, [{
                UserName: "USR-1",
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                "#status#": sheetDataRowStatuses.CREATED,
            }]]]),
            new Map([[uniqueIdentifier, storedRow(storedStamp)]]),
            "CMP-1" as CampaignNumber,
            "dev" as TenantId,
            new Map([["USR-1", "ind-1"]]),
            new Map([["REG-001", { register: { id: CURRENT_UUID } }]])
        );
        const pushed = jest.mocked(produceModifiedMessages).mock.calls.at(-1)?.[0] as {
            datas?: Array<{ data?: Record<string, unknown> }>;
        };
        return pushed?.datas?.[0]?.data ?? {};
    };

    afterEach(() => jest.clearAllMocks());

    it("clears a date stamped by the register that used this serviceCode before", async () => {
        const data = await persistWithStoredStamp("reg-old_ind-1_worker");

        expect(data._denrollmentDate).toBeNull();
    });

    it("keeps the date when the stored row belongs to this register and individual", async () => {
        const data = await persistWithStoredStamp(`${CURRENT_UUID}_ind-1_worker`);

        expect(data._denrollmentDate).toBe(OLD_DATE);
    });

    it("clears a date stamped for a different individual under the same register", async () => {
        const data = await persistWithStoredStamp(`${CURRENT_UUID}_ind-other_worker`);

        expect(data._denrollmentDate).toBeNull();
    });

    it("keeps the date when the row was never stamped, so a blank cell cannot clear it", async () => {
        const data = await persistWithStoredStamp("");

        expect(data._denrollmentDate).toBe(OLD_DATE);
    });
});

describe("toOutputRow", () => {
    const DEENROLLMENT_COLUMN = "HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE";
    // 12-08-2026 20:00 UTC, which is already 13-08 in Asia/Kolkata: the same epoch has to read as a
    // different calendar day per zone, or the zone assertion below would prove nothing.
    const SYNCED_DEENROL_EPOCH = Date.UTC(2026, 7, 12, 20, 0);

    const toOutputRow = (storedRow: unknown) => (TemplateClass as any).toOutputRow(storedRow);

    beforeEach(() => {
        // The formatter is memoised on the class, so the zone under test applies only once it is cleared
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "UTC";
    });

    it("strips the internal persistence fields", () => {
        const row = toOutputRow({
            data: { UserName: "USR-1", _registerServiceCode: "REG-001", _sheetName: "HCM_REGISTER_WORKER_SHEET" },
        });

        expect(row).toEqual({ UserName: "USR-1" });
    });

    it("keeps the synced date out of the sheet as a raw field, showing it in its own column", () => {
        const row = toOutputRow({
            data: { UserName: "USR-1", _sheetName: "HCM_REGISTER_WORKER_SHEET", _denrollmentDate: SYNCED_DEENROL_EPOCH },
            denrollmentDate: SYNCED_DEENROL_EPOCH,
        });

        expect(row._denrollmentDate).toBeUndefined();
        expect(row[DEENROLLMENT_COLUMN]).toBe("12/08/2026");
    });

    it("shows the synced de-enrolment date", () => {
        const row = toOutputRow({
            data: { UserName: "USR-1", _registerServiceCode: "REG-001", _sheetName: "HCM_REGISTER_WORKER_SHEET" },
            denrollmentDate: SYNCED_DEENROL_EPOCH,
        });

        expect(row[DEENROLLMENT_COLUMN]).toBe("12/08/2026");
    });

    it("overwrites a stale sheet value with the synced date", () => {
        const row = toOutputRow({
            data: { UserName: "USR-1", [DEENROLLMENT_COLUMN]: "01/01/2026" },
            denrollmentDate: SYNCED_DEENROL_EPOCH,
        });

        expect(row[DEENROLLMENT_COLUMN]).toBe("12/08/2026");
    });

    it("leaves the stored value alone when nothing has been synced", () => {
        const row = toOutputRow({
            data: { UserName: "USR-1", [DEENROLLMENT_COLUMN]: "20/08/2026" },
            denrollmentDate: null,
        });

        expect(row[DEENROLLMENT_COLUMN]).toBe("20/08/2026");
    });

    it("formats the synced date in the configured app timezone, not the pod's", () => {
        mockServerTimezone.value = "Asia/Kolkata";
        (TemplateClass as any).tzFormatter = null;

        const row = toOutputRow({ data: { UserName: "USR-1" }, denrollmentDate: SYNCED_DEENROL_EPOCH });

        // 20:00 UTC on the 12th is 01:30 on the 13th in Kolkata
        expect(row[DEENROLLMENT_COLUMN]).toBe("13/08/2026");
    });
});

describe("resolveUsernamesToIndividualIds", () => {
    const resolver = TemplateClass as unknown as {
        resolveUsernamesToIndividualIds: (
            resourceDetails: Record<string, unknown>,
            usernameToRows: Map<string, Array<{ row: Record<string, unknown>; sheetName: string }>>,
            campaignNumber: string,
            tenantId: string,
            requestInfo: Record<string, unknown>
        ) => Promise<Map<string, string>>;
    };
    let hrmsCodes: string[] = [];
    const profileOwners: Record<string, string> = { "ind-1": "usr-1", "ind-2": "usr-2" };

    const rowsFor =(...userNames: string[]) => new Map(userNames.map((userName) => [
        userName,
        [{ row: { UserName: userName }, sheetName: "HCM_REGISTER_WORKER_SHEET" }],
    ]));

    const details = (cache: Record<string, string>) => ({ additionalDetails: { resolvedIndividualIds: cache } });

    beforeEach(() => {
        hrmsCodes = [];
        jest.mocked(httpRequest).mockImplementation(async (_url: unknown, body: any, params: any) => {
            if (params?.codes) {
                hrmsCodes.push(params.codes);
                return { Employees: [{ code: params.codes, user: { uuid: `hrms-${params.codes}` } }] };
            }
            if (body?.Individual?.id) {
                return {
                    Individual: body.Individual.id
                        .filter((id: string) => profileOwners[id])
                        .map((id: string) => ({ id, userDetails: { username: profileOwners[id] } })),
                };
            }
            return {};
        });
        jest.mocked(getRelatedDataWithCampaign).mockResolvedValue([]);
        jest.mocked(searchWorkersByIds).mockResolvedValue([] as any);
    });

    afterEach(() => jest.clearAllMocks());

    it("uses cached ids and skips HRMS when every username is cached", async () => {
        const result = await resolver.resolveUsernamesToIndividualIds(
            details({ "usr-1": "ind-1", "usr-2": "ind-2" }), rowsFor("usr-1", "usr-2"), "CMP-1", "dev.a", {}
        );

        expect(hrmsCodes).toEqual([]);
        expect(Object.fromEntries(result)).toEqual({ "usr-1": "ind-1", "usr-2": "ind-2" });
    });

    it("calls HRMS only for usernames missing from the cache", async () => {
        const result = await resolver.resolveUsernamesToIndividualIds(
            details({ "usr-1": "ind-1" }), rowsFor("usr-1", "usr-2"), "CMP-1", "dev.a", {}
        );

        expect(hrmsCodes).toEqual(["usr-2"]);
        expect(result.get("usr-2")).toBe("hrms-usr-2");
    });

    it("skips the campaign user load when nothing is unresolved", async () => {
        await resolver.resolveUsernamesToIndividualIds(details({ "usr-1": "ind-1" }), rowsFor("usr-1"), "CMP-1", "dev.a", {});

        expect(getRelatedDataWithCampaign).not.toHaveBeenCalled();
        expect(searchWorkersByIds).not.toHaveBeenCalled();
    });

    it("drops a cached id that belongs to another user and resolves through HRMS", async () => {
        const result = await resolver.resolveUsernamesToIndividualIds(
            details({ "usr-1": "ind-2" }), rowsFor("usr-1"), "CMP-1", "dev.a", {}
        );

        expect(hrmsCodes).toEqual(["usr-1"]);
        expect(result.get("usr-1")).toBe("hrms-usr-1");
    });

    it("drops a cached id with no individual profile", async () => {
        const result = await resolver.resolveUsernamesToIndividualIds(
            details({ "usr-1": "ghost-id" }), rowsFor("usr-1"), "CMP-1", "dev.a", {}
        );

        expect(hrmsCodes).toEqual(["usr-1"]);
        expect(result.get("usr-1")).toBe("hrms-usr-1");
    });

    it("ignores cache entries for usernames not in the rows", async () => {
        const result = await resolver.resolveUsernamesToIndividualIds(
            details({ "other": "ind-other" }), rowsFor("usr-1"), "CMP-1", "dev.a", {}
        );

        expect(result.has("other")).toBe(false);
        expect(hrmsCodes).toEqual(["usr-1"]);
    });
});

describe("TemplateClass.process unchanged bulk re-upload", () => {
    const campaignStart = Date.UTC(2026, 3, 1);
    const campaignEnd = Date.UTC(2026, 3, 10);

    const run = async (opts: { deEnrollment: string; prefill: boolean; cycleEnd?: number }) => {
        jest.mocked(searchProjectTypeCampaignService).mockResolvedValue({
            CampaignDetails: [{
                campaignNumber: "CMP-1",
                startDate: campaignStart,
                endDate: campaignEnd,
                deliveryRules: opts.cycleEnd ? [{ cycles: [{ startDate: campaignStart, endDate: opts.cycleEnd }] }] : [],
            }],
        });
        jest.mocked(httpRequest).mockImplementation(async (url: any, body: any, params: any) => {
            if (body?.MdmsCriteria) return { mdms: [{ data: { prefillUnmappedRows: opts.prefill } }] };
            if (body?.Individual?.id) return { Individual: [{ id: "ind-1", userDetails: { username: "usr-1" } }] };
            if (params?.serviceCode) {
                return {
                    attendanceRegister: [{
                        id: "reg-uuid-1",
                        serviceCode: params.serviceCode,
                        startDate: campaignStart,
                        endDate: Date.UTC(2026, 3, 30),
                        attendees: [{ id: "att-1", individualId: "ind-1", tag: "TEAM-1", enrollmentDate: Date.UTC(2026, 3, 5), denrollmentDate: null }],
                        staff: [],
                    }],
                };
            }
            return {};
        });
        const resourceDetails = {
            tenantId: "bednet",
            campaignId: "cmp-id-1",
            type: "attendanceRegisterUserBulkMapping",
            requestInfo: {},
            additionalDetails: { skipPreValidation: true, resolvedIndividualIds: { "usr-1": "ind-1" } },
        };
        const sheets = {
            HCM_REGISTER_WORKER_SHEET: [{
                "!row#number!": 3,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-1",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "05/04/2026",
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: opts.deEnrollment,
                HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-1",
            }],
            HCM_REGISTER_MARKER_SHEET: [],
            HCM_REGISTER_APPROVER_SHEET: [],
        };
        const running = TemplateClass.process(resourceDetails, sheets, {}, {});
        await jest.runAllTimersAsync();
        await running;
        return jest.mocked(httpRequest).mock.calls.filter(([url]) => String(url).endsWith("attendee/_delete"));
    };

    beforeEach(() => {
        jest.clearAllMocks();
        jest.useFakeTimers();
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
    });

    afterEach(() => jest.useRealTimers());

    it("does not de-enroll an active attendee whose row shows the cycle end the download prefilled", async () => {
        const deletes = await run({ deEnrollment: "08/04/2026", prefill: true, cycleEnd: Date.UTC(2026, 3, 8) });

        expect(deletes).toHaveLength(0);
    });

    it("does not de-enroll an active attendee whose row shows the prefilled campaign end", async () => {
        const deletes = await run({ deEnrollment: "10/04/2026", prefill: true });

        expect(deletes).toHaveLength(0);
    });

    it("de-enrolls on the campaign end date when prefill is off, because the date was typed", async () => {
        const deletes = await run({ deEnrollment: "10/04/2026", prefill: false });

        expect(deletes).toHaveLength(1);
    });
});
