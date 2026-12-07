jest.mock('../utils/logger', () => ({
  logger: { info: jest.fn(), error: jest.fn(), warn: jest.fn(), debug: jest.fn() },
}));
jest.mock('../kafka/Producer', () => ({
  produceModifiedMessages: jest.fn().mockResolvedValue(undefined),
}));
jest.mock('../utils/timeUtils', () => ({
  sleep: jest.fn().mockResolvedValue(undefined),
}));
jest.mock('../api/coreApis', () => ({
  searchMDMSDataViaV2Api: jest.fn(),
  createMdmsData: jest.fn(),
}));
jest.mock('../config', () => ({
  __esModule: true,
  default: {
    values: {
      moduleName: 'HCM-ADMIN-CONSOLE',
      formConfigName: 'FormConfig',
      transformedFormConfigName: 'TransformedFormConfig',
      appFlowConfigName: 'AppFlowConfig',
      appConfigCloneSearchPageSize: 2,
      appConfigCloneCreateAttempts: 2,
      appConfigCloneConfirmRetries: 3,
      appConfigCloneConfirmPollIntervalMs: 1000,
    },
  },
}));

import { createMdmsData, searchMDMSDataViaV2Api } from '../api/coreApis';
import { logger } from '../utils/logger';
import { sleep } from '../utils/timeUtils';
import {
  appConfigSchemas,
  copyAppConfigFromSource,
  copyCampaignMdmsRows,
  createMdmsRowWithRetry,
  replaceProject,
  searchAllMdmsRows,
  swapOwnerInId,
  waitUntilSearchable,
} from '../utils/appConfigCloneUtils';
import { CampaignNumber, CampaignTemplateId, MdmsSchemaCode, TenantId } from '../config/models/brandedTypes';
import { RequestInfo } from '../config/models/requestInfoSchema';

type SearchResponse = Awaited<ReturnType<typeof searchMDMSDataViaV2Api>>;
type Row = SearchResponse['mdms'][number];
type Criteria = { MdmsCriteria: { schemaCode: string; filters: { project: string }; limit: number; offset: number } };

const search = jest.mocked(searchMDMSDataViaV2Api);
const create = jest.mocked(createMdmsData);
const TENANT = 'dev' as TenantId;
const SOURCE = 'CMP-2026-01-01-000001' as CampaignNumber;
const CLONE = 'CMP-2026-01-02-000002' as CampaignNumber;
const TEMPLATE = 'HOUSEHOLD' as CampaignTemplateId;
const REQUEST_INFO = {} as RequestInfo;
const S = 'S' as MdmsSchemaCode;
const PAGES = 'HCM-ADMIN-CONSOLE.TransformedFormConfig' as MdmsSchemaCode;
const FLOWS = 'HCM-ADMIN-CONSOLE.AppFlowConfig' as MdmsSchemaCode;
const MODULES = 'HCM-ADMIN-CONSOLE.FormConfig' as MdmsSchemaCode;

const row = (uniqueIdentifier: string, data: unknown): Row => ({ uniqueIdentifier, data } as Row);
const response = (rows: Row[]): SearchResponse => ({ mdms: rows } as SearchResponse);
const createdData = (schemaCode?: string): unknown[] =>
  create.mock.calls.filter((call) => !schemaCode || call[1] === schemaCode).map((call) => call[2]);

/** Serves rows by "schema|project" a page at a time, as MDMS does, never more than `cap` rows a page. */
function serve(rows: Record<string, Row[]>, cap = Infinity): void {
  search.mockImplementation(async (criteria) => {
    const c = (criteria as unknown as Criteria).MdmsCriteria;
    const all = rows[`${c.schemaCode}|${c.filters.project}`] || [];
    return response(all.slice(c.offset, c.offset + Math.min(c.limit, cap)));
  });
}

