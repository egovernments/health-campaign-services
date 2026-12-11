jest.mock('../utils/logger', () => ({
  logger: { info: jest.fn(), error: jest.fn(), warn: jest.fn(), debug: jest.fn() },
  getFormattedStringForDebug: jest.fn(),
}));
jest.mock('../kafka/Producer', () => ({
  produceModifiedMessages: jest.fn().mockResolvedValue(undefined),
}));
jest.mock('../utils/request', () => ({ httpRequest: jest.fn(), defaultheader: jest.fn() }));
jest.mock('../utils/db', () => ({ executeQuery: jest.fn(), getTableName: jest.fn() }));
jest.mock('../utils/timeUtils', () => ({ sleep: jest.fn().mockResolvedValue(undefined) }));
jest.mock('../config', () => {
  const actual = jest.requireActual('../config').default;
  return { __esModule: true, default: { ...actual, values: { ...actual.values, appConfigCloneConfirmRetries: 2, appConfigCloneCreateAttempts: 2 } } };
});
jest.mock('../api/coreApis', () => ({
  ...jest.requireActual('../api/coreApis'),
  searchMDMSDataViaV2Api: jest.fn(),
  createMdmsData: jest.fn(),
}));
jest.mock('../controllers/localisationController/localisation.controller', () => ({
  __esModule: true,
  default: { getInstance: jest.fn() },
}));

import { createMdmsData, searchMDMSDataViaV2Api } from '../api/coreApis';
import Localisation from '../controllers/localisationController/localisation.controller';
import { logger } from '../utils/logger';
import { processAppConfig } from '../utils/campaignUtils';

type SearchResponse = Awaited<ReturnType<typeof searchMDMSDataViaV2Api>>;
type Row = SearchResponse['mdms'][number];
type Criteria = { MdmsCriteria: { schemaCode: string; filters?: Record<string, string>; limit?: number; offset?: number } };
type Stored = { schemaCode: string; uniqueIdentifier: string; data: Record<string, unknown> };

const search = jest.mocked(searchMDMSDataViaV2Api);
const create = jest.mocked(createMdmsData);
const SOURCE = 'CMP-2026-01-01-000001';
const CLONE = 'CMP-2026-01-02-000002';
const REQUEST_INFO = { userInfo: { uuid: 'user-1' } };
const MODULES = 'HCM-ADMIN-CONSOLE.FormConfig';
const TEMPLATES = 'HCM-ADMIN-CONSOLE.FormConfigTemplate';
const PAGES = 'HCM-ADMIN-CONSOLE.TransformedFormConfig';
const FLOWS = 'HCM-ADMIN-CONSOLE.AppFlowConfig';

const localisation = {
  getLocalizationResponseMessages: jest.fn(),
  createLocalisation: jest.fn(),
};
let store: Stored[] = [];

/** A fake MDMS: newest first, filters on data fields, page by limit and offset; creates are searchable at once. */
function useFakeMdms(rows: Stored[]): void {
  store = [...rows];
  search.mockImplementation(async (criteria) => {
    const c = (criteria as unknown as Criteria).MdmsCriteria;
    const hits = store.filter((r) => r.schemaCode === c.schemaCode && Object.entries(c.filters || {}).every(([k, v]) => r.data[k] === v));
    const offset = c.offset || 0;
    return { mdms: hits.slice(offset, offset + (c.limit || 10)).map((r) => ({ uniqueIdentifier: r.uniqueIdentifier, data: r.data } as Row)) } as SearchResponse;
  });
  create.mockImplementation(async (_tenantId, schemaCode, data) => {
    store.unshift({ schemaCode, uniqueIdentifier: `${schemaCode}:${JSON.stringify(data)}`, data: data as Record<string, unknown> });
  });
}

const stateInfo: Stored = { schemaCode: 'common-masters.StateInfo', uniqueIdentifier: 'dev', data: { languages: [{ value: 'en_IN' }] } };
const sourceConfig = (name = 'REGISTRATION'): Stored[] => [
  { schemaCode: MODULES, uniqueIdentifier: `${name}.${SOURCE}`, data: { name, project: SOURCE, isSelected: true, version: 2, flows: [] } },
  { schemaCode: PAGES, uniqueIdentifier: `F.P.${SOURCE}.${name}`, data: { flow: 'F', page: 'P', module: name, project: SOURCE } },
  { schemaCode: FLOWS, uniqueIdentifier: `${SOURCE}.${name}`, data: { name, project: SOURCE, flows: [{ name: 'F', order: 1, category: 'REG' }] } },
];
const template = (name = 'REGISTRATION'): Stored => ({
  schemaCode: TEMPLATES, uniqueIdentifier: `${name}.Bednet`, data: { name, project: 'Bednet', version: 1, flows: [] },
});

