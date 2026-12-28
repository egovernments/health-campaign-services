const mockConfig = {
    basesecret: "unit-test-secret",
    host: { attendanceHost: "http://attendance.local", healthIndividualHost: "http://individual.local/", hrmsHost: "http://hrms.local/" },
    paths: { attendanceRegisterSearch: "/attendance/v1/_search", healthIndividualSearch: "individual/v1/_search", hrmsEmployeeSearch: "health-hrms/employees/_search" },
    hrms: { hrmsParallelSearchLimit: 100 },
    appTimezone: "UTC",
    attendanceBulkMapping: { roleSource: "hrms", individualProfileSearchBatchSize: 100, individualProfileSearchConcurrency: 1 },
    attendanceRegister: { registerSearchPageLimit: 200, registerSearchReferenceIdChunkSize: 100 }
};

jest.mock("../config", () => ({ __esModule: true, default: mockConfig }));
jest.mock("../utils/logger", () => ({ logger: { info: jest.fn(), debug: jest.fn(), warn: jest.fn(), error: jest.fn() } }));
jest.mock("../utils/campaignUtils", () => ({ getLocalizedName: jest.fn((key: string) => key) }));
jest.mock("../api/coreApis", () => ({ searchBoundaryRelationshipData: jest.fn(), searchMDMSDataViaV2Api: jest.fn() }));
jest.mock("../service/campaignManageService", () => ({ searchProjectTypeCampaignService: jest.fn() }));
jest.mock("../utils/request", () => ({ httpRequest: jest.fn() }));
jest.mock("../utils/genericUtils", () => ({ getRelatedDataWithCampaign: jest.fn(), throwError: jest.fn() }));

import { TemplateClass } from "../generateFlowClasses/attendanceRegisterUserBulkMapping-generateClass";
import { httpRequest } from "../utils/request";
import { logger } from "../utils/logger";

const mockHttpRequest = jest.mocked(httpRequest);

const individual = (id: string, username: string, roles: string[], userType = "EMPLOYEE") => ({
    id,
    name: { givenName: `Given ${id}` },
    userDetails: { username, userType, roles: roles.map((code) => ({ code, tenantId: "tenant" })) },
});

describe("fetchIndividualProfiles batching", () => {
    const ids = Array.from({ length: 23 }, (_, index) => `ind-${index}`);
    let inFlight = 0;
    let maxInFlight = 0;

    beforeEach(() => {
        jest.clearAllMocks();
        inFlight = 0;
        maxInFlight = 0;
        mockConfig.attendanceBulkMapping.individualProfileSearchBatchSize = 5;
        mockHttpRequest.mockImplementation(async (_url: any, payload: any) => {
            inFlight++;
            maxInFlight = Math.max(maxInFlight, inFlight);
            await new Promise((resolve) => setTimeout(resolve, 5));
            inFlight--;
            return { Individual: payload.Individual.id.map((id: string) => individual(id, `user.${id}`, ["DISTRIBUTOR"])) };
        });
    });

    const fetchProfiles = () => (TemplateClass as any).fetchIndividualProfiles("tenant", ids, undefined);

    it("returns the same profiles whatever the concurrency, within the configured limit", async () => {
        mockConfig.attendanceBulkMapping.individualProfileSearchConcurrency = 1;
        const sequential = await fetchProfiles();
        expect(maxInFlight).toBe(1);
        expect(mockHttpRequest).toHaveBeenCalledTimes(5);

        maxInFlight = 0;
        mockConfig.attendanceBulkMapping.individualProfileSearchConcurrency = 3;
        const parallel = await fetchProfiles();
        expect(maxInFlight).toBe(3);
        expect(Array.from(parallel.entries())).toEqual(Array.from(sequential.entries()));
        expect(sequential.get("ind-7")).toEqual({
            displayName: "Given ind-7",
            username: "user.ind-7",
            userType: "EMPLOYEE",
            roleCodes: ["DISTRIBUTOR"],
        });
    });

    it("fails the step when a batch fails, as before", async () => {
        mockConfig.attendanceBulkMapping.individualProfileSearchConcurrency = 3;
        mockHttpRequest.mockRejectedValueOnce(new Error("individual down"));
        await expect(fetchProfiles()).rejects.toThrow("individual down");
    });
});