/** Rows the fake MDMS holds for the clone grow with every create, so searches after a create see it. */
function serveWithCreates(rows: Record<string, Row[]>): void {
  serve(rows);
  create.mockImplementation(async (_tenantId, schemaCode, data) => {
    const key = `${schemaCode}|${CLONE}`;
    rows[key] = [row(`${JSON.stringify(data)}`, data), ...(rows[key] || [])];
  });
}

describe('appConfigCloneUtils', () => {
  beforeEach(() => create.mockResolvedValue(undefined));
  afterEach(() => jest.clearAllMocks());

  describe('appConfigSchemas', () => {
    it('names the editor pages, flow lists and modules schemas from config', () => {
      expect(appConfigSchemas()).toEqual({ pages: PAGES, flows: FLOWS, modules: MODULES });
    });
  });

  describe('searchAllMdmsRows', () => {
    it('reads every page until an empty one', async () => {
      serve({ 'S|P': [row('a', {}), row('b', {}), row('c', {})] });
      const rows = await searchAllMdmsRows(TENANT, S, { project: 'P' });
      expect(rows.map((r) => r.uniqueIdentifier)).toEqual(['a', 'b', 'c']);
    });

    it('sends the tenant, filters, active flag, page size and offset', async () => {
      serve({});
      await searchAllMdmsRows(TENANT, S, { project: 'P' });
      expect(search).toHaveBeenCalledWith({
        MdmsCriteria: { tenantId: TENANT, schemaCode: S, filters: { project: 'P' }, isActive: true, limit: 2, offset: 0 },
      });
    });

    it('returns no rows when nothing matches', async () => {
      serve({});
      await expect(searchAllMdmsRows(TENANT, S, { project: 'P' })).resolves.toEqual([]);
    });

    it('keeps reading when MDMS returns fewer rows than asked for', async () => {
      serve({ 'S|P': [row('a', {}), row('b', {}), row('c', {})] }, 1);
      const rows = await searchAllMdmsRows(TENANT, S, { project: 'P' });
      expect(rows.map((r) => r.uniqueIdentifier)).toEqual(['a', 'b', 'c']);
    });

    it('stops when a page repeats rows already read', async () => {
      search.mockResolvedValue(response([row('a', {}), row('b', {})]));
      const rows = await searchAllMdmsRows(TENANT, S, { project: 'P' });
      expect(rows.map((r) => r.uniqueIdentifier)).toEqual(['a', 'b']);
      expect(search).toHaveBeenCalledTimes(2);
    });

    it('fails when the search fails', async () => {
      search.mockRejectedValue(new Error('MDMS down'));
      await expect(searchAllMdmsRows(TENANT, S, { project: 'P' })).rejects.toThrow('MDMS down');
    });
  });

  describe('replaceProject', () => {
    it('replaces the project of the record, its flows and their pages', () => {
      const value = { project: SOURCE, flows: [{ project: SOURCE, pages: [{ project: SOURCE }] }] };
      expect(replaceProject(value, SOURCE, CLONE)).toEqual({ project: CLONE, flows: [{ project: CLONE, pages: [{ project: CLONE }] }] });
    });

    it('leaves a value that equals the source but is not a project', () => {
      const value = { project: TEMPLATE, flow: TEMPLATE, flows: [{ name: TEMPLATE, project: TEMPLATE }] };
      expect(replaceProject(value, TEMPLATE, CLONE)).toEqual({ project: CLONE, flow: TEMPLATE, flows: [{ name: TEMPLATE, project: CLONE }] });
    });

    it('leaves a project that belongs to someone else', () => {
      expect(replaceProject({ project: 'OTHER' }, SOURCE, CLONE)).toEqual({ project: 'OTHER' });
    });

    it('leaves every other value as it is', () => {
      const value = { label: `hcm-registration-${SOURCE}`, order: 12, isSelected: false, version: 3, empty: null, list: ['x'] };
      expect(replaceProject(value, SOURCE, CLONE)).toEqual(value);
    });

    it('does not change the value it was given', () => {
      const value = { project: SOURCE };
      replaceProject(value, SOURCE, CLONE);
      expect(value.project).toBe(SOURCE);
    });
  });

  describe('swapOwnerInId', () => {
    it('swaps the part of the id that is the source', () => {
      expect(swapOwnerInId(`F.P.${SOURCE}.REGISTRATION`, SOURCE, CLONE)).toBe(`F.P.${CLONE}.REGISTRATION`);
    });

    it('also swaps a flow part named exactly like the source', () => {
      expect(swapOwnerInId(`HOUSEHOLD.beneficiaryDetails.${TEMPLATE}.REGISTRATION`, TEMPLATE, CLONE)).toBe(`${CLONE}.beneficiaryDetails.${CLONE}.REGISTRATION`);
    });

    it('leaves an id where the source is only part of a word', () => {
      expect(swapOwnerInId('REGISTRATION.TPL-A-CAMPAIGN', 'TPL-A' as CampaignTemplateId, CLONE)).toBe('REGISTRATION.TPL-A-CAMPAIGN');
    });
  });

  describe('createMdmsRowWithRetry', () => {
    it('creates the row with the tenant, schema and request info', async () => {
      await createMdmsRowWithRetry(TENANT, S, { a: 1 }, REQUEST_INFO);
      expect(create).toHaveBeenCalledWith(TENANT, S, { a: 1 }, REQUEST_INFO);
    });

    it('tries again after the configured wait when MDMS refuses', async () => {
      create.mockRejectedValueOnce(new Error('timeout'));
      await createMdmsRowWithRetry(TENANT, S, {}, REQUEST_INFO);
      expect(create).toHaveBeenCalledTimes(2);
      expect(sleep).toHaveBeenCalledWith(1000);
    });

    it('fails after the configured number of attempts', async () => {
      create.mockRejectedValue(new Error('refused'));
      await expect(createMdmsRowWithRetry(TENANT, S, {}, REQUEST_INFO)).rejects.toThrow('refused');
      expect(create).toHaveBeenCalledTimes(2);
    });

    it('tries once when the attempts setting is not a number', async () => {
      const values = (jest.requireMock('../config') as { default: { values: Record<string, unknown> } }).default.values;
      values.appConfigCloneCreateAttempts = NaN;
      try {
        create.mockRejectedValue(new Error('refused'));
        await expect(createMdmsRowWithRetry(TENANT, S, {}, REQUEST_INFO)).rejects.toThrow('refused');
        expect(create).toHaveBeenCalledTimes(1);
      } finally {
        values.appConfigCloneCreateAttempts = 2;
      }
    });

    it('treats a duplicate as already saved', async () => {
      create.mockRejectedValue(new Error('Duplicate record'));
      await expect(createMdmsRowWithRetry(TENANT, S, {}, REQUEST_INFO)).resolves.toBeUndefined();
      expect(create).toHaveBeenCalledTimes(1);
    });

    it('treats the duplicate error code as already saved', async () => {
      create.mockRejectedValue(new Error('DUPLICATE_RECORD'));
      await expect(createMdmsRowWithRetry(TENANT, S, {}, REQUEST_INFO)).resolves.toBeUndefined();
    });
  });

  describe('copyCampaignMdmsRows', () => {
    const newestFirst = [
      row(`p3.${SOURCE}`, { page: 'p3', project: SOURCE }),
      row(`p2.${SOURCE}`, { page: 'p2', project: SOURCE }),
      row(`p1.${SOURCE}`, { page: 'p1', project: SOURCE }),
    ];
    const refuse = (page: string): void => {
      create.mockImplementation(async (_t, _s, data) => {
        if ((data as { page: string }).page === page) throw new Error('refused');
      });
    };

    it('creates the rows oldest first with the clone number', async () => {
      await expect(copyCampaignMdmsRows(TENANT, S, newestFirst, [], SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual({ created: 3, failed: [] });
      expect(createdData()).toEqual([
        { page: 'p1', project: CLONE },
        { page: 'p2', project: CLONE },
        { page: 'p3', project: CLONE },
      ]);
    });

    it('skips rows the clone already has', async () => {
      const clone = [row(`p2.${CLONE}`, { page: 'p2', project: CLONE })];
      await expect(copyCampaignMdmsRows(TENANT, S, newestFirst, clone, SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual({ created: 2, failed: [] });
      expect(createdData()).toEqual([{ page: 'p1', project: CLONE }, { page: 'p3', project: CLONE }]);
    });

    it('skips rows without data', async () => {
      await expect(copyCampaignMdmsRows(TENANT, S, [row(`p1.${SOURCE}`, undefined)], [], SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual({ created: 0, failed: [] });
      expect(create).not.toHaveBeenCalled();
    });

    it('creates nothing for an empty source', async () => {
      await expect(copyCampaignMdmsRows(TENANT, S, [], [], SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual({ created: 0, failed: [] });
      expect(create).not.toHaveBeenCalled();
    });

    it('copies a row MDMS refuses once on the next attempt', async () => {
      create.mockRejectedValueOnce(new Error('timeout'));
      await expect(copyCampaignMdmsRows(TENANT, S, newestFirst, [], SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual({ created: 3, failed: [] });
    });

    it('copies the other rows when MDMS keeps refusing one', async () => {
      refuse('p2');
      const result = await copyCampaignMdmsRows(TENANT, S, newestFirst, [], SOURCE, CLONE, REQUEST_INFO);
      expect(result).toEqual({ created: 2, failed: [newestFirst[1]] });
    });

    it('treats a row the target already has as saved when a flow shares the template id', async () => {
      const source = [row(`HOUSEHOLD.P.${TEMPLATE}.REGISTRATION`, { flow: 'HOUSEHOLD', page: 'P', module: 'REGISTRATION', project: TEMPLATE })];
      const target = [row(`HOUSEHOLD.P.${CLONE}.REGISTRATION`, { flow: 'HOUSEHOLD', page: 'P', module: 'REGISTRATION', project: CLONE })];
      create.mockRejectedValue(new Error('Duplicate record'));
      await expect(copyCampaignMdmsRows(TENANT, S, source, target, TEMPLATE, CLONE, REQUEST_INFO)).resolves.toEqual({ created: 1, failed: [] });
      expect(createdData()).toEqual([{ flow: 'HOUSEHOLD', page: 'P', module: 'REGISTRATION', project: CLONE }]);
    });

    it('logs the refused row with both campaign numbers', async () => {
      refuse('p1');
      await copyCampaignMdmsRows(TENANT, S, newestFirst, [], SOURCE, CLONE, REQUEST_INFO);
      expect(jest.mocked(logger.error)).toHaveBeenCalledWith(`App config of ${CLONE}: could not copy S p1.${SOURCE} from ${SOURCE}`, expect.any(Error));
    });
  });

  describe('waitUntilSearchable', () => {
    it('returns as soon as the rows are searchable', async () => {
      serve({ [`S|${CLONE}`]: [row('a', {}), row('b', {})] });
      await expect(waitUntilSearchable(TENANT, S, CLONE, 2)).resolves.toBe(true);
      expect(sleep).not.toHaveBeenCalled();
    });

    it('checks again after the configured wait', async () => {
      search
        .mockResolvedValueOnce(response([]))
        .mockResolvedValueOnce(response([row('a', {})]))
        .mockResolvedValueOnce(response([]));
      await expect(waitUntilSearchable(TENANT, S, CLONE, 1)).resolves.toBe(true);
      expect(sleep).toHaveBeenCalledWith(1000);
    });

    it('gives up after the configured number of checks', async () => {
      serve({});
      await expect(waitUntilSearchable(TENANT, S, CLONE, 1)).resolves.toBe(false);
      expect(sleep).toHaveBeenCalledTimes(2);
    });

    it('logs an error naming the clone when it gives up', async () => {
      serve({});
      await waitUntilSearchable(TENANT, S, CLONE, 1);
      expect(jest.mocked(logger.error)).toHaveBeenCalledWith(`App config of ${CLONE}: S rows still not all searchable after 3 checks; its modules are copied anyway`);
    });

    it('does not fail when a check fails', async () => {
      search.mockRejectedValue(new Error('MDMS down'));
      await expect(waitUntilSearchable(TENANT, S, CLONE, 1)).resolves.toBe(false);
    });
  });

  describe('copyAppConfigFromSource', () => {
    const source = (): Record<string, Row[]> => ({
      [`${MODULES}|${SOURCE}`]: [
        row(`REGISTRATION.${SOURCE}`, { name: 'REGISTRATION', project: SOURCE, isSelected: true, version: 3, flows: [] }),
        row(`COMPLAINTS.${SOURCE}`, { name: 'COMPLAINTS', project: SOURCE, isSelected: false, version: 1, flows: [] }),
      ],
      [`${PAGES}|${SOURCE}`]: [row(`F.P.${SOURCE}.REGISTRATION`, { flow: 'F', page: 'P', module: 'REGISTRATION', project: SOURCE })],
      [`${FLOWS}|${SOURCE}`]: [
        row(`${SOURCE}.REGISTRATION`, { name: 'REGISTRATION', project: SOURCE, flows: [{ name: 'F', order: 1, category: 'REG', project: SOURCE }] }),
      ],
    });

    it('returns no modules and copies nothing when the source has no app configuration', async () => {
      serve({});
      await expect(copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual([]);
      expect(create).not.toHaveBeenCalled();
    });

    it('returns the modules the clone then has', async () => {
      serveWithCreates(source());
      await expect(copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual(['REGISTRATION', 'COMPLAINTS']);
    });

    it('counts a module the clone already had', async () => {
      const rows = source();
      rows[`${MODULES}|${CLONE}`] = [row(`LQA.${CLONE}`, { name: 'LQA', project: CLONE })];
      serveWithCreates(rows);
      await expect(copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual(['LQA', 'REGISTRATION', 'COMPLAINTS']);
    });

    it('leaves out a module MDMS keeps refusing', async () => {
      serveWithCreates(source());
      const fake = create.getMockImplementation();
      create.mockImplementation(async (tenantId, schemaCode, data, requestInfo) => {
        if (schemaCode === MODULES && (data as { name: string }).name === 'COMPLAINTS') throw new Error('refused');
        return fake?.(tenantId, schemaCode, data, requestInfo);
      });
      await expect(copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO)).resolves.toEqual(['REGISTRATION']);
    });

    it('logs the modules left incomplete', async () => {
      serveWithCreates(source());
      create.mockRejectedValue(new Error('refused'));
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      expect(jest.mocked(logger.error)).toHaveBeenCalledWith(
        `App config of ${CLONE}: app modules left incomplete after copying from ${SOURCE}: REGISTRATION, COMPLAINTS`);
    });

    it('copies the editor pages and flow lists before the modules', async () => {
      serveWithCreates(source());
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      expect(create.mock.calls.map((call) => call[1])).toEqual([PAGES, FLOWS, MODULES, MODULES]);
    });

    it('waits for the editor rows to be searchable before copying the modules', async () => {
      serveWithCreates(source());
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      const firstModuleCreate = create.mock.invocationCallOrder[2];
      const cloneSearches = search.mock.calls
        .map((call, index) => ({ c: (call[0] as unknown as Criteria).MdmsCriteria, order: search.mock.invocationCallOrder[index] }))
        .filter(({ c, order }) => c.filters.project === CLONE && c.schemaCode !== MODULES && order > create.mock.invocationCallOrder[0]);
      expect(cloneSearches.length).toBeGreaterThan(0);
      expect(cloneSearches.every(({ order }) => order < firstModuleCreate)).toBe(true);
    });

    it('keeps each module as the source has it, switched-off modules included', async () => {
      serveWithCreates(source());
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      expect(createdData(MODULES)).toEqual([
        { name: 'COMPLAINTS', project: CLONE, isSelected: false, version: 1, flows: [] },
        { name: 'REGISTRATION', project: CLONE, isSelected: true, version: 3, flows: [] },
      ]);
    });

    it('keeps the flow list order and categories', async () => {
      serveWithCreates(source());
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      expect(createdData(FLOWS)).toEqual([
        { name: 'REGISTRATION', project: CLONE, flows: [{ name: 'F', order: 1, category: 'REG', project: CLONE }] },
      ]);
    });

    it('copies nothing again for a clone that already has the configuration', async () => {
      const rows = source();
      serveWithCreates(rows);
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      create.mockClear();
      rows[`${PAGES}|${CLONE}`] = [row(`F.P.${CLONE}.REGISTRATION`, {})];
      rows[`${FLOWS}|${CLONE}`] = [row(`${CLONE}.REGISTRATION`, {})];
      rows[`${MODULES}|${CLONE}`] = [row(`REGISTRATION.${CLONE}`, {}), row(`COMPLAINTS.${CLONE}`, {})];
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      expect(create).not.toHaveBeenCalled();
    });

    it('still copies the modules when an editor row is refused', async () => {
      serveWithCreates(source());
      const fake = create.getMockImplementation();
      create.mockImplementation(async (tenantId, schemaCode, data, requestInfo) => {
        if (schemaCode === PAGES) throw new Error('refused');
        return fake?.(tenantId, schemaCode, data, requestInfo);
      });
      await copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO);
      expect(create.mock.calls.filter((call) => call[1] === MODULES)).toHaveLength(2);
    });

    it('copies the app configuration of a template, changing only its project', async () => {
      serveWithCreates({
        [`${MODULES}|${TEMPLATE}`]: [row(`REGISTRATION.${TEMPLATE}`, { name: 'REGISTRATION', project: TEMPLATE, version: 2, flows: [{ name: 'HOUSEHOLD', project: TEMPLATE }] })],
        [`${PAGES}|${TEMPLATE}`]: [row(`HOUSEHOLD.P.${TEMPLATE}.REGISTRATION`, { flow: 'HOUSEHOLD', page: 'P', module: 'REGISTRATION', project: TEMPLATE })],
        [`${FLOWS}|${TEMPLATE}`]: [row(`${TEMPLATE}.REGISTRATION`, { name: 'REGISTRATION', project: TEMPLATE, flows: [{ name: 'HOUSEHOLD', order: 1, category: 'REG', project: TEMPLATE }] })],
      });
      await expect(copyAppConfigFromSource(TENANT, TEMPLATE, CLONE, REQUEST_INFO)).resolves.toEqual(['REGISTRATION']);
      expect(createdData()).toEqual([
        { flow: 'HOUSEHOLD', page: 'P', module: 'REGISTRATION', project: CLONE },
        { name: 'REGISTRATION', project: CLONE, flows: [{ name: 'HOUSEHOLD', order: 1, category: 'REG', project: CLONE }] },
        { name: 'REGISTRATION', project: CLONE, version: 2, flows: [{ name: 'HOUSEHOLD', project: CLONE }] },
      ]);
    });

    it('writes nothing when a read fails', async () => {
      const rows = source();
      search.mockImplementation(async (criteria) => {
        const c = (criteria as unknown as Criteria).MdmsCriteria;
        if (c.schemaCode === FLOWS) throw new Error('MDMS down');
        return response((rows[`${c.schemaCode}|${c.filters.project}`] || []).slice(c.offset, c.offset + c.limit));
      });
      await expect(copyAppConfigFromSource(TENANT, SOURCE, CLONE, REQUEST_INFO)).rejects.toThrow('MDMS down');
      expect(create).not.toHaveBeenCalled();
    });
  });
});
