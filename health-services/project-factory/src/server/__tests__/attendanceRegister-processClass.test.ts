/**
 * Output of the processed register file. It is what the console serves as the current register
 * list after an upload, so registers deleted in the attendance service must not appear in it.
 */

// ── Mocks (must be before imports) ──────────────────────────────────────────
jest.mock('../config', () => ({
    default: {
        host: { attendanceHost: 'http://attendance/' },
        paths: { attendanceRegisterSearch: 'search', attendanceRegisterCreate: 'create', attendanceRegisterUpdate: 'update' },
        kafka: {},
        attendanceRegister: { serviceCodeParallelSearchLimit: 5, batchSize: 50, registerApiBatchSize: 50 },
    },
    __esModule: true,
}));

jest.mock('../utils/logger', () => ({
    logger: { info: jest.fn(), debug: jest.fn(), error: jest.fn(), warn: jest.fn() },
}));

jest.mock('../utils/campaignUtils', () => ({ getLocalizedName: jest.fn((key: string) => key) }));

jest.mock('../utils/sheetManageUtils', () => ({ validateResourceDetailsBeforeProcess: jest.fn() }));

jest.mock('../utils/request', () => ({ httpRequest: jest.fn() }));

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

jest.mock('../api/coreApis', () => ({
    searchBoundaryRelationshipData: jest.fn(),
    searchBoundaryRelationshipDefinition: jest.fn(),
}));

import { TemplateClass } from "../processFlowClasses/attendanceRegister-processClass";
import { httpRequest } from "../utils/request";
import { CampaignDataRow } from "../config/models/campaignDataRow";
import { SheetRow } from "../models/SheetMap";

// buildOutputData is private, so the test reaches it through a view that still checks its signature.
const templateInternals = TemplateClass as unknown as {
    buildOutputData: (allRows: Partial<CampaignDataRow>[], unpersistableRows: SheetRow[]) => SheetRow[];
};

const buildOutputData = (allRows: Partial<CampaignDataRow>[], unpersistableRows: SheetRow[] = []) =>
    templateInternals.buildOutputData(allRows, unpersistableRows);

describe("isDeletedInAttendance", () => {
    const internals = TemplateClass as unknown as {
        isDeletedInAttendance: (register: { status?: string; isDeleted?: boolean }) => boolean;
    };

    it("reads INACTIVE as gone, since the register search has no status filter", () => {
        expect(internals.isDeletedInAttendance({ status: "INACTIVE" })).toBe(true);
    });

    it("reads the flag as gone too", () => {
        expect(internals.isDeletedInAttendance({ isDeleted: true })).toBe(true);
    });

    it("treats an active register as live", () => {
        expect(internals.isDeletedInAttendance({ status: "ACTIVE", isDeleted: false })).toBe(false);
    });

    it("treats a register with neither signal as live", () => {
        expect(internals.isDeletedInAttendance({})).toBe(false);
    });
});

describe("buildOutputData", () => {
    it("drops registers deleted in the attendance service", () => {
        const rows = [
            { isDeleted: false, data: { HCM_ATTENDANCE_REGISTER_ID: "REG-001" } },
            { isDeleted: true, data: { HCM_ATTENDANCE_REGISTER_ID: "REG-002" } },
        ];

        expect(buildOutputData(rows)).toEqual([{ HCM_ATTENDANCE_REGISTER_ID: "REG-001" }]);
    });

    it("keeps rows where isDeleted is absent", () => {
        expect(buildOutputData([{ data: { HCM_ATTENDANCE_REGISTER_ID: "REG-001" } }])).toHaveLength(1);
    });

    it("appends unpersistable rows after the stored ones", () => {
        const rows = [{ isDeleted: false, data: { HCM_ATTENDANCE_REGISTER_ID: "REG-001" } }];

        expect(buildOutputData(rows, [{ HCM_ATTENDANCE_REGISTER_ID: "" }])).toEqual([
            { HCM_ATTENDANCE_REGISTER_ID: "REG-001" },
            { HCM_ATTENDANCE_REGISTER_ID: "" },
        ]);
    });

    it("returns only unpersistable rows when every register is deleted", () => {
        const rows = [{ isDeleted: true, data: { HCM_ATTENDANCE_REGISTER_ID: "REG-002" } }];

        expect(buildOutputData(rows, [{ HCM_ATTENDANCE_REGISTER_ID: "" }])).toEqual([
            { HCM_ATTENDANCE_REGISTER_ID: "" },
        ]);
    });
});