const campaign = (extra: Record<string, unknown> = {}): Record<string, unknown> => ({
  tenantId: 'dev', campaignNumber: CLONE, projectType: 'Bednet', ...extra,
});
const cloneOfSource = (): Record<string, unknown> => campaign({ additionalDetails: { cloneFrom: SOURCE } });
const createdModules = (): Record<string, unknown>[] =>
  create.mock.calls.filter((call) => call[1] === MODULES).map((call) => call[2] as Record<string, unknown>);
const fromTemplate = (name: string): Record<string, unknown> => ({ name, project: CLONE, version: 1, flows: [], isSelected: true });
const fromSource = (name: string): Record<string, unknown> => ({ name, project: CLONE, isSelected: true, version: 2, flows: [] });

describe('processAppConfig', () => {
  beforeEach(() => {
    jest.mocked(Localisation.getInstance).mockReturnValue(localisation as unknown as Localisation);
    localisation.getLocalizationResponseMessages.mockResolvedValue([{ code: 'K', message: 'M', module: 'x', locale: 'en_IN' }]);
    localisation.createLocalisation.mockResolvedValue(undefined);
  });
  afterEach(() => jest.clearAllMocks());

  describe('a new campaign', () => {
    it('gets the app configuration of its campaign type', async () => {
      useFakeMdms([stateInfo, template()]);
      await processAppConfig(campaign(), REQUEST_INFO);
      expect(createdModules()).toEqual([fromTemplate('REGISTRATION')]);
    });
  });

  describe('an update of a running campaign', () => {
    it('keeps its app configuration', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      await processAppConfig(campaign({ parentId: 'parent-1', additionalDetails: { cloneFrom: SOURCE } }), REQUEST_INFO);
      expect(search).not.toHaveBeenCalled();
      expect(create).not.toHaveBeenCalled();
    });
  });

  describe('a clone', () => {
    it('gets the source app configuration as it stands', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(createdModules()).toEqual([fromSource('REGISTRATION')]);
    });

    it('gets the source editor pages and flow list before the modules', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(create.mock.calls.map((call) => call[1])).toEqual([PAGES, FLOWS, MODULES]);
    });

    it('also gets the template modules the source does not have', async () => {
      useFakeMdms([stateInfo, template(), template('OUTSIDEHOUSEHOLD'), ...sourceConfig()]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(createdModules()).toEqual([fromSource('REGISTRATION'), fromTemplate('OUTSIDEHOUSEHOLD')]);
    });

    it('gets the base screen text of a template module the source does not have', async () => {
      useFakeMdms([stateInfo, template(), template('OUTSIDEHOUSEHOLD'), ...sourceConfig()]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(localisation.getLocalizationResponseMessages).toHaveBeenCalledWith('hcm-base-outsidehousehold-bednet', 'en_IN', 'dev');
    });

    it('gets the source screen text', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(localisation.getLocalizationResponseMessages).toHaveBeenCalledWith(`hcm-registration-${SOURCE}`, 'en_IN', 'dev');
      expect(localisation.createLocalisation.mock.calls[0][0]).toEqual([{ code: 'K', message: 'M', module: `hcm-registration-${CLONE}`, locale: 'en_IN' }]);
    });

    it('gets the screen text under both keys of a module name with underscores', async () => {
      useFakeMdms([stateInfo, ...sourceConfig('HOUSE_HOLD')]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(localisation.getLocalizationResponseMessages.mock.calls.map((call) => call[0])).toEqual([
        `hcm-house_hold-${SOURCE}`,
        `hcm-household-${SOURCE}`,
      ]);
    });

    it('gets a module from the template when MDMS keeps refusing its copy', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      const fake = create.getMockImplementation();
      create.mockImplementation(async (tenantId, schemaCode, data, requestInfo) => {
        if (schemaCode === MODULES && (data as { version: number }).version === 2) throw new Error('refused');
        return fake?.(tenantId, schemaCode, data, requestInfo);
      });
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(store.filter((r) => r.schemaCode === MODULES && r.data.project === CLONE).map((r) => r.data)).toEqual([fromTemplate('REGISTRATION')]);
    });

    it('gets the campaign type template when the source has no app configuration', async () => {
      useFakeMdms([stateInfo, template()]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(createdModules()).toEqual([fromTemplate('REGISTRATION')]);
    });

    it('gets the campaign type template when the source cannot be read', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      const fake = search.getMockImplementation();
      search.mockImplementation(async (criteria) => {
        if ((criteria as unknown as Criteria).MdmsCriteria.schemaCode === FLOWS) throw new Error('MDMS down');
        return fake ? fake(criteria) : ({ mdms: [] } as unknown as SearchResponse);
      });
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(createdModules()).toEqual([fromTemplate('REGISTRATION')]);
    });

    it('logs why the template was used when the source cannot be read', async () => {
      useFakeMdms([stateInfo, template()]);
      const fake = search.getMockImplementation();
      search.mockImplementation(async (criteria) => {
        if ((criteria as unknown as Criteria).MdmsCriteria.schemaCode === MODULES) throw new Error('MDMS down');
        return fake ? fake(criteria) : ({ mdms: [] } as unknown as SearchResponse);
      });
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(jest.mocked(logger.error)).toHaveBeenCalledWith(
        `Clone ${CLONE}: could not read the app configuration of ${SOURCE}; using the campaign type's`, expect.any(Error));
    });

    it('writes nothing when the languages cannot be read', async () => {
      useFakeMdms([template(), ...sourceConfig()]);
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(create).not.toHaveBeenCalled();
      expect(jest.mocked(logger.error)).toHaveBeenCalledWith('Error while processing app config', expect.any(Error));
    });

    it('keeps the copied modules when copying the screen text fails', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      localisation.createLocalisation.mockRejectedValue(new Error('localization down'));
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(createdModules()).toEqual([fromSource('REGISTRATION')]);
      expect(jest.mocked(logger.error)).toHaveBeenCalledWith('Error while processing app config', expect.any(Error));
    });

    it('gets the source screen text when the template cannot be read', async () => {
      useFakeMdms([stateInfo, template(), template('OUTSIDEHOUSEHOLD'), ...sourceConfig()]);
      const fake = search.getMockImplementation();
      search.mockImplementation(async (criteria) => {
        if ((criteria as unknown as Criteria).MdmsCriteria.schemaCode === TEMPLATES) throw new Error('MDMS down');
        return fake ? fake(criteria) : ({ mdms: [] } as unknown as SearchResponse);
      });
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(localisation.createLocalisation.mock.calls[0][0]).toEqual([{ code: 'K', message: 'M', module: `hcm-registration-${CLONE}`, locale: 'en_IN' }]);
    });

    it('keeps the copied modules when the template cannot be read', async () => {
      useFakeMdms([stateInfo, template(), template('OUTSIDEHOUSEHOLD'), ...sourceConfig()]);
      const fake = search.getMockImplementation();
      search.mockImplementation(async (criteria) => {
        if ((criteria as unknown as Criteria).MdmsCriteria.schemaCode === TEMPLATES) throw new Error('MDMS down');
        return fake ? fake(criteria) : ({ mdms: [] } as unknown as SearchResponse);
      });
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(createdModules()).toEqual([fromSource('REGISTRATION')]);
    });

    it('gets the source screen text when a template module cannot be created', async () => {
      useFakeMdms([stateInfo, template(), template('OUTSIDEHOUSEHOLD'), ...sourceConfig()]);
      const fake = create.getMockImplementation();
      create.mockImplementation(async (tenantId, schemaCode, data, requestInfo) => {
        if (schemaCode === MODULES && (data as { name: string }).name === 'OUTSIDEHOUSEHOLD') throw new Error('refused');
        return fake?.(tenantId, schemaCode, data, requestInfo);
      });
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(localisation.getLocalizationResponseMessages).toHaveBeenCalledWith(`hcm-registration-${SOURCE}`, 'en_IN', 'dev');
      expect(localisation.createLocalisation.mock.calls.map((call) => call[0])).toContainEqual(
        [{ code: 'K', message: 'M', module: `hcm-registration-${CLONE}`, locale: 'en_IN' }]);
    });

    it('logs why the template modules were not added', async () => {
      useFakeMdms([stateInfo, template(), template('OUTSIDEHOUSEHOLD'), ...sourceConfig()]);
      const fake = search.getMockImplementation();
      search.mockImplementation(async (criteria) => {
        if ((criteria as unknown as Criteria).MdmsCriteria.schemaCode === TEMPLATES) throw new Error('MDMS down');
        return fake ? fake(criteria) : ({ mdms: [] } as unknown as SearchResponse);
      });
      await processAppConfig(cloneOfSource(), REQUEST_INFO);
      expect(jest.mocked(logger.error)).toHaveBeenCalledWith(
        `Clone ${CLONE}: could not add the Bednet template modules; copying the source's screen text anyway`, expect.any(Error));
    });

    it('is not copied when the source number is not text', async () => {
      useFakeMdms([stateInfo, template(), ...sourceConfig()]);
      await processAppConfig(campaign({ additionalDetails: { cloneFrom: 42 } }), REQUEST_INFO);
      expect(createdModules()).toEqual([fromTemplate('REGISTRATION')]);
    });
  });
});
