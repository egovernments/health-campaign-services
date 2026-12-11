/**
 * Tests for parseDate, date range validation, and midnightEpochInTz
 * in attendanceRegisterAttendeeValidation-processClass.ts
 */

// ── Mocks (must be before imports) ──────────────────────────────────────────

const mockServerTimezone = { value: "Asia/Kolkata" };

jest.mock('../config', () => ({
    default: {
        host: { healthIndividualHost: "http://individual/" },
        paths: { healthIndividualSearch: "health-individual/v1/_search" },
        user: { individualSearchBatchSize: 50 },
        kafka: {},
        hrms: { hrmsParallelSearchLimit: 5 },
        attendanceRegister: { attendeeSearchPageSize: 100, staffSearchPageSize: 100 },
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

import { TemplateClass } from "../processFlowClasses/attendanceRegisterAttendeeValidation-processClass";
import { httpRequest } from "../utils/request";
import { searchProjectTypeCampaignService } from "../service/campaignManageService";
import { getRelatedDataWithCampaign } from "../utils/genericUtils";
import { searchWorkersByIds } from "../utils/workerRegistryUtils";

// ─── Helpers ────────────────────────────────────────────────────────────────

function parseDate(value: any): number | null {
    return (TemplateClass as any).parseDate(value);
}

function midnightEpochInTz(year: number, month: number, day: number): number {
    return (TemplateClass as any).midnightEpochInTz(year, month, day);
}

function epochToDatePartsInTz(epochMs: number): { year: number; month: number; day: number } {
    return (TemplateClass as any).epochToDatePartsInTz(epochMs);
}

function compareDateParts(
    a: { year: number; month: number; day: number },
    b: { year: number; month: number; day: number }
): number {
    return (TemplateClass as any).compareDateParts(a, b);
}

function isInRange(parsedEpoch: number, startEpoch: number, endEpoch: number): boolean {
    const parsedParts = epochToDatePartsInTz(parsedEpoch);
    const startParts = epochToDatePartsInTz(startEpoch);
    const endParts = epochToDatePartsInTz(endEpoch);
    return compareDateParts(parsedParts, startParts) >= 0
        && compareDateParts(parsedParts, endParts) <= 0;
}

describe("attendee validation user fallback resolution", () => {
    beforeEach(() => {
        (httpRequest as jest.Mock).mockReset();
    });

    test("resolves unresolved UserName via workerId when individual id exists", async () => {
        (httpRequest as jest.Mock).mockResolvedValue({
            Individual: [{ id: "ind-marker-1" }],
        });

        const rows = [
            {
                row: {
                    UserName: "ind-marker-1",
                    HCM_ADMIN_CONSOLE_USER_WORKER_ID: "ind-marker-1",
                },
                sheetName: "HCM_REGISTER_MARKER_SHEET",
            },
        ];
        const usernameToIndividualId = new Map<string, string>();

        await (TemplateClass as any).resolveMissingIndividualIdsFromRowCandidates(
            rows,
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
        const rows = [
            {
                row: {
                    UserName: "Abuja-Dem-Dis-11",
                    HCM_ADMIN_CONSOLE_USER_WORKER_ID: "BA-DC-0821-2026-10-177593",
                },
                sheetName: "HCM_REGISTER_WORKER_SHEET",
            },
        ];
        const usernameToIndividualId = new Map<string, string>();

        await (TemplateClass as any).resolveIndividualIdsFromCampaignUsers(
            {},
            rows,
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

        const rows = [
            {
                row: {
                    UserName: "Abuja-Dem-Dis-11",
                    HCM_ADMIN_CONSOLE_USER_WORKER_ID: "BA-DC-0821-2026-10-177593",
                },
                sheetName: "HCM_REGISTER_WORKER_SHEET",
            },
        ];
        const usernameToIndividualId = new Map<string, string>();

        await (TemplateClass as any).resolveIndividualIdsFromWorkerRegistry(
            rows,
            usernameToIndividualId,
            "bednet",
            { apiId: "hcm" }
        );

        expect(usernameToIndividualId.get("Abuja-Dem-Dis-11")).toBe("ind-11");
    });
});

// Excel serial for a given UTC date
function excelSerial(year: number, month: number, day: number): number {
    const EXCEL_EPOCH_MS = Date.UTC(1899, 11, 30);
    return Math.round((Date.UTC(year, month, day) - EXCEL_EPOCH_MS) / 86_400_000);
}

// ═══════════════════════════════════════════════════════════════════════════
// A. parseDate — unit tests for each input type
// ═══════════════════════════════════════════════════════════════════════════

describe("parseDate", () => {
    beforeEach(() => {
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
    });

    test("A1: Date object → non-null epoch for April 5", () => {
        const result = parseDate(new Date(2026, 3, 5));
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("A2: ISO string (UTC midnight) → epoch for April 5 in IST", () => {
        const result = parseDate("2026-04-05T00:00:00.000Z");
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("A3: ISO string (midnight IST = 18:30 UTC prev day) → April 5 in IST", () => {
        // 2026-04-04T18:30:00Z = 2026-04-05T00:00:00 IST
        const result = parseDate("2026-04-04T18:30:00.000Z");
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("A4: Excel serial 46117 (April 5, 2026) → correct epoch", () => {
        const serial = excelSerial(2026, 3, 5);
        expect(serial).toBe(46117);
        const result = parseDate(serial);
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("A5: dd-MM-yyyy string → correct epoch", () => {
        const result = parseDate("05-04-2026");
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("A6: dd/MM/yyyy string → correct epoch", () => {
        const result = parseDate("05/04/2026");
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 2026, month: 4, day: 5 });
    });

    test("A7: invalid string → null", () => {
        expect(parseDate("not-a-date")).toBeNull();
    });

    test("A8: large epoch ms → returned as-is", () => {
        const epoch = 1775347200000;
        expect(parseDate(epoch)).toBe(epoch);
    });

    test("A9: NaN Date → null", () => {
        expect(parseDate(new Date("invalid"))).toBeNull();
    });

    test("A10: Excel serial 1 (Dec 31, 1899) → non-null", () => {
        // Excel serial 1 = Dec 30 1899 + 1 day = Dec 31 1899
        // (Excel's 1900 leap year bug means serial 1 is actually Dec 31, 1899 in UTC)
        const result = parseDate(1);
        expect(result).not.toBeNull();
        const parts = epochToDatePartsInTz(result!);
        expect(parts).toEqual({ year: 1899, month: 12, day: 31 });
    });

    test("A11: invalid dd-MM-yyyy (Feb 31) → null", () => {
        expect(parseDate("31-02-2026")).toBeNull();
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// B. Date range validation — integration tests with real register epochs
// ═══════════════════════════════════════════════════════════════════════════

describe("date range validation", () => {
    // Register: April 1 00:00:00 IST → April 16 23:59:59 IST
    const registerStartDate = 1774981800000;
    const registerEndDate = 1776364199000;

    beforeEach(() => {
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
    });

    test("B1: April 5 as Excel serial → IN RANGE (bug fix verification)", () => {
        const serial = excelSerial(2026, 3, 5); // 46117
        const parsed = parseDate(serial)!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(true);
    });

    test("B2: April 5 as ISO string → IN RANGE", () => {
        const parsed = parseDate("2026-04-05T00:00:00.000Z")!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(true);
    });

    test("B3: April 5 as dd/MM/yyyy → IN RANGE", () => {
        const parsed = parseDate("05/04/2026")!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(true);
    });

    test("B4: April 5 as Date object → IN RANGE", () => {
        const parsed = parseDate(new Date(2026, 3, 5))!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(true);
    });

    test("B5: April 1 (start boundary) → IN RANGE", () => {
        const parsed = parseDate("01/04/2026")!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(true);
    });

    test("B6: April 16 (end boundary) → IN RANGE", () => {
        const parsed = parseDate("16/04/2026")!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(true);
    });

    test("B7: April 17 (day after end) → OUT OF RANGE", () => {
        const parsed = parseDate("17/04/2026")!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(false);
    });

    test("B8: March 30 (before start) → OUT OF RANGE", () => {
        const parsed = parseDate("30/03/2026")!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(false);
    });

    test("B9: March 31 in UTC TZ (register startDate = March 31 in UTC) → IN RANGE", () => {
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "UTC";
        // In UTC, register startDate epoch maps to March 31 18:30 → March 31
        const parsed = parseDate("31/03/2026")!;
        expect(isInRange(parsed, registerStartDate, registerEndDate)).toBe(true);
    });
});

// ═══════════════════════════════════════════════════════════════════════════
// C. midnightEpochInTz — verify correct midnight calculation
// ═══════════════════════════════════════════════════════════════════════════

describe("midnightEpochInTz", () => {
    beforeEach(() => {
        (TemplateClass as any).tzFormatter = null;
    });

    test("C1: UTC → midnight UTC (same as Date.UTC)", () => {
        mockServerTimezone.value = "UTC";
        const result = midnightEpochInTz(2026, 3, 5);
        expect(result).toBe(Date.UTC(2026, 3, 5));
    });

    test("C2: IST (UTC+5:30) → midnight IST = April 4 18:30 UTC", () => {
        mockServerTimezone.value = "Asia/Kolkata";
        const result = midnightEpochInTz(2026, 3, 5);
        expect(result).toBe(Date.UTC(2026, 3, 4, 18, 30));
    });

    test("C3: WAT (UTC+1) → midnight WAT = April 4 23:00 UTC", () => {
        mockServerTimezone.value = "Africa/Lagos";
        const result = midnightEpochInTz(2026, 3, 5);
        expect(result).toBe(Date.UTC(2026, 3, 4, 23, 0));
    });
});

// Fix #5 (PR #2018): username dedup must be O(n) via a Set (no O(n^2) includes) and preserve order.
describe("collectUniqueUsernames", () => {
    function collect(rows: Array<Record<string, any>>): string[] {
        const allRows = rows.map(row => ({ row }));
        return (TemplateClass as any).collectUniqueUsernames(allRows);
    }

    it("dedupes while preserving first-seen order", () => {
        const result = collect([
            { UserName: "alice" },
            { UserName: "bob" },
            { UserName: "alice" },
            { UserName: "carol" },
            { UserName: "bob" },
        ]);
        expect(result).toEqual(["alice", "bob", "carol"]);
    });

    it("ignores empty, null and undefined usernames", () => {
        const result = collect([
            { UserName: "alice" },
            { UserName: "" },
            { UserName: null },
            { UserName: undefined },
            {},
            { UserName: "bob" },
        ]);
        expect(result).toEqual(["alice", "bob"]);
    });

    it("trims values so padded duplicates collapse", () => {
        const result = collect([{ UserName: "  alice  " }, { UserName: "alice" }]);
        expect(result).toEqual(["alice"]);
    });

    it("returns an empty array for no rows", () => {
        expect(collect([])).toEqual([]);
    });

    it("handles 50k UNIQUE usernames correctly and stays O(n), not O(n^2)", () => {
        // All-distinct is the O(n^2) worst case: the dedup list grows to n, so the old
        // `usernames.includes(x)` scan would do ~n^2/2 comparisons (~2s for 50k here),
        // while the Set-based version stays ~tens of ms. We assert BOTH correctness (all
        // 50k kept) and a generous elapsed-time bound — a jest timeout alone can't catch a
        // synchronous slow loop, so we measure directly.
        const rows = Array.from({ length: 50_000 }, (_, i) => ({ UserName: `u${i}` }));
        const start = Date.now();
        const result = collect(rows);
        const elapsedMs = Date.now() - start;
        expect(result).toHaveLength(50_000);
        expect(elapsedMs).toBeLessThan(1500); // huge headroom for O(n); trips on a true O(n^2) regression
    });
});

describe("TemplateClass.process date range validation", () => {
    const campaignStartDate = Date.UTC(2026, 3, 1, 0, 0, 0, 0); // 01-04-2026
    const campaignEndDate = Date.UTC(2026, 3, 10, 0, 0, 0, 0); // 10-04-2026
    const registerStartDate = Date.UTC(2026, 3, 1, 0, 0, 0, 0); // 01-04-2026
    const registerEndDate = Date.UTC(2026, 3, 30, 0, 0, 0, 0); // 30-04-2026

    const baseResourceDetails = {
        tenantId: "bednet",
        campaignId: "cmp-id-1",
        requestInfo: { apiId: "hcm" },
        additionalDetails: {},
    };

    const emptyOtherSheets = {
        HCM_REGISTER_MARKER_SHEET: [],
        HCM_REGISTER_APPROVER_SHEET: [],
    };

    const mockHttpForValidationFlow = (
        registerOverrides?: Partial<{ startDate: number; endDate: number }>,
        enrollments?: { attendees?: any[]; staff?: any[] }
    ) => {
        const registerPayload = {
            id: "register-uuid-1",
            campaignNumber: "CMP-1",
            startDate: registerStartDate,
            endDate: registerEndDate,
            ...registerOverrides,
        };
        const attendeeEntries = enrollments?.attendees || [];
        const staffEntries = enrollments?.staff || [];

        jest.mocked(httpRequest).mockImplementation(async (_url: any, body: any, params: any) => {
            if (body?.MdmsCriteria) {
                return { mdms: [{ data: { multiRegisterAllowedRoles: [] } }] };
            }
            if (params?.serviceCode) {
                return { attendanceRegister: [registerPayload] };
            }
            if (params?.codes) {
                return {
                    Employees: [
                        {
                            code: params.codes,
                            user: { uuid: `ind-${params.codes}`, roles: [{ code: "ASHA" }] },
                        },
                    ],
                };
            }
            if (body?.attendees) {
                return { attendees: attendeeEntries };
            }
            if (body?.staff) {
                const requestedTypes = Array.isArray(body?.staff?.staffTypes)
                    ? new Set(body.staff.staffTypes)
                    : null;
                return {
                    staff: requestedTypes
                        ? staffEntries.filter((entry: any) => requestedTypes.has(entry?.staffType))
                        : staffEntries
                };
            }
            return {};
        });
    };

    beforeEach(() => {
        jest.clearAllMocks();
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
        jest.mocked(searchProjectTypeCampaignService).mockResolvedValue({
            CampaignDetails: [{
                campaignNumber: "CMP-1",
                startDate: campaignStartDate,
                endDate: campaignEndDate,
            }],
        });
        mockHttpForValidationFlow();
    });

    test("marks enrollment date outside campaign dates as INVALID", async () => {
        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [{
                "!row#number!": 3,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-1",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "20/04/2026",
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
                HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-1",
            }],
            ...emptyOtherSheets,
        };

        const result = await TemplateClass.process(
            { ...baseResourceDetails, additionalDetails: {} },
            wholeSheetData,
            {},
            {}
        );

        const processedRow = result.HCM_REGISTER_WORKER_SHEET.data[0];
        expect(processedRow["#status#"]).toBe("INVALID");
        expect(processedRow["#errorDetails#"]).toContain("HCM_ATTENDANCE_ATTENDEE_DATE_OUT_OF_RANGE");
    });

    test("marks de-enrollment date outside campaign dates as INVALID", async () => {
        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [{
                "!row#number!": 4,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-2",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "05/04/2026",
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "12/04/2026",
                HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-2",
            }],
            ...emptyOtherSheets,
        };

        const result = await TemplateClass.process(
            { ...baseResourceDetails, additionalDetails: {} },
            wholeSheetData,
            {},
            {}
        );

        const processedRow = result.HCM_REGISTER_WORKER_SHEET.data[0];
        expect(processedRow["#status#"]).toBe("INVALID");
        expect(processedRow["#errorDetails#"]).toContain("HCM_ATTENDANCE_ATTENDEE_DATE_OUT_OF_RANGE");
    });

    test("keeps register-level range validation in addition to campaign range", async () => {
        mockHttpForValidationFlow({
            endDate: Date.UTC(2026, 3, 8, 0, 0, 0, 0), // register ends before campaign
        });

        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [{
                "!row#number!": 5,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-3",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "09/04/2026", // within campaign, outside register
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
                HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-3",
            }],
            ...emptyOtherSheets,
        };

        const result = await TemplateClass.process(
            { ...baseResourceDetails, additionalDetails: {} },
            wholeSheetData,
            {},
            {}
        );

        const processedRow = result.HCM_REGISTER_WORKER_SHEET.data[0];
        expect(processedRow["#status#"]).toBe("INVALID");
        expect(processedRow["#errorDetails#"]).toContain("HCM_ATTENDANCE_ATTENDEE_DATE_OUT_OF_RANGE");
    });

    test("treats campaign prefilled dates as placeholders for existing rows in bulk flow", async () => {
        mockHttpForValidationFlow(
            undefined,
            {
                attendees: [{
                    individualId: "ind-usr-4",
                    registerId: "register-uuid-1",
                    enrollmentDate: Date.UTC(2026, 3, 5, 0, 0, 0, 0),
                    denrollmentDate: null
                }]
            }
        );

        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [{
                "!row#number!": 6,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-4",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "01/04/2026", // campaign start prefill
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "10/04/2026", // campaign end prefill
                HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-4",
            }],
            ...emptyOtherSheets,
        };

        const result = await TemplateClass.process(
            {
                ...baseResourceDetails,
                type: "attendanceRegisterUserBulkMappingValidation",
                additionalDetails: {}
            },
            wholeSheetData,
            {},
            {}
        );

        const processedRow = result.HCM_REGISTER_WORKER_SHEET.data[0];
        expect(processedRow["#status#"]).toBeUndefined();
        expect(processedRow["#errorDetails#"]).toBeUndefined();
    });

    test("allows enrollment date edits for existing rows in bulk mapping flow", async () => {
        mockHttpForValidationFlow(
            undefined,
            {
                attendees: [{
                    individualId: "ind-usr-4b",
                    registerId: "register-uuid-1",
                    enrollmentDate: Date.UTC(2026, 3, 5, 0, 0, 0, 0),
                    denrollmentDate: null
                }]
            }
        );

        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [{
                "!row#number!": 6,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-4b",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "06/04/2026",
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
                HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-4",
            }],
            ...emptyOtherSheets,
        };

        const result = await TemplateClass.process(
            {
                ...baseResourceDetails,
                type: "attendanceRegisterUserBulkMappingValidation",
                additionalDetails: {}
            },
            wholeSheetData,
            {},
            {}
        );

        const processedRow = result.HCM_REGISTER_WORKER_SHEET.data[0];
        expect(processedRow["#status#"]).toBeUndefined();
        expect(processedRow["#errorDetails#"]).toBeUndefined();
    });

    test("allows enrollment date edits for non-bulk attendee flow", async () => {
        mockHttpForValidationFlow(
            undefined,
            {
                attendees: [{
                    individualId: "ind-usr-5",
                    registerId: "register-uuid-1",
                    enrollmentDate: Date.UTC(2026, 3, 5, 0, 0, 0, 0),
                    denrollmentDate: null
                }]
            }
        );

        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [{
                "!row#number!": 7,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-5",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "01/04/2026",
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "10/04/2026",
                HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-5",
            }],
            ...emptyOtherSheets,
        };

        const result = await TemplateClass.process(
            {
                ...baseResourceDetails,
                type: "attendanceRegisterAttendeeValidation",
                additionalDetails: {}
            },
            wholeSheetData,
            {},
            {}
        );

        const processedRow = result.HCM_REGISTER_WORKER_SHEET.data[0];
        expect(processedRow["#status#"]).toBeUndefined();
        expect(processedRow["#errorDetails#"]).toBeUndefined();
    });
});

describe("TemplateClass.process cross-register scope", () => {
    const campaignStartDate = Date.UTC(2026, 3, 1);
    const campaignEndDate = Date.UTC(2026, 3, 10);
    let attendeeSearchBodies: any[] = [];

    const mockHttp = (attendees: any[], staff: any[]) => {
        jest.mocked(httpRequest).mockImplementation(async (_url: any, body: any, params: any) => {
            if (body?.MdmsCriteria) return { mdms: [{ data: { multiRegisterAllowedRoles: [] } }] };
            if (params?.serviceCode) {
                return { attendanceRegister: [{ id: "register-uuid-1", campaignNumber: "CMP-1", startDate: campaignStartDate, endDate: Date.UTC(2026, 3, 30) }] };
            }
            if (params?.codes) {
                return { Employees: [{ code: params.codes, user: { uuid: `ind-${params.codes}`, roles: [{ code: "ASHA" }] } }] };
            }
            if (body?.attendees) {
                attendeeSearchBodies.push(body.attendees);
                return { attendees };
            }
            if (body?.staff) {
                const types = new Set(body.staff.staffTypes || []);
                return { staff: staff.filter((entry: any) => types.has(entry.staffType)) };
            }
            return {};
        });
    };

    const workerRow = (userName: string) => ({
        "!row#number!": 3,
        HCM_ATTENDANCE_REGISTER_ID: "REG-001",
        UserName: userName,
        HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "05/04/2026",
        HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
        HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-1",
    });

    const approverRow = (userName: string) => ({
        "!row#number!": 4,
        HCM_ATTENDANCE_REGISTER_ID: "REG-001",
        UserName: userName,
        HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "05/04/2026",
        HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
    });

    beforeEach(() => {
        jest.clearAllMocks();
        attendeeSearchBodies = [];
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
        jest.mocked(searchProjectTypeCampaignService).mockResolvedValue({
            CampaignDetails: [{ campaignNumber: "CMP-1", startDate: campaignStartDate, endDate: campaignEndDate }],
        });
    });

    test("searches enrollments only for the register's own users, not the whole file cache", async () => {
        mockHttp([], []);
        const fileWideCache: Record<string, string> = {};
        for (let i = 0; i < 1000; i++) fileWideCache[`other-${i}`] = `ind-other-${i}`;
        const resourceDetails: any = {
            tenantId: "bednet",
            campaignId: "cmp-id-1",
            requestInfo: { apiId: "hcm" },
            additionalDetails: { resolvedIndividualIds: fileWideCache },
        };

        await TemplateClass.process(
            resourceDetails,
            { HCM_REGISTER_WORKER_SHEET: [workerRow("usr-1")], HCM_REGISTER_MARKER_SHEET: [], HCM_REGISTER_APPROVER_SHEET: [] },
            {},
            {}
        );

        expect(attendeeSearchBodies).toHaveLength(1);
        expect(attendeeSearchBodies[0].individualIds).toEqual(["ind-usr-1"]);
    });

    test("keeps other registers' cache entries when writing the cache back", async () => {
        mockHttp([], []);
        const resourceDetails: any = {
            tenantId: "bednet",
            campaignId: "cmp-id-1",
            requestInfo: { apiId: "hcm" },
            additionalDetails: { resolvedIndividualIds: { "other-1": "ind-other-1" } },
        };

        await TemplateClass.process(
            resourceDetails,
            { HCM_REGISTER_WORKER_SHEET: [workerRow("usr-1")], HCM_REGISTER_MARKER_SHEET: [], HCM_REGISTER_APPROVER_SHEET: [] },
            {},
            {}
        );

        expect(resourceDetails.additionalDetails.resolvedIndividualIds).toEqual({
            "other-1": "ind-other-1",
            "usr-1": "ind-usr-1",
        });
    });

    test("blocks an approver who is active in another register when MDMS allows no roles", async () => {
        mockHttp([], [{ userId: "ind-usr-a", staffType: "APPROVER", registerId: "other-register", denrollmentDate: null }]);

        const result = await TemplateClass.process(
            { tenantId: "bednet", campaignId: "cmp-id-1", requestInfo: { apiId: "hcm" }, additionalDetails: {} },
            { HCM_REGISTER_WORKER_SHEET: [], HCM_REGISTER_MARKER_SHEET: [], HCM_REGISTER_APPROVER_SHEET: [approverRow("usr-a")] },
            {},
            {}
        );

        expect(result.HCM_REGISTER_APPROVER_SHEET.data[0]["#errorDetails#"]).toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });

    test("blocks a marker who is active as a marker in another register", async () => {
        mockHttp([], [{ userId: "ind-usr-m", staffType: "OWNER", registerId: "other-register", denrollmentDate: null }]);

        const result = await TemplateClass.process(
            { tenantId: "bednet", campaignId: "cmp-id-1", requestInfo: { apiId: "hcm" }, additionalDetails: {} },
            { HCM_REGISTER_WORKER_SHEET: [], HCM_REGISTER_MARKER_SHEET: [approverRow("usr-m")], HCM_REGISTER_APPROVER_SHEET: [] },
            {},
            {}
        );

        expect(result.HCM_REGISTER_MARKER_SHEET.data[0]["#errorDetails#"]).toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });

    test("does not block a marker who is active elsewhere only as an approver", async () => {
        mockHttp([], [{ userId: "ind-usr-m", staffType: "APPROVER", registerId: "other-register", denrollmentDate: null }]);

        const result = await TemplateClass.process(
            { tenantId: "bednet", campaignId: "cmp-id-1", requestInfo: { apiId: "hcm" }, additionalDetails: {} },
            { HCM_REGISTER_WORKER_SHEET: [], HCM_REGISTER_MARKER_SHEET: [approverRow("usr-m")], HCM_REGISTER_APPROVER_SHEET: [] },
            {},
            {}
        );

        expect(result.HCM_REGISTER_MARKER_SHEET.data[0]["#errorDetails#"] || "").not.toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });

    test("still blocks a worker who is active in another register", async () => {
        mockHttp([{ individualId: "ind-usr-w", registerId: "other-register", denrollmentDate: null }], []);

        const result = await TemplateClass.process(
            { tenantId: "bednet", campaignId: "cmp-id-1", requestInfo: { apiId: "hcm" }, additionalDetails: {} },
            { HCM_REGISTER_WORKER_SHEET: [workerRow("usr-w")], HCM_REGISTER_MARKER_SHEET: [], HCM_REGISTER_APPROVER_SHEET: [] },
            {},
            {}
        );

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });
});

describe("TemplateClass.process campaign user lookup and re-upload", () => {
    const campaignStartDate = Date.UTC(2026, 3, 1);
    const campaignEndDate = Date.UTC(2026, 3, 10);
    const missingInHrms = new Set(["missing-1"]);

    const mockHttp = (attendees: any[] = [], prefillUnmappedRows?: boolean) => {
        jest.mocked(httpRequest).mockImplementation(async (_url: any, body: any, params: any) => {
            if (body?.MdmsCriteria?.schemaCode === "HCM-ADMIN-CONSOLE.attendanceBulkMappingConfig") return { mdms: [{ data: { prefillUnmappedRows } }] };
            if (body?.MdmsCriteria) return { mdms: [{ data: { multiRegisterAllowedRoles: [] } }] };
            if (params?.serviceCode) {
                return { attendanceRegister: [{ id: "register-uuid-1", campaignNumber: "CMP-1", startDate: campaignStartDate, endDate: Date.UTC(2026, 3, 30) }] };
            }
            if (params?.codes) {
                if (missingInHrms.has(params.codes)) return { Employees: [] };
                return { Employees: [{ code: params.codes, user: { uuid: `ind-${params.codes}`, roles: [{ code: "ASHA" }] } }] };
            }
            if (body?.attendees) return { attendees };
            if (body?.staff) return { staff: [] };
            return {};
        });
    };

    const sheet = (userName: string, enrollment = "05/04/2026") => ({
        HCM_REGISTER_WORKER_SHEET: [{
            "!row#number!": 3,
            HCM_ATTENDANCE_REGISTER_ID: "REG-001",
            UserName: userName,
            HCM_ADMIN_CONSOLE_USER_WORKER_ID: `wid-${userName}`,
            HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: enrollment,
            HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
            HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-1",
        }],
        HCM_REGISTER_MARKER_SHEET: [],
        HCM_REGISTER_APPROVER_SHEET: [],
    });

    const userLoads = () => jest.mocked(getRelatedDataWithCampaign).mock.calls.filter(([type]) => type === "user").length;

    beforeEach(() => {
        jest.clearAllMocks();
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
        jest.mocked(searchProjectTypeCampaignService).mockResolvedValue({
            CampaignDetails: [{ campaignNumber: "CMP-1", startDate: campaignStartDate, endDate: campaignEndDate }],
        });
        jest.mocked(getRelatedDataWithCampaign).mockResolvedValue([]);
        jest.mocked(searchWorkersByIds).mockResolvedValue([] as any);
    });

    test("loads campaign user rows once for an upload validated register by register", async () => {
        mockHttp();
        const resourceDetails: any = { tenantId: "bednet", campaignId: "cmp-id-1", requestInfo: {}, additionalDetails: {} };

        for (let i = 0; i < 3; i++) {
            await TemplateClass.process(resourceDetails, sheet("missing-1"), {}, {});
        }

        expect(userLoads()).toBe(1);
    });

    test("skips the campaign user load when HRMS resolved every username", async () => {
        mockHttp();

        await TemplateClass.process({ tenantId: "bednet", campaignId: "cmp-id-1", requestInfo: {}, additionalDetails: {} }, sheet("usr-1"), {}, {});

        expect(userLoads()).toBe(0);
    });

    test("accepts a re-uploaded real enrollment date that differs from campaign start", async () => {
        mockHttp([{ individualId: "ind-usr-r", registerId: "register-uuid-1", enrollmentDate: midnightEpochInTz(2026, 3, 5), denrollmentDate: null }]);

        const result = await TemplateClass.process(
            { tenantId: "bednet", campaignId: "cmp-id-1", type: "attendanceRegisterUserBulkMapping", requestInfo: {}, additionalDetails: {} },
            sheet("usr-r", "05/04/2026"),
            {},
            {}
        );

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"] || "").toBe("");
    });

    const bulkDetails = (): any => ({ tenantId: "bednet", campaignId: "cmp-id-1", type: "attendanceRegisterUserBulkMapping", requestInfo: {}, additionalDetails: {} });
    const enrolledBeforeCampaign = () => [{ individualId: "ind-usr-r", registerId: "register-uuid-1", enrollmentDate: midnightEpochInTz(2026, 2, 25), denrollmentDate: null }];

    test("accepts an unchanged real enrollment date that is now outside the campaign range", async () => {
        mockHttp(enrolledBeforeCampaign());

        const result = await TemplateClass.process(bulkDetails(), sheet("usr-r", "25/03/2026"), {}, {});

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"] || "").toBe("");
    });

    test("still rejects an edited enrollment date outside the campaign range", async () => {
        mockHttp(enrolledBeforeCampaign());

        const result = await TemplateClass.process(bulkDetails(), sheet("usr-r", "24/03/2026"), {}, {});

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("HCM_ATTENDANCE_ATTENDEE_DATE_OUT_OF_RANGE");
    });

    test("rejects an edited enrollment date after the stored de-enrollment date", async () => {
        mockHttp([{ individualId: "ind-usr-r", registerId: "register-uuid-1", enrollmentDate: midnightEpochInTz(2026, 3, 3), denrollmentDate: midnightEpochInTz(2026, 3, 8) }]);
        const upload = sheet("usr-r", "09/04/2026");
        upload.HCM_REGISTER_WORKER_SHEET[0].HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE = "08/04/2026";

        const result = await TemplateClass.process(bulkDetails(), upload, {}, {});

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("DEENROLLMENT_BEFORE_ENROLLMENT");
    });

    const enrolledOnSixth = () => [{ individualId: "ind-usr-r", registerId: "register-uuid-1", enrollmentDate: midnightEpochInTz(2026, 3, 6), denrollmentDate: null }];
    const movedToCampaignStart = () => {
        const upload = sheet("usr-r", "01/04/2026");
        upload.HCM_REGISTER_WORKER_SHEET[0].HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE = "03/04/2026";
        return upload;
    };

    test("checks de-enrollment against the stored enrollment, since enrollment edits are not sent", async () => {
        mockHttp(enrolledOnSixth(), false);

        const result = await TemplateClass.process(bulkDetails(), movedToCampaignStart(), {}, {});

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("DEENROLLMENT_BEFORE_ENROLLMENT");
    });

    const deEnrolledOnEighth = () => [{ individualId: "ind-usr-r", registerId: "register-uuid-1", enrollmentDate: midnightEpochInTz(2026, 3, 5), denrollmentDate: midnightEpochInTz(2026, 3, 8) }];
    const campaignEndTyped = () => {
        const upload = sheet("usr-r", "05/04/2026");
        upload.HCM_REGISTER_WORKER_SHEET[0].HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE = "10/04/2026";
        return upload;
    };

    test("treats a campaign-end de-enrollment as a real change when prefill is off", async () => {
        mockHttp(deEnrolledOnEighth(), false);

        const result = await TemplateClass.process(bulkDetails(), campaignEndTyped(), {}, {});

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("HCM_ATTENDANCE_CANNOT_CHANGE_DEENROLLMENT_DATE");
    });

    test("treats a campaign-end de-enrollment as the template default when prefill is on", async () => {
        mockHttp(deEnrolledOnEighth(), true);

        const result = await TemplateClass.process(bulkDetails(), campaignEndTyped(), {}, {});

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"] || "").toBe("");
    });

    test("rejects a de-enrollment date before the stored enrollment when the enrollment cell is blank", async () => {
        mockHttp([{ individualId: "ind-usr-r", registerId: "register-uuid-1", enrollmentDate: midnightEpochInTz(2026, 3, 6), denrollmentDate: null }]);
        const upload = sheet("usr-r", "");
        upload.HCM_REGISTER_WORKER_SHEET[0].HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE = "04/04/2026";

        const result = await TemplateClass.process(bulkDetails(), upload, {}, {});

        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("DEENROLLMENT_BEFORE_ENROLLMENT");
    });
});

describe("TemplateClass.process cache-first HRMS lookups", () => {
    const campaignStartDate = Date.UTC(2026, 3, 1);
    const campaignEndDate = Date.UTC(2026, 3, 10);
    let allowedRoles: string[] = [];
    let hrmsCodes: string[] = [];

    const mockHttp = (attendees: any[] = [], roles: string[] = ["ASHA"], staff: any[] = []) => {
        jest.mocked(httpRequest).mockImplementation(async (_url: any, body: any, params: any) => {
            if (body?.MdmsCriteria) return { mdms: [{ data: { multiRegisterAllowedRoles: allowedRoles } }] };
            if (params?.serviceCode) {
                return { attendanceRegister: [{ id: "register-uuid-1", campaignNumber: "CMP-1", startDate: campaignStartDate, endDate: Date.UTC(2026, 3, 30) }] };
            }
            if (params?.codes) {
                hrmsCodes.push(params.codes);
                return { Employees: [{ code: params.codes, user: { uuid: `ind-${params.codes}`, roles: roles.map((code) => ({ code })) } }] };
            }
            if (body?.Individual?.id) {
                return {
                    Individual: body.Individual.id
                        .filter((id: string) => id.startsWith("ind-"))
                        .map((id: string) => ({ id, userDetails: { username: id.slice(4) } })),
                };
            }
            if (body?.attendees) return { attendees };
            if (body?.staff) {
                const types = new Set(body.staff.staffTypes || []);
                return { staff: staff.filter((entry: any) => types.has(entry.staffType)) };
            }
            return {};
        });
    };

    const sheet = (...userNames: string[]) => ({
        HCM_REGISTER_WORKER_SHEET: userNames.map((userName, i) => ({
            "!row#number!": 3 + i,
            HCM_ATTENDANCE_REGISTER_ID: "REG-001",
            UserName: userName,
            HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "05/04/2026",
            HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
            HCM_ATTENDANCE_ATTENDEE_TEAM_CODE: "TEAM-1",
        })),
        HCM_REGISTER_MARKER_SHEET: [],
        HCM_REGISTER_APPROVER_SHEET: [],
    });

    const details = (cache: Record<string, string>): any => ({
        tenantId: "bednet",
        campaignId: "cmp-id-1",
        requestInfo: {},
        additionalDetails: { resolvedIndividualIds: cache },
    });

    const activeElsewhere = (individualId: string) => [{ individualId, registerId: "other-register", denrollmentDate: null }];

    beforeEach(() => {
        jest.clearAllMocks();
        allowedRoles = [];
        hrmsCodes = [];
        (TemplateClass as any).tzFormatter = null;
        mockServerTimezone.value = "Asia/Kolkata";
        jest.mocked(searchProjectTypeCampaignService).mockResolvedValue({
            CampaignDetails: [{ campaignNumber: "CMP-1", startDate: campaignStartDate, endDate: campaignEndDate }],
        });
        jest.mocked(getRelatedDataWithCampaign).mockResolvedValue([]);
        jest.mocked(searchWorkersByIds).mockResolvedValue([] as any);
    });

    test("skips HRMS when every username is cached and nobody is active elsewhere", async () => {
        allowedRoles = ["SUPERVISOR"];
        mockHttp();

        await TemplateClass.process(details({ "usr-1": "ind-usr-1" }), sheet("usr-1"), {}, {});

        expect(hrmsCodes).toEqual([]);
    });

    test("calls HRMS only for usernames missing from the cache", async () => {
        mockHttp();

        await TemplateClass.process(details({ "usr-1": "ind-usr-1" }), sheet("usr-1", "usr-2"), {}, {});

        expect(hrmsCodes).toEqual(["usr-2"]);
    });

    test("fetches roles for a cached worker active elsewhere and exempts an allowed role", async () => {
        allowedRoles = ["SUPERVISOR"];
        mockHttp(activeElsewhere("ind-usr-1"), ["SUPERVISOR"]);

        const result = await TemplateClass.process(details({ "usr-1": "ind-usr-1" }), sheet("usr-1"), {}, {});

        expect(hrmsCodes).toEqual(["usr-1"]);
        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"] || "").not.toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });

    test("still blocks a cached worker active elsewhere without an allowed role", async () => {
        allowedRoles = ["SUPERVISOR"];
        mockHttp(activeElsewhere("ind-usr-1"), ["ASHA"]);

        const result = await TemplateClass.process(details({ "usr-1": "ind-usr-1" }), sheet("usr-1"), {}, {});

        expect(hrmsCodes).toEqual(["usr-1"]);
        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });

    test("fetches roles for a cached approver active elsewhere and exempts an allowed role", async () => {
        allowedRoles = ["SUPERVISOR"];
        mockHttp([], ["SUPERVISOR"], [{ userId: "ind-usr-a", staffType: "APPROVER", registerId: "other-register", denrollmentDate: null }]);
        const approverSheet = {
            HCM_REGISTER_WORKER_SHEET: [],
            HCM_REGISTER_MARKER_SHEET: [],
            HCM_REGISTER_APPROVER_SHEET: [{
                "!row#number!": 3,
                HCM_ATTENDANCE_REGISTER_ID: "REG-001",
                UserName: "usr-a",
                HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "05/04/2026",
                HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "",
            }],
        };

        const result = await TemplateClass.process(details({ "usr-a": "ind-usr-a" }), approverSheet, {}, {});

        expect(hrmsCodes).toEqual(["usr-a"]);
        expect(result.HCM_REGISTER_APPROVER_SHEET.data[0]["#errorDetails#"] || "").not.toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });

    test("does not look up roles when MDMS allows no roles", async () => {
        mockHttp(activeElsewhere("ind-usr-1"));

        const result = await TemplateClass.process(details({ "usr-1": "ind-usr-1" }), sheet("usr-1"), {}, {});

        expect(hrmsCodes).toEqual([]);
        expect(result.HCM_REGISTER_WORKER_SHEET.data[0]["#errorDetails#"]).toContain("HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER");
    });

    test("drops a cached id that belongs to another user and resolves through HRMS", async () => {
        mockHttp();
        const resourceDetails = details({ "usr-1": "ind-usr-9" });

        await TemplateClass.process(resourceDetails, sheet("usr-1"), {}, {});

        expect(hrmsCodes).toEqual(["usr-1"]);
        expect(resourceDetails.additionalDetails.resolvedIndividualIds["usr-1"]).toBe("ind-usr-1");
    });

    test("checks each cached id against health-individual once per upload", async () => {
        mockHttp();
        const resourceDetails = details({ "usr-1": "ind-usr-1" });

        for (let i = 0; i < 3; i++) {
            await TemplateClass.process(resourceDetails, sheet("usr-1"), {}, {});
        }

        const individualSearches = jest.mocked(httpRequest).mock.calls.filter(([, body]: any[]) => body?.Individual?.id);
        expect(individualSearches).toHaveLength(1);
    });

    test("drops a cached id with no individual profile", async () => {
        mockHttp();

        await TemplateClass.process(details({ "usr-1": "ghost-id" }), sheet("usr-1"), {}, {});

        expect(hrmsCodes).toEqual(["usr-1"]);
    });

    test("searches the campaign once for an upload validated register by register", async () => {
        mockHttp();
        const resourceDetails = details({ "usr-1": "ind-usr-1" });

        for (let i = 0; i < 3; i++) {
            await TemplateClass.process(resourceDetails, sheet("usr-1"), {}, {});
        }

        expect(searchProjectTypeCampaignService).toHaveBeenCalledTimes(1);
    });
});
