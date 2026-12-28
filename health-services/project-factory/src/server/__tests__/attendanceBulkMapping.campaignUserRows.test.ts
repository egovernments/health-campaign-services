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
import { buildAttendanceSheetConfig } from "../utils/attendanceRegisterUserBulkMappingUtils";
import { searchBoundaryRelationshipData } from "../api/coreApis";
import { createHash } from "crypto";
import { logger } from "../utils/logger";

const TREE: Record<string, { type: string; children: string[] }> = {
    STATE: { type: "State", children: ["LGA_A", "LGA_B"] },
    LGA_A: { type: "LGA", children: ["WARD_A1", "WARD_A2"] },
    LGA_B: { type: "LGA", children: ["WARD_B1"] },
    WARD_A1: { type: "Ward", children: ["HUB_A1"] },
    WARD_A2: { type: "Ward", children: [] },
    WARD_B1: { type: "Ward", children: ["HUB_B1"] },
    HUB_A1: { type: "Hub", children: [] },
    HUB_B1: { type: "Hub", children: [] },
};
const PARENT: Record<string, string> = {};
for (const [code, node] of Object.entries(TREE)) for (const child of node.children) PARENT[child] = code;

const subtree = (code: string): any => ({ code, boundaryType: TREE[code].type, children: TREE[code].children.map(subtree) });
const ancestorChain = (code: string): any => {
    let node: any = { code, boundaryType: TREE[code].type, children: [] };
    let current = code;
    while (PARENT[current]) {
        current = PARENT[current];
        node = { code: current, boundaryType: TREE[current].type, children: [node] };
    }
    return node;
};

const ROLE_POOL = ["DISTRIBUTOR", "TEAM_SUPERVISOR", "CAMPAIGN_SUPERVISOR", "PROXIMITY_SUPERVISOR", "WAREHOUSE_MANAGER", ""];
const BOUNDARIES = ["STATE", "LGA_A", "LGA_B", "WARD_A1", "WARD_A2", "WARD_B1", "HUB_A1", "HUB_B1", ""];

function seededRandom(seed: number): () => number {
    let state = seed;
    return () => {
        state = (state * 1103515245 + 12345) % 2147483648;
        return state / 2147483648;
    };
}

function buildUsers(count: number, seed: number): any[] {
    const random = seededRandom(seed);
    const pick = <T>(items: T[]): T => items[Math.floor(random() * items.length)];
    const users: any[] = [];
    for (let i = 0; i < count; i++) {
        const personIndex = Math.floor(random() * (count * 0.8));
        const roll = random();
        users.push({
            type: roll < 0.03 ? "facility" : "user",
            isDeleted: roll > 0.97,
            data: roll > 0.94 && roll <= 0.97 ? null : {
                HCM_ADMIN_CONSOLE_USER_WORKER_ID: random() < 0.2 ? "" : `W-${personIndex}`,
                UserName: random() < 0.1 ? "" : `user.${personIndex}`,
                HCM_ADMIN_CONSOLE_USER_NAME: random() < 0.05 ? "" : `Person ${personIndex} v${i}`,
                HCM_ADMIN_CONSOLE_USER_ROLE: pick(ROLE_POOL),
                HCM_ADMIN_CONSOLE_USER_ROLE_MULTISELECT_1: random() < 0.3 ? pick(ROLE_POOL) : "",
                HCM_ADMIN_CONSOLE_BOUNDARY_CODE_MANDATORY: random() < 0.5 ? pick(BOUNDARIES) : "",
                HCM_ADMIN_CONSOLE_BOUNDARY_CODE: pick(BOUNDARIES),
                HCM_ADMIN_CONSOLE_BOUNDARY_NAME: "",
            },
        });
    }
    return users;
}

const REGISTERS = ["HUB_A1", "WARD_A1", "WARD_A2", "LGA_B", "HUB_B1", "STATE", "HUB_A1"].map((localityCode, index) => ({
    id: `reg-${index}`,
    serviceCode: `REG-${index}`,
    name: `Register ${index}`,
    localityCode,
}));

const callBuild = (registers: any[], users: any[], templateConfig: any, sheetConfig: any) =>
    (TemplateClass as any).buildRowsFromCampaignUsers(
        registers, users, "2026-01-01", "2026-01-10", "tenant", "ADMIN", templateConfig, undefined, {}, sheetConfig
    );

const lastBuildCounters = () => {
    const line = jest.mocked(logger.info).mock.calls.map(([message]) => String(message))
        .filter((message) => message.startsWith("BULK-MAP-TRACE campaign-user-build-summary ")).pop();
    if (!line) return null;
    const { rowSummary, ...counters } = JSON.parse(line.slice("BULK-MAP-TRACE campaign-user-build-summary ".length));
    return counters;
};

const toPlain = (rowsBySheetName: Map<string, any[]>) => ({
    counters: lastBuildCounters(),
    rowCounts: Object.fromEntries(Array.from(rowsBySheetName.entries()).map(([sheet, rows]) => [sheet, rows.length])),
    sha256: createHash("sha256").update(JSON.stringify(Array.from(rowsBySheetName.entries()))).digest("hex"),
});

describe("buildRowsFromCampaignUsers output stays identical", () => {
    beforeEach(() => {
        jest.mocked(logger.info).mockClear();
        jest.mocked(searchBoundaryRelationshipData).mockImplementation(async (...args: any[]) => {
            const [, , includeChildren, includeParents, , code] = args;
            if (!TREE[code]) return { TenantBoundary: [] } as any;
            const root = includeParents ? ancestorChain(code) : includeChildren ? subtree(code) : { code, boundaryType: TREE[code].type, children: [] };
            return { TenantBoundary: [{ boundary: [root] }] } as any;
        });
    });

    it("default sheet config (approver ancestor-and-self, others self only)", async () => {
        const rows = await callBuild(REGISTERS, buildUsers(400, 7), undefined, buildAttendanceSheetConfig(undefined));
        expect(toPlain(rows)).toMatchSnapshot();
    });

    it("level-range filter on the worker sheet", async () => {
        const templateConfig = {
            sheets: [{ sheetName: "HCM_REGISTER_WORKER_SHEET", boundaryFilter: { mode: "LEVEL_RANGE", levelConfig: { State: "Ward", LGA: "Hub", Ward: "Hub" } } }],
        };
        const rows = await callBuild(REGISTERS, buildUsers(400, 11), templateConfig, buildAttendanceSheetConfig(undefined));
        expect(toPlain(rows)).toMatchSnapshot();
    });

    it("no registers or no users gives empty sheets", async () => {
        const sheetConfig = buildAttendanceSheetConfig(undefined);
        expect(toPlain(await callBuild([], buildUsers(10, 3), undefined, sheetConfig))).toMatchSnapshot();
        jest.mocked(logger.info).mockClear();
        expect(toPlain(await callBuild(REGISTERS, [], undefined, sheetConfig))).toMatchSnapshot();
    });
});
