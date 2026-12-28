import configDefault from '../config';

const TIMEOUT_KEYS: Record<string, [string, number]> = {
  'generatedResource.downloadWaitTimeoutMs': ['GENERATED_RESOURCE_DOWNLOAD_WAIT_TIMEOUT_MS', 300000],
  'generatedResource.staleInProgressThresholdMs': ['GENERATED_RESOURCE_STALE_INPROGRESS_MS', 300000],
  'generatedResource.statusPollIntervalMs': ['GENERATED_RESOURCE_STATUS_POLL_INTERVAL_MS', 1000],
  'server.socketTimeoutMs': ['SERVER_SOCKET_TIMEOUT_MS', 480000],
  'server.requestTimeoutMs': ['SERVER_REQUEST_TIMEOUT_MS', 480000],
  'server.requestTimeoutMarginMs': ['SERVER_REQUEST_TIMEOUT_MARGIN_MS', 60000],
  'server.keepAliveTimeoutMs': ['SERVER_KEEP_ALIVE_TIMEOUT_MS', 90000],
  'server.headersTimeoutMs': ['SERVER_HEADERS_TIMEOUT_MS', 120000],
};

const readPath = (obj: any, path: string): unknown =>
  path.split('.').reduce((acc, key) => acc?.[key], obj);

const loadWith = (env: Record<string, string>) => {
  jest.resetModules();
  process.env = { ...originalEnv, ...env };
  // eslint-disable-next-line @typescript-eslint/no-var-requires
  return require('../config').default;
};

const originalEnv = process.env;

describe('configurable download and server timeouts', () => {
  afterEach(() => {
    process.env = originalEnv;
    jest.resetModules();
  });

  it.each(Object.entries(TIMEOUT_KEYS))('config.%s defaults to the documented value', (path, [, defaultValue]) => {
    expect(readPath(configDefault, path)).toBe(defaultValue);
  });

  it.each(Object.entries(TIMEOUT_KEYS))('config.%s reads %s from the environment', (path, [envVar]) => {
    expect(readPath(loadWith({ [envVar]: '1234' }), path)).toBe(1234);
  });

  it.each(['', 'abc', '0', '-5'])('falls back to defaults when env value is %p', (raw) => {
    const fresh = loadWith(Object.fromEntries(Object.values(TIMEOUT_KEYS).map(([envVar]) => [envVar, raw])));
    for (const [path, [, defaultValue]] of Object.entries(TIMEOUT_KEYS)) {
      expect(readPath(fresh, path)).toBe(defaultValue);
    }
  });
});

describe('bulk-mapping speed and reuse-scope settings', () => {
  afterEach(() => {
    process.env = originalEnv;
    jest.resetModules();
  });

  it('defaults keep today\'s behaviour', () => {
    const fresh = loadWith({});
    expect(fresh.generatedResource.campaignWideTypes).toEqual([]);
    expect(fresh.generatedResource.reusePerUserTypes).toEqual([]);
    expect(fresh.attendanceBulkMapping).toEqual({ roleSource: 'hrms', individualProfileSearchBatchSize: 100, individualProfileSearchConcurrency: 1 });
  });

  it('reads type lists, role source and individual search tuning from the environment', () => {
    const fresh = loadWith({
      GENERATED_RESOURCE_CAMPAIGN_WIDE_TYPES: ' attendanceRegisterUserBulkMapping , user ',
      GENERATED_RESOURCE_REUSE_PER_USER_TYPES: 'attendanceRegisterUserBulkMapping',
      BULK_MAPPING_ROLE_SOURCE: ' Compare ',
      INDIVIDUAL_PROFILE_SEARCH_BATCH_SIZE: '50',
      INDIVIDUAL_PROFILE_SEARCH_CONCURRENCY: '5',
    });
    expect(fresh.generatedResource.campaignWideTypes).toEqual(['attendanceRegisterUserBulkMapping', 'user']);
    expect(fresh.generatedResource.reusePerUserTypes).toEqual(['attendanceRegisterUserBulkMapping']);
    expect(fresh.attendanceBulkMapping).toEqual({ roleSource: 'compare', individualProfileSearchBatchSize: 50, individualProfileSearchConcurrency: 5 });
  });

  it.each(['', 'abc', '0', '-3'])('falls back to defaults for invalid value %p', (raw) => {
    const fresh = loadWith({ BULK_MAPPING_ROLE_SOURCE: raw, INDIVIDUAL_PROFILE_SEARCH_BATCH_SIZE: raw, INDIVIDUAL_PROFILE_SEARCH_CONCURRENCY: raw });
    expect(fresh.attendanceBulkMapping).toEqual({ roleSource: 'hrms', individualProfileSearchBatchSize: 100, individualProfileSearchConcurrency: 1 });
  });
});
