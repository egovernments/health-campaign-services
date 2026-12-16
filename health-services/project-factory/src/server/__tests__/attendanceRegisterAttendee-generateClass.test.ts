/**
 * A register deleted in the attendance service can be re-created under the same serviceCode, so the
 * stored-row lookup must not hand the new register its predecessor's attendees.
 */

jest.mock('../config', () => ({ default: { host: {}, paths: {}, kafka: {} }, __esModule: true }));

jest.mock('../utils/logger', () => ({
    logger: { info: jest.fn(), debug: jest.fn(), error: jest.fn(), warn: jest.fn() },
}));

jest.mock('../utils/campaignUtils', () => ({ getLocalizedName: jest.fn((key: string) => key) }));

jest.mock('../utils/genericUtils', () => ({
    getCurrentProcesses: jest.fn(),
    getRelatedDataWithCampaign: jest.fn(),
    throwError: jest.fn(),
}));

jest.mock('../service/campaignManageService', () => ({ searchProjectTypeCampaignService: jest.fn() }));
jest.mock('../api/coreApis', () => ({ searchBoundaryRelationshipData: jest.fn(), searchMDMSDataViaV2Api: jest.fn() }));
jest.mock('../utils/cryptUtils', () => ({ decrypt: jest.fn() }));
jest.mock('../utils/request', () => ({ httpRequest: jest.fn() }));

import { TemplateClass } from '../generateFlowClasses/attendanceRegisterAttendee-generateClass';
import { buildAttendanceSheetConfig } from '../utils/attendanceRegisterUserBulkMappingUtils';

const fallbackRoleSets = buildAttendanceSheetConfig(undefined).roleSets;
import { searchProjectTypeCampaignService } from '../service/campaignManageService';
import { getCurrentProcesses, getRelatedDataWithCampaign } from '../utils/genericUtils';
import { httpRequest } from '../utils/request';

const SERVICE_CODE = 'MZ_01_REG';
const CURRENT_UUID = 'reg-uuid-new';
const MARKER_SHEET = "HCM_REGISTER_MARKER_SHEET";
const APPROVER_SHEET = "HCM_REGISTER_APPROVER_SHEET";

// The fields the filter reads back from campaign_data
interface StoredRow {
    data: Record<string, unknown>;
    uniqueIdAfterProcess: string | null;
    denrollmentDate: number | null;
}

const storedRow = (overrides: Partial<StoredRow> = {}): StoredRow => ({
    data: { _registerServiceCode: SERVICE_CODE, _sheetName: 'HCM_REGISTER_WORKER_SHEET', UserName: 'user-1' },
    uniqueIdAfterProcess: null,
    denrollmentDate: null,
    ...overrides,
});

const rowsFor = (rows: StoredRow[], uuid = CURRENT_UUID) =>
    TemplateClass.storedRowsForRegister(rows, SERVICE_CODE, uuid);

describe('storedRowsForRegister', () => {
    it('keeps rows stamped with the register being generated', () => {
        const rows = [storedRow({ uniqueIdAfterProcess: `${CURRENT_UUID}_ind-1_worker` })];

        expect(rowsFor(rows)).toHaveLength(1);
    });

    it('drops rows stamped with a different register, which shared the serviceCode', () => {
        const rows = [storedRow({ uniqueIdAfterProcess: 'reg-uuid-old_ind-1_worker' })];

        expect(rowsFor(rows)).toHaveLength(0);
    });

    it('drops unstamped rows once any row carries a stamp, since they may be the deleted register\'s', () => {
        const rows = [
            storedRow({ uniqueIdAfterProcess: `${CURRENT_UUID}_ind-1_worker` }),
            storedRow({ uniqueIdAfterProcess: null, data: { _registerServiceCode: SERVICE_CODE, UserName: 'legacy' } }),
        ];

        const kept = rowsFor(rows);

        expect(kept).toHaveLength(1);
        expect(kept[0].uniqueIdAfterProcess).toBe(`${CURRENT_UUID}_ind-1_worker`);
    });

    it('keeps unstamped rows when nothing is stamped, so campaigns older than the stamp still generate', () => {
        const rows = [storedRow(), storedRow({ data: { _registerServiceCode: SERVICE_CODE, UserName: 'legacy-2' } })];

        expect(rowsFor(rows)).toHaveLength(2);
    });

    it('ignores rows belonging to another register entirely', () => {
        const rows = [storedRow({ data: { _registerServiceCode: 'MZ_02_REG', UserName: 'other' } })];

        expect(rowsFor(rows)).toHaveLength(0);
    });

    it('falls back to the serviceCode alone when the register carries no id', () => {
        const rows = [
            storedRow({ uniqueIdAfterProcess: 'reg-uuid-old_ind-1_worker' }),
            storedRow(),
        ];

        expect(rowsFor(rows, '')).toHaveLength(2);
    });
});

