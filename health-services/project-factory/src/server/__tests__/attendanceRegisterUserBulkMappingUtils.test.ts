jest.mock("../config", () => ({
    default: {
        host: { healthIndividualHost: "http://localhost:8084/" },
        paths: { healthIndividualSearch: "individual/v1/_search" },
    },
    __esModule: true,
}));

jest.mock("../utils/request", () => ({
    httpRequest: jest.fn(),
}));

jest.mock("../utils/campaignUtils", () => ({
    getLocalizedName: jest.fn((key: string) => key),
}));

jest.mock("../utils/logger", () => ({
    logger: { info: jest.fn(), warn: jest.fn(), error: jest.fn(), debug: jest.fn() },
}));

import { attendanceSheetNames, sheetDataRowStatuses } from "../config/constants";
import { httpRequest } from "../utils/request";
import {
    buildAttendanceSheetConfig,
    resolveAttendanceSheetConfig,
    bulkAttendanceColumnKeys,
    collectBulkWorkerIds,
    fetchIndividualProfilesById,
    fetchIndividualProfilesForUpload,
    resolvePrefillForUpload,
    getBulkRowsBySheetName,
    groupRowsByRegister,
    normalizeBulkRowsForAttendeeFlow,
} from "../utils/attendanceRegisterUserBulkMappingUtils";