describe("role source for attendance-state rows", () => {
    const campaignUserRows = [
        { type: "user", isDeleted: false, uniqueIdAfterProcess: "egov-uuid-a", data: { UserName: "emp.a", HCM_ADMIN_CONSOLE_USER_ROLE: "DISTRIBUTOR" } },
        { type: "user", isDeleted: false, uniqueIdAfterProcess: "egov-uuid-b", data: { UserName: "emp.b", HCM_ADMIN_CONSOLE_USER_ROLE: "TEAM_SUPERVISOR" } },
    ];
    const neededIds = ["ind-a", "ind-b", "ind-requester", "ind-citizen"];
    const hrmsEmployees: Record<string, any[]> = {
        "emp.a": [{ user: { uuid: "ind-a", roles: [{ code: "distributor" }] } }],
        "emp.b": [{ user: { uuid: "ind-b", roles: [{ code: "TEAM_SUPERVISOR" }] } }],
    };
    const profiles = (overrides: Record<string, any> = {}) => new Map<string, any>(Object.entries({
        "ind-a": { displayName: "A", username: "emp.a", userType: "EMPLOYEE", roleCodes: ["DISTRIBUTOR"] },
        "ind-b": { displayName: "B", username: "emp.b", userType: "EMPLOYEE", roleCodes: ["TEAM_SUPERVISOR"] },
        "ind-requester": { displayName: "Req", username: "LB-CM-01", userType: "EMPLOYEE", roleCodes: ["SUPERVISOR"] },
        "ind-citizen": { displayName: "C", username: "emp.a", userType: "CITIZEN", roleCodes: ["CITIZEN"] },
        ...overrides,
    }));
    const hrmsCalls = () => mockHttpRequest.mock.calls.filter(([url]) => String(url).includes("hrms"));
    const resolveRoles = (profileMap: Map<string, any>) =>
        (TemplateClass as any).fetchRoleCodesByIndividualId(campaignUserRows, "tenant", neededIds, undefined, false, profileMap);
    const comparisonTrace = () => jest.mocked(logger.info).mock.calls.map(([message]) => String(message))
        .filter((message) => message.startsWith("BULK-MAP-TRACE role-source-comparison "))
        .map((message) => JSON.parse(message.slice("BULK-MAP-TRACE role-source-comparison ".length)));
    const expected = { "ind-a": ["DISTRIBUTOR"], "ind-b": ["TEAM_SUPERVISOR"] };

    beforeEach(() => {
        jest.clearAllMocks();
        mockHttpRequest.mockImplementation(async (_url: any, _payload: any, params: any) => ({ Employees: hrmsEmployees[params?.codes] || [] }));
    });

    it("hrms (default) asks HRMS once per campaign username", async () => {
        mockConfig.attendanceBulkMapping.roleSource = "hrms";
        expect(Object.fromEntries(await resolveRoles(profiles()))).toEqual(expected);
        expect(hrmsCalls()).toHaveLength(2);
    });

    it("individual gives the same roles with no HRMS calls, and still leaves the requester and non-employees out", async () => {
        mockConfig.attendanceBulkMapping.roleSource = "individual";
        expect(Object.fromEntries(await resolveRoles(profiles()))).toEqual(expected);
        expect(hrmsCalls()).toHaveLength(0);
    });

    it("compare uses HRMS and reports zero mismatches when both sources agree", async () => {
        mockConfig.attendanceBulkMapping.roleSource = "compare";
        expect(Object.fromEntries(await resolveRoles(profiles()))).toEqual(expected);
        expect(hrmsCalls()).toHaveLength(2);
        expect(comparisonTrace()).toEqual([expect.objectContaining({ compared: 4, resolvedByHrms: 2, resolvedByIndividual: 2, mismatchCount: 0 })]);
    });

    it("compare reports a mismatch and keeps the HRMS answer when sources disagree", async () => {
        mockConfig.attendanceBulkMapping.roleSource = "compare";
        const diverged = profiles({ "ind-b": { displayName: "B", username: "emp.b", userType: "EMPLOYEE", roleCodes: ["DISTRIBUTOR"] } });
        expect(Object.fromEntries(await resolveRoles(diverged))).toEqual(expected);
        expect(comparisonTrace()[0]).toEqual(expect.objectContaining({
            mismatchCount: 1,
            mismatchSamples: [{ individualId: "ind-b", hrms: "TEAM_SUPERVISOR", individual: "DISTRIBUTOR" }],
        }));
    });
});
