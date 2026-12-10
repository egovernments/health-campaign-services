import config from "../config";
import { createMdmsData, searchMDMSDataViaV2Api } from "../api/coreApis";
import { MDMSModels } from "../models";
import { AppModuleName, CampaignNumber, MdmsSchemaCode, TenantId } from "../config/models/brandedTypes";
import { RequestInfo } from "../config/models/requestInfoSchema";
import { logger } from "./logger";
import { sleep } from "./timeUtils";

type MdmsRow = MDMSModels.MDMSv2Response["mdms"][number];
type CopyResult = { created: number; failed: MdmsRow[] };

/** The schemas of a campaign's app configuration: the console editor's pages and flow lists, and the modules the app downloads. */
export function appConfigSchemas(): { pages: MdmsSchemaCode; flows: MdmsSchemaCode; modules: MdmsSchemaCode } {
    const { moduleName, transformedFormConfigName, appFlowConfigName, formConfigName } = config.values;
    return {
        pages: `${moduleName}.${transformedFormConfigName}` as MdmsSchemaCode,
        flows: `${moduleName}.${appFlowConfigName}` as MdmsSchemaCode,
        modules: `${moduleName}.${formConfigName}` as MdmsSchemaCode,
    };
}

/** Every active matching row, newest first as MDMS returns them; pages advance by what came back, as MDMS may return fewer rows than asked for. */
export async function searchAllMdmsRows(
    tenantId: TenantId,
    schemaCode: MdmsSchemaCode,
    filters: Record<string, string>
): Promise<MdmsRow[]> {
    const limit = config.values.appConfigCloneSearchPageSize;
    const rows: MdmsRow[] = [];
    const seen = new Set<string>();
    for (let offset = 0; ; ) {
        const MdmsCriteria = { tenantId, schemaCode, filters, isActive: true, limit, offset };
        const batch = (await searchMDMSDataViaV2Api({ MdmsCriteria }))?.mdms || [];
        const fresh = batch.filter((row) => !seen.has(row.uniqueIdentifier));
        if (!fresh.length) return rows;
        fresh.forEach((row) => {
            seen.add(row.uniqueIdentifier);
            rows.push(row);
        });
        offset += batch.length;
    }
}

/** The value with the source campaign number replaced by the clone's wherever it appears, as a record's, flow's and page's project hold it. */
export function replaceCampaignNumber(value: unknown, from: CampaignNumber, to: CampaignNumber): unknown {
    if (value === from) return to;
    if (Array.isArray(value)) return value.map((item) => replaceCampaignNumber(item, from, to));
    if (value && typeof value === "object") {
        return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, replaceCampaignNumber(item, from, to)]));
    }
    return value;
}

/** Creates one row, trying again a configured number of times; a duplicate means an earlier try already saved it. */
export async function createMdmsRowWithRetry(
    tenantId: TenantId,
    schemaCode: MdmsSchemaCode,
    data: unknown,
    requestInfo: RequestInfo
): Promise<void> {
    const attempts = Math.max(1, config.values.appConfigCloneCreateAttempts || 1);
    const interval = config.values.appConfigCloneConfirmPollIntervalMs;
    for (let attempt = 1; ; attempt++) {
        try {
            await createMdmsData(tenantId, schemaCode, data, requestInfo);
            return;
        } catch (error) {
            if (/duplicate record|DUPLICATE_RECORD/i.test(error instanceof Error ? error.message : String(error))) return;
            if (attempt >= attempts) throw error;
            await sleep(interval);
        }
    }
}

/** Creates the clone's missing rows oldest first, so a search returns them in the source's order, which decides flows that share an order number; a row still refused is logged and the rest copied. */
export async function copyCampaignMdmsRows(
    tenantId: TenantId,
    schemaCode: MdmsSchemaCode,
    sourceRows: MdmsRow[],
    cloneRows: MdmsRow[],
    from: CampaignNumber,
    to: CampaignNumber,
    requestInfo: RequestInfo
): Promise<CopyResult> {
    const existing = new Set(cloneRows.map((row) => row.uniqueIdentifier));
    const failed: MdmsRow[] = [];
    let created = 0;
    for (const row of [...sourceRows].reverse()) {
        const uniqueIdentifier = row.uniqueIdentifier.split(from).join(to);
        if (!row.data || existing.has(uniqueIdentifier)) continue;
        try {
            await createMdmsRowWithRetry(tenantId, schemaCode, replaceCampaignNumber(row.data, from, to), requestInfo);
            existing.add(uniqueIdentifier);
            created++;
        } catch (error) {
            logger.error(`Clone ${to}: could not copy ${schemaCode} ${row.uniqueIdentifier} of ${from}`, error);
            failed.push(row);
        }
    }
    return { created, failed };
}