describe("default attendance campaign dates", () => {
    it("prefills enrollment and de-enrollment with campaign start and end dates", () => {
        const startDate = Date.UTC(2026, 3, 5, 0, 0, 0, 0); // 05-04-2026
        const endDate = Date.UTC(2026, 3, 30, 0, 0, 0, 0); // 30-04-2026

        const row = (TemplateClass as any).buildRowData(
            {
                UserName: "enc-user",
                Password: "enc-pass",
                HCM_ADMIN_CONSOLE_USER_WORKER_ID: "W-1",
                HCM_ADMIN_CONSOLE_USER_NAME: "John Doe",
                HCM_ADMIN_CONSOLE_BOUNDARY_CODE_MANDATORY: "WARD-01",
                HCM_ADMIN_CONSOLE_BOUNDARY_NAME: "Ward 01",
                HCM_ADMIN_CONSOLE_USER_ROLE: "DISTRIBUTOR",
            },
            "REG-1",
            {},
            false,
            startDate,
            endDate
        );

        expect(row["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBe("05-04-2026");
        expect(row["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("30-04-2026");
    });
});

describe("role classification", () => {
    it("classifies CAMPAIGN_SUPERVISOR into approver sheet", () => {
        const sheet = (TemplateClass as any).classifyUserToSheet(["CAMPAIGN_SUPERVISOR"], fallbackRoleSets);
        expect(sheet).toBe(APPROVER_SHEET);
    });

    it("keeps approver precedence when campaign supervisor and marker roles coexist", () => {
        const sheet = (TemplateClass as any).classifyUserToSheet(["TEAM_SUPERVISOR", "CAMPAIGN_SUPERVISOR"], fallbackRoleSets);
        expect(sheet).toBe(APPROVER_SHEET);
        expect(sheet).not.toBe(MARKER_SHEET);
    });
});

describe("stored attendee rows", () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it("uses campaign start date for enrollment when returning stored rows", async () => {
        const startDate = Date.UTC(2026, 4, 1, 0, 0, 0, 0); // 01-05-2026
        const endDate = Date.UTC(2026, 4, 31, 0, 0, 0, 0); // 31-05-2026

        jest.mocked(searchProjectTypeCampaignService).mockResolvedValue({
            CampaignDetails: [{
                id: "cmp-1",
                hierarchyType: "ADMIN",
                campaignNumber: "CMP-1",
                startDate,
                endDate,
                processes: [],
            }]
        } as any);

        jest.mocked(getCurrentProcesses as any).mockResolvedValue([{
            processName: "attendanceRegisterCreation",
            status: "completed",
        }]);

        jest.mocked(httpRequest).mockResolvedValue({
            attendanceRegister: [{
                id: "reg-1",
                serviceCode: SERVICE_CODE,
                localityCode: "ADMIN",
            }]
        } as any);

        jest.mocked(getRelatedDataWithCampaign).mockResolvedValue([
            {
                data: {
                    _registerServiceCode: SERVICE_CODE,
                    _sheetName: "HCM_REGISTER_WORKER_SHEET",
                    HCM_ADMIN_CONSOLE_USER_WORKER_ID: "W-1",
                    HCM_ADMIN_CONSOLE_USER_NAME: "Stored Worker",
                    UserName: "stored.worker",
                    HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE: "17-05-2026",
                    HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE: "31-05-2026",
                },
                uniqueIdAfterProcess: null,
                denrollmentDate: null,
            }
        ] as any);

        const sheetMap = await TemplateClass.generate(
            {},
            {
                tenantId: "bednet",
                campaignId: "cmp-1",
                additionalDetails: { registerId: "reg-1" },
                requestInfo: {},
            },
            {}
        );

        const workerRows = sheetMap["HCM_REGISTER_WORKER_SHEET"].data as Record<string, string>[];
        expect(workerRows).toHaveLength(1);
        expect(workerRows[0]["HCM_ATTENDANCE_ATTENDEE_ENROLLMENT_DATE"]).toBe("01-05-2026");
        expect(workerRows[0]["HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_DATE"]).toBe("31-05-2026");
    });
});