describe("idempotentBatchCreate — existing same-campaign registers", () => {
    const CAMPAIGN = "CMP-2026-11-26-000011";
    const internals = TemplateClass as unknown as {
        idempotentBatchCreate: (payloads: Record<string, unknown>[], campaignNumber: string, tenantId: string) => Promise<{
            existingServiceCodes: Set<string>;
            serviceCodeToUuidMap: Map<string, string>;
        }>;
    };
    const mockedHttp = jest.mocked(httpRequest);

    const payloadFor = (overrides: Record<string, unknown> = {}): Record<string, unknown> => ({
        tenantId: "liberia",
        name: "Liberia_ITN_alluser_Final Tournita (Secondary Fixed DP)",
        referenceId: "852dcb22-224c-4279-9045-13e412bb1961",
        campaignNumber: CAMPAIGN,
        serviceCode: "Tirnita PPS",
        startDate: 1795631400000,
        endDate: 1809282599000,
        localityCode: "LIBERIA_LI_05_10_01_04_TOURNITA__SECONDARY_FIXED_DP_",
        additionalDetails: { campaignNumber: CAMPAIGN, campaignName: "Liberia_ITN_alluser_Final", eventType: "Distribution", sessions: 1 },
        ...overrides,
    });

    const storedRegisterFor = (overrides: Record<string, unknown> = {}): Record<string, unknown> => ({
        ...payloadFor(),
        id: "c9b570ff-851a-4f14-88eb-16c4d67b6026",
        registerNumber: "WR/2026-27/11/30/000006",
        status: "ACTIVE",
        isDeleted: false,
        reviewStatus: "PENDINGFORAPPROVAL",
        staff: [{ userId: "ea7f4f87-9c16-4c35-ab34-ff3c0690d8ea", staffType: "OWNER" }],
        ...overrides,
    });

    const updateCalls = (): unknown[][] => mockedHttp.mock.calls.filter(([url]) => String(url).endsWith("update"));

    const stubAttendance = (stored: Record<string, unknown>[]): void => {
        mockedHttp.mockImplementation(async (url: string, _body?: unknown, params?: Record<string, unknown>) => {
            if (String(url).endsWith("search")) {
                return { attendanceRegister: stored.filter((r) => r.serviceCode === params?.serviceCode) };
            }
            return { ResponseInfo: { status: "successful" }, attendanceRegister: [] };
        });
    };

    afterEach(() => {
        mockedHttp.mockReset();
    });

    it("sends no update when the upload matches the stored register (redelivered task re-reading its own registers)", async () => {
        stubAttendance([storedRegisterFor()]);

        const result = await internals.idempotentBatchCreate([payloadFor()], CAMPAIGN, "liberia");

        expect(updateCalls()).toHaveLength(0);
        expect(result.existingServiceCodes.has("Tirnita PPS")).toBe(true);
        expect(result.serviceCodeToUuidMap.get("Tirnita PPS")).toBe("c9b570ff-851a-4f14-88eb-16c4d67b6026");
    });

    it("treats epochs returned as strings and extra stored detail keys as unchanged", async () => {
        stubAttendance([storedRegisterFor({
            startDate: "1795631400000",
            endDate: "1809282599000",
            additionalDetails: { ...(payloadFor().additionalDetails as object), sessions: "1", ownerName: "LB CM" },
        })]);

        await internals.idempotentBatchCreate([payloadFor()], CAMPAIGN, "liberia");

        expect(updateCalls()).toHaveLength(0);
    });

    it("still updates a register whose uploaded values changed, keeping the stored reviewStatus", async () => {
        stubAttendance([storedRegisterFor()]);
        const changed = payloadFor({
            additionalDetails: { ...(payloadFor().additionalDetails as object), sessions: 2 },
        });

        await internals.idempotentBatchCreate([changed], CAMPAIGN, "liberia");

        expect(updateCalls()).toHaveLength(1);
        const sent = (updateCalls()[0][1] as { attendanceRegister: Record<string, unknown>[] }).attendanceRegister;
        expect(sent).toHaveLength(1);
        expect(sent[0]).toMatchObject({ id: "c9b570ff-851a-4f14-88eb-16c4d67b6026", reviewStatus: "PENDINGFORAPPROVAL" });
        expect((sent[0].additionalDetails as Record<string, unknown>).sessions).toBe(2);
    });

    it("updates only the changed registers when an upload mixes changed and unchanged rows", async () => {
        const bopcPayload = payloadFor({
            serviceCode: "BOPC clinic",
            name: "Liberia_ITN_alluser_Final BOPC Clinic",
            localityCode: "LIBERIA_LI_05_10_01_BOPC_CLINIC",
            referenceId: "7b225cb4-dd88-4746-8819-bcfb4463393a",
            additionalDetails: { campaignNumber: CAMPAIGN, campaignName: "Liberia_ITN_alluser_Final", eventType: "Registration", sessions: 2 },
        });
        stubAttendance([
            storedRegisterFor(),
            { ...bopcPayload, id: "65e27ce7-ce6e-4a4b-8576-1691a50a8826", status: "ACTIVE", reviewStatus: "PENDINGFORAPPROVAL" },
        ]);
        const renamedTournita = payloadFor({ name: "Liberia_ITN_alluser_Final Tournita Renamed" });

        await internals.idempotentBatchCreate([renamedTournita, bopcPayload], CAMPAIGN, "liberia");

        expect(updateCalls()).toHaveLength(1);
        const sent = (updateCalls()[0][1] as { attendanceRegister: Record<string, unknown>[] }).attendanceRegister;
        expect(sent.map((r) => r.serviceCode)).toEqual(["Tirnita PPS"]);
    });

    it("treats a missing stored date as changed so the update still goes out", async () => {
        stubAttendance([storedRegisterFor({ endDate: null })]);

        await internals.idempotentBatchCreate([payloadFor()], CAMPAIGN, "liberia");

        expect(updateCalls()).toHaveLength(1);
    });
});