/** Waits until the clone's rows are searchable, as MDMS saves them later through Kafka; never throws, the copy goes on either way. */
export async function waitUntilSearchable(tenantId: TenantId, schemaCode: MdmsSchemaCode, to: CampaignNumber, expected: number): Promise<boolean> {
    const { appConfigCloneConfirmRetries: retries, appConfigCloneConfirmPollIntervalMs: interval } = config.values;
    for (let attempt = 1; attempt <= retries; attempt++) {
        try {
            if ((await searchAllMdmsRows(tenantId, schemaCode, { project: to })).length >= expected) return true;
        } catch (error) {
            logger.warn(`Clone ${to}: could not search ${schemaCode}`, error);
        }
        if (attempt < retries) await sleep(interval);
    }
    logger.error(`Clone ${to}: ${schemaCode} rows still not all searchable after ${retries} checks; its modules are copied anyway`);
    return false;
}

/** Copies the source's app configuration to its clone as it stands and returns every module the clone then has; all MDMS reads come before any write, so a failed read leaves the clone untouched. */
export async function copyAppConfigFromSource(
    tenantId: TenantId,
    from: CampaignNumber,
    to: CampaignNumber,
    requestInfo: RequestInfo
): Promise<AppModuleName[]> {
    const schemas = appConfigSchemas();
    const sourceModules = await searchAllMdmsRows(tenantId, schemas.modules, { project: from });
    if (!sourceModules.length) return [];
    const [sourcePages, sourceFlows, clonePages, cloneFlows, cloneModules] = await Promise.all([
        searchAllMdmsRows(tenantId, schemas.pages, { project: from }),
        searchAllMdmsRows(tenantId, schemas.flows, { project: from }),
        searchAllMdmsRows(tenantId, schemas.pages, { project: to }),
        searchAllMdmsRows(tenantId, schemas.flows, { project: to }),
        searchAllMdmsRows(tenantId, schemas.modules, { project: to }),
    ]);
    const pages = await copyCampaignMdmsRows(tenantId, schemas.pages, sourcePages, clonePages, from, to, requestInfo);
    const flows = await copyCampaignMdmsRows(tenantId, schemas.flows, sourceFlows, cloneFlows, from, to, requestInfo);
    if (pages.created) await waitUntilSearchable(tenantId, schemas.pages, to, clonePages.length + pages.created);
    if (flows.created) await waitUntilSearchable(tenantId, schemas.flows, to, cloneFlows.length + flows.created);
    const modules = await copyCampaignMdmsRows(tenantId, schemas.modules, sourceModules, cloneModules, from, to, requestInfo);
    logIncompleteModules(to, from, [...pages.failed, ...flows.failed, ...modules.failed]);
    logger.info(`Clone ${to}: copied ${modules.created}/${sourceModules.length} app modules, ${pages.created}/${sourcePages.length} editor pages, ${flows.created}/${sourceFlows.length} flow lists of ${from}`);
    return moduleNames([...cloneModules, ...sourceModules.filter((row) => !modules.failed.includes(row))]);
}

function logIncompleteModules(to: CampaignNumber, from: CampaignNumber, failed: MdmsRow[]): void {
    if (!failed.length) return;
    const names = new Set(failed.map((row) => String(row.data?.module ?? row.data?.name ?? row.uniqueIdentifier)));
    logger.error(`Clone ${to}: app modules left incomplete after copying ${from}: ${[...names].join(", ")}`);
}

function moduleNames(rows: MdmsRow[]): AppModuleName[] {
    const names = rows.map((row) => row.data?.name).filter((name): name is string => typeof name === "string" && name.length > 0);
    return [...new Set(names)].map((name) => name as AppModuleName);
}