describe("attendanceRegisterUserBulkMapping utils", () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it("normalizes 3-tab rows, resolves usernames from workerId, and skips blank seed rows", () => {
        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [
                {
                    "!row#number!": 3,
                    [bulkAttendanceColumnKeys.registerCode]: "REG-1",
                    [bulkAttendanceColumnKeys.workerId]: "ind-worker",
                    [bulkAttendanceColumnKeys.userName]: "Worker Name",
                    [bulkAttendanceColumnKeys.teamCode]: "TEAM-A",
                },
                {
                    "!row#number!": 4,
                    [bulkAttendanceColumnKeys.registerCode]: "REG-2",
                },
            ],
            HCM_REGISTER_MARKER_SHEET: [
                {
                    "!row#number!": 5,
                    [bulkAttendanceColumnKeys.registerCode]: "REG-1",
                    [bulkAttendanceColumnKeys.workerId]: "ind-marker",
                    [bulkAttendanceColumnKeys.userName]: "Marker Name",
                },
            ],
            HCM_REGISTER_APPROVER_SHEET: [
                {
                    "!row#number!": 6,
                    [bulkAttendanceColumnKeys.workerId]: "ind-approver",
                    [bulkAttendanceColumnKeys.userName]: "Approver Name",
                },
            ],
        };

        const allRowsBySheetName = getBulkRowsBySheetName(wholeSheetData, {});
        const workerIds = collectBulkWorkerIds(allRowsBySheetName);
        expect(workerIds).toEqual(["ind-worker", "ind-marker", "ind-approver"]);

        const profiles = new Map([
            ["ind-worker", { username: "usr-worker", displayName: "Worker Name" }],
            ["ind-marker", { username: "usr-marker", displayName: "Marker Name" }],
            ["ind-approver", { username: "usr-approver", displayName: "Approver Name" }],
        ]);

        const { actionableRowsBySheetName, resolvedIndividualIds } = normalizeBulkRowsForAttendeeFlow(
            allRowsBySheetName,
            profiles
        );

        expect(actionableRowsBySheetName.get(attendanceSheetNames.WORKER)).toHaveLength(1);
        expect(actionableRowsBySheetName.get(attendanceSheetNames.MARKER)).toHaveLength(1);
        expect(actionableRowsBySheetName.get(attendanceSheetNames.APPROVER)).toHaveLength(0);

        const workerRow = (allRowsBySheetName.get(attendanceSheetNames.WORKER) || [])[0];
        expect(workerRow.UserName).toBe("usr-worker");
        expect(workerRow[bulkAttendanceColumnKeys.teamCode]).toBe("TEAM-A");

        const blankSeedRow = (allRowsBySheetName.get(attendanceSheetNames.WORKER) || [])[1];
        expect(blankSeedRow["#status#"]).toBe(sheetDataRowStatuses.SKIPPED);

        const invalidApproverRow = (allRowsBySheetName.get(attendanceSheetNames.APPROVER) || [])[0];
        expect(invalidApproverRow["#status#"]).toBe(sheetDataRowStatuses.INVALID);
        expect(invalidApproverRow["#errorDetails#"]).toBe("Register code is required");

        const groupedByRegister = groupRowsByRegister(actionableRowsBySheetName);
        expect(groupedByRegister.size).toBe(1);
        const reg1 = groupedByRegister.get("REG-1");
        expect((reg1?.get(attendanceSheetNames.WORKER) || []).length).toBe(1);
        expect((reg1?.get(attendanceSheetNames.MARKER) || []).length).toBe(1);

        expect(resolvedIndividualIds).toEqual({
            "usr-worker": "ind-worker",
            "usr-marker": "ind-marker",
            "usr-approver": "ind-approver",
        });
    });

    it("searches individual profiles with tenantId, limit and offset params", async () => {
        jest.mocked(httpRequest).mockResolvedValue({
            Individual: [{ id: "ind-1", userDetails: { username: "usr-1" }, name: { givenName: "User" } }],
        });

        const profiles = await fetchIndividualProfilesById("bednet", ["ind-1"], { apiId: "hcm" } as any);

        expect(profiles.get("ind-1")).toEqual({
            username: "usr-1",
            displayName: "User",
        });
        expect(httpRequest).toHaveBeenCalledWith(
            "http://localhost:8084/individual/v1/_search",
            {
                RequestInfo: { apiId: "hcm" },
                Individual: { id: ["ind-1"] },
            },
            { tenantId: "bednet", limit: 6, offset: 0 },
            "post",
            "",
            undefined,
            false,
            false,
            true
        );
    });

    it("does not cache unresolved worker ids as resolved individual ids", () => {
        const wholeSheetData = {
            HCM_REGISTER_WORKER_SHEET: [
                {
                    "!row#number!": 3,
                    [bulkAttendanceColumnKeys.registerCode]: "REG-1",
                    [bulkAttendanceColumnKeys.workerId]: "BA-DC-UNKNOWN-1",
                    [bulkAttendanceColumnKeys.userName]: "Worker Name",
                },
            ],
            HCM_REGISTER_MARKER_SHEET: [],
            HCM_REGISTER_APPROVER_SHEET: [],
        };

        const allRowsBySheetName = getBulkRowsBySheetName(wholeSheetData, {});
        const profiles = new Map();
        const { resolvedIndividualIds } = normalizeBulkRowsForAttendeeFlow(
            allRowsBySheetName,
            profiles
        );

        expect(resolvedIndividualIds).toEqual({});
    });

    it("searches an id with no profile only once per upload", async () => {
        jest.mocked(httpRequest).mockResolvedValue({ Individual: [] });
        const upload = {};

        await fetchIndividualProfilesForUpload(upload, "bednet", ["ghost-id"]);
        await fetchIndividualProfilesForUpload(upload, "bednet", ["ghost-id"]);

        expect(httpRequest).toHaveBeenCalledTimes(1);
    });

    it("asks again for ids whose search failed", async () => {
        jest.mocked(httpRequest).mockResolvedValueOnce(undefined).mockResolvedValue({ Individual: [] });
        const upload = {};

        await fetchIndividualProfilesForUpload(upload, "bednet", ["ind-1"]);
        await fetchIndividualProfilesForUpload(upload, "bednet", ["ind-1"]);
        await fetchIndividualProfilesForUpload(upload, "bednet", ["ind-1"]);

        expect(httpRequest).toHaveBeenCalledTimes(2);
    });

    it("shares profiles between copies of an upload that keep the same additionalDetails", async () => {
        jest.mocked(httpRequest).mockResolvedValue({ Individual: [{ id: "ind-1", userDetails: { username: "usr-1" } }] });
        const additionalDetails = {};

        await fetchIndividualProfilesForUpload({ additionalDetails }, "bednet", ["ind-1"]);
        const profiles = await fetchIndividualProfilesForUpload({ additionalDetails }, "bednet", ["ind-1"]);

        expect(httpRequest).toHaveBeenCalledTimes(1);
        expect(profiles.get("ind-1")?.username).toBe("usr-1");
    });

    it("reads the prefill setting once per upload, including the validation copy", async () => {
        jest.mocked(httpRequest).mockResolvedValue({ mdms: [{ data: { prefillUnmappedRows: false } }] });
        const additionalDetails = {};
        const upload = { additionalDetails };

        const results = [
            await resolvePrefillForUpload(upload, "bednet"),
            await resolvePrefillForUpload(upload, "bednet"),
            await resolvePrefillForUpload({ additionalDetails }, "bednet"),
        ];

        expect(results).toEqual([false, false, false]);
        expect(httpRequest).toHaveBeenCalledTimes(1);
    });

    describe("buildAttendanceSheetConfig", () => {
        const roles = (config: ReturnType<typeof buildAttendanceSheetConfig>, sheet: string) => Array.from(config.roleSets[sheet]).sort();

        it("uses the full fallback when MDMS has no attendanceRoleConfig", () => {
            const config = buildAttendanceSheetConfig(undefined);
            expect(Array.from(config.roleSets[attendanceSheetNames.APPROVER])).toEqual(["PROXIMITY_SUPERVISOR", "CAMPAIGN_SUPERVISOR"]);
            expect(Array.from(config.roleSets[attendanceSheetNames.MARKER])).toEqual(["TEAM_SUPERVISOR", "WAREHOUSE_MANAGER"]);
            expect(config.defaultStaffRoles).toEqual({
                [attendanceSheetNames.MARKER]: "TEAM_SUPERVISOR",
                [attendanceSheetNames.APPROVER]: "PROXIMITY_SUPERVISOR"
            });
        });

        it("uses configured sheets as-is and the full fallback for a missing sheet key", () => {
            const config = buildAttendanceSheetConfig({
                attendanceRoleConfig: {
                    [attendanceSheetNames.MARKER]: [" team_supervisor "],
                    [attendanceSheetNames.WORKER]: ["DISTRIBUTOR", "CAMPAIGN_SUPERVISOR"]
                }
            });
            expect(roles(config, attendanceSheetNames.MARKER)).toEqual(["TEAM_SUPERVISOR"]);
            expect(roles(config, attendanceSheetNames.WORKER)).toEqual(["CAMPAIGN_SUPERVISOR", "DISTRIBUTOR"]);
            expect(roles(config, attendanceSheetNames.APPROVER)).toEqual(["CAMPAIGN_SUPERVISOR", "PROXIMITY_SUPERVISOR"]);
        });

        it("treats an explicit empty list as no roles", () => {
            const config = buildAttendanceSheetConfig({ attendanceRoleConfig: { [attendanceSheetNames.APPROVER]: [] } });
            expect(roles(config, attendanceSheetNames.APPROVER)).toEqual([]);
            expect(config.defaultStaffRoles[attendanceSheetNames.APPROVER]).toBe("PROXIMITY_SUPERVISOR");
        });

        it("takes the first configured role as the default staff role", () => {
            const config = buildAttendanceSheetConfig({ attendanceRoleConfig: { [attendanceSheetNames.MARKER]: ["WAREHOUSE_MANAGER"] } });
            expect(config.defaultStaffRoles[attendanceSheetNames.MARKER]).toBe("WAREHOUSE_MANAGER");
        });

        it("reads per-sheet boundary filters and ignores entries without a mode", () => {
            const config = buildAttendanceSheetConfig({
                sheets: [
                    { sheetName: attendanceSheetNames.WORKER, boundaryFilter: { mode: "LEVEL_RANGE", levelConfig: { PROVINCE: "DISTRICT" } } },
                    { sheetName: attendanceSheetNames.APPROVER, boundaryFilter: { mode: "ANCESTOR_AND_SELF" } },
                    { sheetName: attendanceSheetNames.MARKER, boundaryFilter: {} }
                ]
            });
            expect(config.boundaryFilters).toEqual({
                [attendanceSheetNames.WORKER]: { mode: "LEVEL_RANGE", levelConfig: { PROVINCE: "DISTRICT" } },
                [attendanceSheetNames.APPROVER]: { mode: "ANCESTOR_AND_SELF" }
            });
        });
    });

    describe("resolveAttendanceSheetConfig", () => {
        it("falls back to default roles when MDMS lookup fails", async () => {
            jest.mocked(httpRequest).mockRejectedValue(new Error("mdms down"));
            const config = await resolveAttendanceSheetConfig("tenant", {} as any);
            expect(Array.from(config.roleSets[attendanceSheetNames.APPROVER]).sort()).toEqual(["CAMPAIGN_SUPERVISOR", "PROXIMITY_SUPERVISOR"]);
        });
    });
});
