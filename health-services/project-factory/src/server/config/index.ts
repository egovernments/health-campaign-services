const HOST = process.env.EGOV_HOST ||
  "https://unified-dev.digit.org/";
if (!HOST) {
  console.log("You need to set the HOST variable");
  process.exit(1);
}

// Application configuration
// A sibling endpoint of a configured path: same service prefix and version, last segment replaced
// (e.g. <prefix>/facility/v1/_search -> <prefix>/facility/v1/_update), so it follows the path each environment configures
const siblingPath = (path: string, lastSegment: string): string => path.replace(/[^/]*$/, lastSegment);

const config = {
  batchSize: process.env.BATCH_SIZE ? parseInt(process.env.BATCH_SIZE, 10) : 100,
  cacheTime: 300,
  isProduction: process.env ? true : false,
  token: "",
  enableDynamicTemplateFor: process.env.ENABLE_DYNAMIC_TEMPLATE_FOR || "",
  prefixForMicroplanCampaigns: "MP",
  appTimezone: process.env.APP_TIMEZONE || "UTC",
  excludeHierarchyTypeFromBoundaryCodes: (process.env.EXCLUDE_HIERARCHY_TYPE_FROM_BOUNDARY_CODES === "true") || false,
  excludeBoundaryNameAtLastFromBoundaryCodes: (process.env.EXCLUDE_BOUNDARY_NAME_AT_LAST_FROM_BOUNDARY_CODES === "true") || false,
  isEnvironmentCentralInstance: process.env.IS_ENVIRONMENT_CENTRAL_INSTANCE === "true",
  kafkaConsumerTopicPrefix: process.env.KAFKA_CONSUMER_TOPIC_PREFIX || "",
  centralInstanceTenantIds: process.env.CENTRAL_INSTANCE_TENANT_IDS || "",
  masterNameForSplitBoundariesOn: "HierarchySchema",
  basesecret: process.env.BASE_SECRET,
      // Boundary configuration
    boundary: {
    boundaryCode: process.env.BOUNDARY_CODE_HEADER_NAME || "HCM_ADMIN_CONSOLE_BOUNDARY_CODE",
    boundaryCodeMandatory: 'HCM_ADMIN_CONSOLE_BOUNDARY_CODE_MANDATORY',
    boundaryCodeMandatoryForMicroplanFacility: process.env.BOUNDARY_CODE_HEADER_NAME_FACILITY_MICROPLAN || "HCM_ADMIN_CONSOLE_RESIDING_BOUNDARY_CODE_MICROPLAN",
    boundaryCodeOld: "HCM_ADMIN_CONSOLE_BOUNDARY_CODE_OLD",
    boundaryTab: process.env.BOUNDARY_TAB_NAME || "HCM_ADMIN_CONSOLE_BOUNDARY_DATA",

    numberOfBoundaryDataOnWhichWeSplit: process.env.SPLIT_BOUNDARIES_ON_LENGTH || "2",

    mappingPersistBatchSize: process.env.BOUNDARY_MAPPING_PERSIST_BATCH_SIZE ? parseInt(process.env.BOUNDARY_MAPPING_PERSIST_BATCH_SIZE, 10) : 100,

    persistBatchSize: process.env.BOUNDARY_PERSIST_BATCH_SIZE ? parseInt(process.env.BOUNDARY_PERSIST_BATCH_SIZE, 10) : 100,
    syncRetryDelayMs: process.env.BOUNDARY_SYNC_RETRY_DELAY_MS ? parseInt(process.env.BOUNDARY_SYNC_RETRY_DELAY_MS, 10) : 4000,
  },
      // Project configuration
    project: {

    creationBatchSize: process.env.PROJECT_CREATION_BATCH_SIZE ? parseInt(process.env.PROJECT_CREATION_BATCH_SIZE, 10) : 100,
    bulkCreateChunkSize: process.env.PROJECT_BULK_CREATE_CHUNK_SIZE ? parseInt(process.env.PROJECT_BULK_CREATE_CHUNK_SIZE, 10) : 0,

    bulkCreateConcurrency: process.env.PROJECT_BULK_CREATE_CONCURRENCY ? parseInt(process.env.PROJECT_BULK_CREATE_CONCURRENCY, 10) : 5,

    searchPageSize: process.env.PROJECT_SEARCH_PAGE_SIZE ? parseInt(process.env.PROJECT_SEARCH_PAGE_SIZE, 10) : 100,
    confirmRetries: process.env.PROJECT_CONFIRM_RETRIES ? parseInt(process.env.PROJECT_CONFIRM_RETRIES, 10) : 15,
    confirmPollIntervalMs: process.env.PROJECT_CONFIRM_POLL_INTERVAL_MS ? parseInt(process.env.PROJECT_CONFIRM_POLL_INTERVAL_MS, 10) : 2000,
    createPaceDelayMs: process.env.PROJECT_CREATE_PACE_DELAY_MS ? parseInt(process.env.PROJECT_CREATE_PACE_DELAY_MS, 10) : 0,
  },
      // Facility configuration
    facility: {
    facilityTab: process.env.FACILITY_TAB_NAME || "HCM_ADMIN_CONSOLE_FACILITIES",
    facilityCodeColumn: "HCM_ADMIN_CONSOLE_FACILITY_CODE",
    facilityType: "facility",

    persistBatchSize: process.env.FACILITY_PERSIST_BATCH_SIZE ? parseInt(process.env.FACILITY_PERSIST_BATCH_SIZE, 10) : 100,

    creationBatchSize: process.env.FACILITY_CREATION_BATCH_SIZE ? parseInt(process.env.FACILITY_CREATION_BATCH_SIZE, 10) : 100,

    kafkaCreateBatchSize: process.env.FACILITY_KAFKA_CREATE_BATCH_SIZE ? parseInt(process.env.FACILITY_KAFKA_CREATE_BATCH_SIZE, 10) : 30,

    searchBatchSize: process.env.FACILITY_SEARCH_BATCH_SIZE ? parseInt(process.env.FACILITY_SEARCH_BATCH_SIZE, 10) : 50,
  },
      // User configuration
    user: {
    userTab: process.env.USER_TAB_NAME || "HCM_ADMIN_CONSOLE_USER_LIST",
    userDefaultPassword: process.env.USER_DEFAULT_PASSWORD || "eGov@123",
    userPasswordAutoGenerate: process.env.USER_PASSWORD_AUTO_GENERATE === "true",
    phoneNumberLength: process.env.PHONE_NUMBER_LENGTH ? parseInt(process.env.PHONE_NUMBER_LENGTH, 10) : 10,

    mappingPersistBatchSize: process.env.USER_MAPPING_PERSIST_BATCH_SIZE ? parseInt(process.env.USER_MAPPING_PERSIST_BATCH_SIZE, 10) : 100,

    persistBatchSize: process.env.USER_PERSIST_BATCH_SIZE ? parseInt(process.env.USER_PERSIST_BATCH_SIZE, 10) : 100,

    creationBatchSize: process.env.USER_CREATION_BATCH_SIZE ? parseInt(process.env.USER_CREATION_BATCH_SIZE, 10) : 100,

    kafkaCreateBatchSize: process.env.USER_KAFKA_CREATE_BATCH_SIZE ? parseInt(process.env.USER_KAFKA_CREATE_BATCH_SIZE, 10) : 20,
    kafkaProduceWindowSize: process.env.USER_KAFKA_PRODUCE_WINDOW_SIZE ? parseInt(process.env.USER_KAFKA_PRODUCE_WINDOW_SIZE, 10) : 100,
    kafkaProduceWindowDelayMs: process.env.USER_KAFKA_PRODUCE_WINDOW_DELAY_MS ? parseInt(process.env.USER_KAFKA_PRODUCE_WINDOW_DELAY_MS, 10) : 0,
    hrmsFallbackConcurrency: process.env.USER_HRMS_FALLBACK_CONCURRENCY ? parseInt(process.env.USER_HRMS_FALLBACK_CONCURRENCY, 10) : 5,

    hrmsFallbackMaxRetries: process.env.USER_HRMS_FALLBACK_MAX_RETRIES ? parseInt(process.env.USER_HRMS_FALLBACK_MAX_RETRIES, 10) : 2,
    hrmsFallbackBackoffMs: process.env.USER_HRMS_FALLBACK_BACKOFF_MS ? parseInt(process.env.USER_HRMS_FALLBACK_BACKOFF_MS, 10) : 500,

    hrmsFallbackWindowDelayMs: process.env.USER_HRMS_FALLBACK_WINDOW_DELAY_MS ? parseInt(process.env.USER_HRMS_FALLBACK_WINDOW_DELAY_MS, 10) : 200,
    KAFKA_CONSUMER_MAX_CONCURRENT: process.env.KAFKA_CONSUMER_MAX_CONCURRENT ? parseInt(process.env.KAFKA_CONSUMER_MAX_CONCURRENT, 10) : 5,

    searchBatchSize: process.env.USER_SEARCH_BATCH_SIZE ? parseInt(process.env.USER_SEARCH_BATCH_SIZE, 10) : 50,

    searchConcurrency: process.env.USER_SEARCH_CONCURRENCY ? parseInt(process.env.USER_SEARCH_CONCURRENCY, 10) : 10,

    validationSearchBatchSize: process.env.USER_VALIDATION_SEARCH_BATCH_SIZE ? parseInt(process.env.USER_VALIDATION_SEARCH_BATCH_SIZE, 10) : 50,

    individualSearchBatchSize: process.env.USER_INDIVIDUAL_SEARCH_BATCH_SIZE ? parseInt(process.env.USER_INDIVIDUAL_SEARCH_BATCH_SIZE, 10) : 50,
    individualConsistencyPollIntervalMs: process.env.USER_INDIVIDUAL_CONSISTENCY_POLL_INTERVAL_MS ? parseInt(process.env.USER_INDIVIDUAL_CONSISTENCY_POLL_INTERVAL_MS, 10) : 2000,
    individualConsistencyMaxPollAttempts: process.env.USER_INDIVIDUAL_CONSISTENCY_MAX_POLL_ATTEMPTS ? parseInt(process.env.USER_INDIVIDUAL_CONSISTENCY_MAX_POLL_ATTEMPTS, 10) : 5,
    workerCreateBatchLag: process.env.USER_WORKER_CREATE_BATCH_LAG ? parseInt(process.env.USER_WORKER_CREATE_BATCH_LAG, 10) : 2,
  },
      // Worker registry configuration
    workerRegistry: {

    searchBatchSize: process.env.WORKER_REGISTRY_SEARCH_BATCH_SIZE ? parseInt(process.env.WORKER_REGISTRY_SEARCH_BATCH_SIZE, 10) : 50,

    updateBatchSize: process.env.WORKER_REGISTRY_UPDATE_BATCH_SIZE ? parseInt(process.env.WORKER_REGISTRY_UPDATE_BATCH_SIZE, 10) : 100,
  },
      // Mapping configuration
    mapping: {

    kafkaBatchSize: process.env.MAPPING_KAFKA_BATCH_SIZE ? parseInt(process.env.MAPPING_KAFKA_BATCH_SIZE, 10) : 30,

    persistBatchSize: process.env.MAPPING_PERSIST_BATCH_SIZE ? parseInt(process.env.MAPPING_PERSIST_BATCH_SIZE, 10) : 100,
    projectSearchChunkSize: process.env.MAPPING_PROJECT_SEARCH_CHUNK_SIZE ? parseInt(process.env.MAPPING_PROJECT_SEARCH_CHUNK_SIZE, 10) : 100,

    searchPageSize: process.env.MAPPING_SEARCH_PAGE_SIZE ? parseInt(process.env.MAPPING_SEARCH_PAGE_SIZE, 10) : 100,

    createConcurrency: process.env.MAPPING_CREATE_CONCURRENCY ? parseInt(process.env.MAPPING_CREATE_CONCURRENCY, 10) : 10,
    // Site links whose frontline worker changed in an edit are updated this many at a time; 1 updates them one by one
    outsideHouseholdLinkUpdateConcurrency: process.env.OUTSIDE_HOUSEHOLD_LINK_UPDATE_CONCURRENCY ? parseInt(process.env.OUTSIDE_HOUSEHOLD_LINK_UPDATE_CONCURRENCY, 10) : 10,
    // A site link update refused for a stale row version reads the link again and resends it, at most this many times, after this wait
    outsideHouseholdLinkRereadAttempts: process.env.OUTSIDE_HOUSEHOLD_LINK_REREAD_ATTEMPTS ? parseInt(process.env.OUTSIDE_HOUSEHOLD_LINK_REREAD_ATTEMPTS, 10) : 2,
    outsideHouseholdLinkRereadWaitMs: process.env.OUTSIDE_HOUSEHOLD_LINK_REREAD_WAIT_MS ? parseInt(process.env.OUTSIDE_HOUSEHOLD_LINK_REREAD_WAIT_MS, 10) : 2000,
    // A campaign that fails on its mappings lists at most this many failed rows, with their reasons, in its failure message
    failureMessageMaxRows: process.env.MAPPING_FAILURE_MESSAGE_MAX_ROWS ? parseInt(process.env.MAPPING_FAILURE_MESSAGE_MAX_ROWS, 10) : 20,
    bulkCreateChunkSize: process.env.MAPPING_BULK_CREATE_CHUNK_SIZE ? parseInt(process.env.MAPPING_BULK_CREATE_CHUNK_SIZE, 10) : 100,
    staffBulkEnabled: process.env.STAFF_MAPPING_BULK === "1" || process.env.STAFF_MAPPING_BULK === "true",
    bulkConfirmPollIntervalMs: process.env.MAPPING_BULK_CONFIRM_POLL_INTERVAL_MS ? parseInt(process.env.MAPPING_BULK_CONFIRM_POLL_INTERVAL_MS, 10) : 2000,
    bulkConfirmMaxAttempts: process.env.MAPPING_BULK_CONFIRM_MAX_ATTEMPTS ? parseInt(process.env.MAPPING_BULK_CONFIRM_MAX_ATTEMPTS, 10) : 5,

    maxRetries: process.env.MAPPING_MAX_RETRY_COUNT ? parseInt(process.env.MAPPING_MAX_RETRY_COUNT, 10) : 3,
    // An edit that removes the Outside Household delivery method unlinks the campaign's sites; "false" keeps them linked
    outsideHouseholdUnlinkOnDeliveryRemoval: (process.env.OUTSIDE_HOUSEHOLD_UNLINK_ON_DELIVERY_REMOVAL || "true").toLowerCase() !== "false",
    // A campaign whose delivery methods do not include Outside Household does not read the Outside Household sheet of
    // an uploaded file (e.g. one a clone borrowed from its source); "false" reads it as before
    outsideHouseholdIgnoreSheetWhenNotSelected: (process.env.OUTSIDE_HOUSEHOLD_IGNORE_SHEET_WHEN_NOT_SELECTED || "true").toLowerCase() !== "false",
    // Files deactivated by a configuration change (boundaries, campaign type, hierarchy, Outside Household choice) are not
    // attached again from the same save, and a clone does not keep its source's file when its Outside Household choice
    // differs; "false" keeps the old behaviour
    detachStaleResourcesOnConfigChange: (process.env.CAMPAIGN_DETACH_STALE_RESOURCES_ON_CONFIG_CHANGE || "true").toLowerCase() !== "false",
    // A save that leaves out a clone's cloneFrom / clonedCampaignId (the console's final create does) keeps the saved
    // values, so the clone can still use its source's file; "false" stores what the save sends, as before
    keepCloneLineageOnUpdate: (process.env.CAMPAIGN_KEEP_CLONE_LINEAGE_ON_UPDATE || "true").toLowerCase() !== "false",
    // A clone's site rows without a clientReferenceId (rows its source typed in) reuse the source's site with the same
    // type, category, boundary and name instead of creating a copy; "false" creates new sites, as before
    outsideHouseholdReuseCloneSourceSites: (process.env.OUTSIDE_HOUSEHOLD_REUSE_CLONE_SOURCE_SITES || "true").toLowerCase() !== "false",
    // A clone whose sheet is not its source's file (e.g. a template that added or dropped Outside Household and carries the
    // source's users) still reuses its source campaign's users, matched by phone; "false" reuses none, as before
    cloneReuseSourceUsersOnNewSheet: (process.env.CAMPAIGN_CLONE_REUSE_SOURCE_USERS_ON_NEW_SHEET || "true").toLowerCase() !== "false",
    // A new clone does not keep its source's delivery (cycle) dates, nor, for a campaign type outside
    // CAMPAIGN_DELIVERY_CONDITION_TYPES, its delivery rules (dates and conditions); the planner sets the clone's own;
    // "false" keeps them
    clearCloneDeliveryDates: (process.env.CAMPAIGN_CLONE_CLEAR_DELIVERY_DATES || "true").toLowerCase() !== "false",
    // Campaign types (comma-separated) with delivery conditions: only their clones keep the source's delivery rules (without
    // the dates) and only their templates keep the earlier data when Outside Household is changed
    deliveryConditionCampaignTypes: (process.env.CAMPAIGN_DELIVERY_CONDITION_TYPES || "POLIO")
        .split(",").map(type => type.trim().toUpperCase()).filter(Boolean),
    // After a save that adds or drops Outside Household, the new template keeps the users, targets and facilities of the
    // file the campaign had before; "false" gives an empty template, as before
    keepDataOnOutsideHouseholdChange: (process.env.CAMPAIGN_KEEP_DATA_ON_OUTSIDE_HOUSEHOLD_CHANGE || "true").toLowerCase() !== "false",

    maxReconcileCycles: process.env.MAPPING_MAX_RECONCILE_CYCLES ? parseInt(process.env.MAPPING_MAX_RECONCILE_CYCLES, 10) : 5,

    reconcileStallTimeoutMs: process.env.MAPPING_RECONCILE_STALL_TIMEOUT_MS ? parseInt(process.env.MAPPING_RECONCILE_STALL_TIMEOUT_MS, 10) : 300000,
  },
      // Resource configuration
    resource: {

    activityBatchSize: process.env.RESOURCE_ACTIVITY_BATCH_SIZE ? parseInt(process.env.RESOURCE_ACTIVITY_BATCH_SIZE, 10) : 10,
  },
  productVariant: {

    searchBatchSize: process.env.PRODUCT_VARIANT_SEARCH_BATCH_SIZE ? parseInt(process.env.PRODUCT_VARIANT_SEARCH_BATCH_SIZE, 10) : 100,
  },
  sheetData: {

    persistBatchSize: process.env.SHEET_DATA_PERSIST_BATCH_SIZE ? parseInt(process.env.SHEET_DATA_PERSIST_BATCH_SIZE, 10) : 100,
  },
      // Attendance configuration
    attendanceRegister: {
    defaultEventType: process.env.ATTENDANCE_REGISTER_DEFAULT_EVENT_TYPE || "Training",
    defaultSessions: process.env.ATTENDANCE_REGISTER_DEFAULT_SESSIONS ? parseInt(process.env.ATTENDANCE_REGISTER_DEFAULT_SESSIONS, 10) : 1,
    batchSize: process.env.ATTENDANCE_BATCH_SIZE ? parseInt(process.env.ATTENDANCE_BATCH_SIZE, 10) : 50,
    serviceCodeParallelSearchLimit: process.env.ATTENDANCE_SERVICE_CODE_PARALLEL_SEARCH_LIMIT ? parseInt(process.env.ATTENDANCE_SERVICE_CODE_PARALLEL_SEARCH_LIMIT, 10) : 50,
    attendeeSearchPageSize: process.env.ATTENDANCE_ATTENDEE_SEARCH_PAGE_SIZE ? parseInt(process.env.ATTENDANCE_ATTENDEE_SEARCH_PAGE_SIZE, 10) : 100,
    staffSearchPageSize: process.env.ATTENDANCE_STAFF_SEARCH_PAGE_SIZE ? parseInt(process.env.ATTENDANCE_STAFF_SEARCH_PAGE_SIZE, 10) : 100,

    attendeePersistBatchSize: process.env.ATTENDANCE_ATTENDEE_PERSIST_BATCH_SIZE ? parseInt(process.env.ATTENDANCE_ATTENDEE_PERSIST_BATCH_SIZE, 10) : 100,
    // Identities per de-enrolment UPDATE, so one bulk event cannot become a single huge statement
    deEnrolmentUpdateBatchSize: process.env.ATTENDANCE_DEENROLMENT_UPDATE_BATCH_SIZE ? parseInt(process.env.ATTENDANCE_DEENROLMENT_UPDATE_BATCH_SIZE, 10) : 100,

    registerPersistBatchSize: process.env.ATTENDANCE_REGISTER_PERSIST_BATCH_SIZE ? parseInt(process.env.ATTENDANCE_REGISTER_PERSIST_BATCH_SIZE, 10) : 100,

    registerApiBatchSize: process.env.ATTENDANCE_REGISTER_API_BATCH_SIZE ? parseInt(process.env.ATTENDANCE_REGISTER_API_BATCH_SIZE, 10) : 100,
    // How long a claimed current-register refresh may run before another reader may take it over
    sheetRefreshLeaseMs: process.env.ATTENDANCE_SHEET_REFRESH_LEASE_MS ? parseInt(process.env.ATTENDANCE_SHEET_REFRESH_LEASE_MS, 10) : 120000,
    // How long a download may wait for a refresh already running elsewhere, so it is never handed a
    // sheet that still lists a deleted register
    sheetRefreshWaitMs: process.env.ATTENDANCE_SHEET_REFRESH_WAIT_MS ? parseInt(process.env.ATTENDANCE_SHEET_REFRESH_WAIT_MS, 10) : 15000,
    sheetRefreshPollMs: process.env.ATTENDANCE_SHEET_REFRESH_POLL_MS ? parseInt(process.env.ATTENDANCE_SHEET_REFRESH_POLL_MS, 10) : 500,
    // Attempts per sync group: the offset commits even when the handler throws, so a transient DB
    // error has to be retried here or the deletion/de-enrolment is lost
    syncGroupAttempts: process.env.ATTENDANCE_SYNC_GROUP_ATTEMPTS ? parseInt(process.env.ATTENDANCE_SYNC_GROUP_ATTEMPTS, 10) : 3,
    syncGroupRetryDelayMs: process.env.ATTENDANCE_SYNC_GROUP_RETRY_DELAY_MS ? parseInt(process.env.ATTENDANCE_SYNC_GROUP_RETRY_DELAY_MS, 10) : 1000,
  },
      // HRMS configuration
    hrms: {
    hrmsParallelSearchLimit: process.env.HRMS_PARALLEL_SEARCH_LIMIT ? parseInt(process.env.HRMS_PARALLEL_SEARCH_LIMIT, 10) : 100,

    searchByUuidBatchSize: process.env.HRMS_SEARCH_BY_UUID_BATCH_SIZE ? parseInt(process.env.HRMS_SEARCH_BY_UUID_BATCH_SIZE, 10) : 50,

    searchByUsernameBatchSize: process.env.HRMS_SEARCH_BY_USERNAME_BATCH_SIZE ? parseInt(process.env.HRMS_SEARCH_BY_USERNAME_BATCH_SIZE, 10) : 50,
  },
  cacheValues: {
    cacheEnabled: process.env.CACHE_ENABLED,
    resetCache: process.env.RESET_CACHE,
    redisPort: process.env.REDIS_PORT || "6379",
  },
      // Kafka configuration
    kafka: {
    CONSUMER_GROUP_ID: process.env.KAFKA_CONSUMER_GROUP_ID || "project-factory",
    KAFKA_SAVE_PROJECT_CAMPAIGN_DETAILS_TOPIC: process.env.KAFKA_SAVE_PROJECT_CAMPAIGN_DETAILS_TOPIC || "save-project-campaign-details",
    KAFKA_UPDATE_PROJECT_CAMPAIGN_DETAILS_TOPIC: process.env.KAFKA_UPDATE_PROJECT_CAMPAIGN_DETAILS_TOPIC || "update-project-campaign-details",
    KAFKA_CREATE_RESOURCE_DETAILS_TOPIC: process.env.KAFKA_CREATE_RESOURCE_DETAILS_TOPIC || "create-resource-details",
    KAFKA_UPDATE_RESOURCE_DETAILS_TOPIC: process.env.KAFKA_UPDATE_RESOURCE_DETAILS_TOPIC || "update-resource-details",
    KAFKA_CREATE_RESOURCE_ACTIVITY_TOPIC: process.env.KAFKA_CREATE_RESOURCE_ACTIVITY_TOPIC || "create-resource-activity",
    KAFKA_UPDATE_GENERATED_RESOURCE_DETAILS_TOPIC: process.env.KAFKA_UPDATE_GENERATED_RESOURCE_DETAILS_TOPIC || "update-generated-resource-details",
    KAFKA_CREATE_GENERATED_RESOURCE_DETAILS_TOPIC: process.env.KAFKA_CREATE_GENERATED_RESOURCE_DETAILS_TOPIC || "create-generated-resource-details",
    KAFKA_SAVE_PLAN_FACILITY_TOPIC: process.env.KAFKA_SAVE_PLAN_FACILITY_TOPIC || "project-factory-save-plan-facility",
    KAFKA_SAVE_SHEET_DATA_TOPIC: process.env.KAFKA_SAVE_SHEET_DATA_TOPIC || "save-sheet-data",
    KAFKA_UPDATE_SHEET_DATA_TOPIC: process.env.KAFKA_UPDATE_SHEET_DATA_TOPIC || "update-sheet-data",
    KAFKA_SAVE_MAPPING_DATA_TOPIC: process.env.KAFKA_SAVE_MAPPING_TOPIC || "save-mapping-data",
    KAFKA_UPDATE_MAPPING_DATA_TOPIC: process.env.KAFKA_UPDATE_MAPPING_TOPIC || "update-mapping-data",
    KAFKA_DELETE_MAPPING_DATA_TOPIC: process.env.KAFKA_DELETE_MAPPING_TOPIC || "delete-mapping-data",
    KAFKA_SAVE_PROCESS_DATA_TOPIC: process.env.KAFKA_SAVE_PROCESS_TOPIC || "save-process-data",
    KAFKA_UPDATE_PROCESS_DATA_TOPIC: process.env.KAFKA_UPDATE_PROCESS_TOPIC || "update-process-data",
    KAFKA_START_ADMIN_CONSOLE_TASK_TOPIC: process.env.KAFKA_START_TASK_TOPIC || "start-admin-console-task",
    KAFKA_START_ADMIN_CONSOLE_MAPPING_TASK_TOPIC: process.env.KAFKA_START_MAPPING_TASK_TOPIC || "start-admin-console-mapping-task",
    KAFKA_TEST_TOPIC: process.env.KAFKA_TEST_TOPIC || "test-topic-project-factory",
    KAFKA_HCM_PROCESSING_RESULT_TOPIC: process.env.KAFKA_HCM_PROCESSING_RESULT_TOPIC || "hcm-processing-result",
    KAFKA_FACILITY_CREATE_BATCH_TOPIC: process.env.KAFKA_FACILITY_CREATE_BATCH_TOPIC || "hcm-facility-create-batch",
    KAFKA_USER_CREATE_BATCH_TOPIC: process.env.KAFKA_USER_CREATE_BATCH_TOPIC || "hcm-user-create-batch",
    KAFKA_MAPPING_BATCH_TOPIC: process.env.KAFKA_MAPPING_BATCH_TOPIC || "hcm-mapping-batch",
    KAFKA_CAMPAIGN_MARK_FAILED_TOPIC: process.env.KAFKA_CAMPAIGN_MARK_FAILED_TOPIC || "hcm-campaign-mark-failed",
    // Produced by the attendance service, so these must match ITS configured topic names, not ours.
    // The health vertical suffixes them with "-health"; other environments prefix instead
    // (e.g. "dev-update-attendee"), so every environment must set these explicitly.
    KAFKA_ATTENDANCE_REGISTER_DELETE_TOPIC: process.env.KAFKA_ATTENDANCE_REGISTER_DELETE_TOPIC || "delete-attendance-health",
    KAFKA_ATTENDANCE_ATTENDEE_UPDATE_TOPIC: process.env.KAFKA_ATTENDANCE_ATTENDEE_UPDATE_TOPIC || "update-attendee-health",
    KAFKA_ATTENDANCE_STAFF_UPDATE_TOPIC: process.env.KAFKA_ATTENDANCE_STAFF_UPDATE_TOPIC || "update-staff-health",
    KAFKA_NOTIFICATION_EMAIL_TOPIC: process.env.KAFKA_NOTIFICATION_EMAIL_TOPIC || "egov.core.notification.email",
    KAFKA_NON_CENTRAL_INSTANCE_TOPICS: process.env.KAFKA_NON_CENTRAL_INSTANCE_TOPICS || "egov.core.notification.email",
    KAFKA_CONSUMER_MAX_BYTES_PER_PARTITION: parseInt(process.env.KAFKA_CONSUMER_MAX_BYTES_PER_PARTITION || "5242880", 10) || 5242880,
    KAFKA_PRODUCER_COMPRESSION_ENABLED: (process.env.KAFKA_PRODUCER_COMPRESSION_ENABLED || "true").toLowerCase() !== "false",
    KAFKA_TOPIC_LARGE_MESSAGE_MAX_BYTES: parseInt(process.env.KAFKA_TOPIC_LARGE_MESSAGE_MAX_BYTES || "4194304", 10),
    KAFKA_CONSUMER_RETRIES: parseInt(process.env.KAFKA_CONSUMER_RETRIES || "10", 10) || 10,
  },

      // Database configuration
    DB_CONFIG: {
    DB_SCHEMA: process.env.DB_SCHEMA || "egov",
    DB_USER: process.env.DB_USER || "postgres",
    DB_HOST: process.env.DB_HOST?.split(':')[0] || "localhost",
    DB_NAME: process.env.DB_NAME || "postgres",
    DB_PASSWORD: process.env.DB_PASSWORD || "postgres",
    DB_PORT: process.env.DB_PORT || "5432",
    DB_CAMPAIGN_DATA_TABLE_NAME: "eg_cm_campaign_data",
    DB_CAMPAIGN_MAPPING_DATA_TABLE_NAME: "eg_cm_campaign_mapping_data",
    DB_CAMPAIGN_PROCESS_DATA_TABLE_NAME: "eg_cm_campaign_process_data",
    DB_CAMPAIGN_DETAILS_TABLE_NAME: "eg_cm_campaign_details",
    DB_GENERATED_RESOURCE_DETAILS_TABLE_NAME: "eg_cm_generated_resource_details",
    DB_RESOURCE_DETAILS_TABLE_NAME: "eg_cm_resource_details"
  },
      // Application settings
    app: {
    port: parseInt(process.env.APP_PORT || "8080") || 8080,
    host: HOST,
    contextPath: process.env.CONTEXT_PATH || "/project-factory",
    logLevel: process.env.APP_LOG_LEVEL || "debug",
    debugLogCharLimit: process.env.APP_MAX_DEBUG_CHAR ? Number(process.env.APP_MAX_DEBUG_CHAR) : 1000,
    incomingRequestPayloadLimit: process.env.INCOMING_REQUEST_PAYLOAD_LIMIT || "2mb"
  },
  localisation: {
    defaultLocale: process.env.LOCALE || "en_MZ",
    boundaryPrefix: "hcm-boundary",
    localizationModule: process.env.LOCALIZATION_MODULE || "hcm-admin-schemas",
    localizationWaitTimeInBoundaryCreation: parseInt(process.env.LOCALIZATION_WAIT_TIME_IN_BOUNDARY_CREATION || "30000"),
    localizationChunkSizeForBoundaryCreation: parseInt(process.env.LOCALIZATION_CHUNK_SIZE_FOR_BOUNDARY_CREATION || "2000"),

    messageChunkSize: process.env.LOCALIZATION_MESSAGE_CHUNK_SIZE ? parseInt(process.env.LOCALIZATION_MESSAGE_CHUNK_SIZE, 10) : 100,
  },

      // External service hosts
    host: {
    serverHost: HOST,
    KAFKA_BROKER_HOST: process.env.KAFKA_BROKER_HOST || "kafka-v2.kafka-cluster:9092",
    redisHost: process.env.REDIS_HOST || "localhost",
    mdms: process.env.EGOV_MDMS_HOST || "https://unified-dev.digit.org/",
    mdmsV2: process.env.EGOV_MDMS_V2_HOST || "https://unified-dev.digit.org/",
    filestore: process.env.EGOV_FILESTORE_SERVICE_HOST || "https://unified-dev.digit.org/",
    projectFactoryBff: "http://localhost:8080/",
    idGenHost: process.env.EGOV_IDGEN_HOST || "https://unified-dev.digit.org/",
    facilityHost: process.env.EGOV_FACILITY_HOST || "https://unified-dev.digit.org/",
    boundaryHost: process.env.EGOV_BOUNDARY_HOST || "https://unified-dev.digit.org/",
    excelIngestionHost: process.env.EXCEL_INGESTION_HOST || "https://unified-dev.digit.org/",
    projectHost: process.env.EGOV_PROJECT_HOST || "https://unified-dev.digit.org/",
    userHost: process.env.EGOV_USER_HOST || "https://unified-dev.digit.org/",
    productHost: process.env.EGOV_PRODUCT_HOST || "https://unified-dev.digit.org/",
    hrmsHost: process.env.EGOV_HRMS_HOST || "https://unified-dev.digit.org/",
    localizationHost: process.env.EGOV_LOCALIZATION_HOST || "https://unified-dev.digit.org/",
    healthIndividualHost: process.env.EGOV_HEALTH_INDIVIDUAL_HOST || "https://unified-dev.digit.org/",
    planServiceHost: process.env.EGOV_PLAN_SERVICE_HOST || "https://unified-dev.digit.org/",
    censusServiceHost: process.env.EGOV_CENSUS_HOST || "https://unified-dev.digit.org/",
    workerRegistryHost: process.env.EGOV_WORKER_REGISTRY_HOST || "https://unified-dev.digit.org/",
    attendanceHost: process.env.EGOV_ATTENDANCE_HOST || "https://unified-dev.digit.org/",
    serviceRequestHost: process.env.EGOV_SERVICE_REQUEST_HOST || "https://unified-dev.digit.org/"
  },
      // API endpoint paths
    paths: {
    filestore: process.env.FILE_STORE_SERVICE_END_POINT || "filestore/v1/files",
    filestorefetch: "filestore/v1/files/url",
    mdms_v2_search: process.env.EGOV_MDMS_V2_SEARCH_ENDPOINT || "egov-mdms-service/v2/_search",
    mdms_v2_create: process.env.EGOV_MDMS_V2_CREATE_ENDPOINT || "egov-mdms-service/v2/_create",
    mdms_v2_update: process.env.EGOV_MDMS_V2_UPDATE_ENDPOINT || "egov-mdms-service/v2/_update",
    mdms_v1_search: process.env.EGOV_MDMS_V1_SEARCH_ENDPOINT || "egov-mdms-service/v1/_search",
    idGen: process.env.EGOV_IDGEN_PATH || "egov-idgen/id/_generate",
    mdmsSchema: process.env.EGOV_MDMS_SCHEMA_PATH || "egov-mdms-service/schema/v1/_search",
    boundaryRelationship: process.env.EGOV_BOUNDARY_RELATIONSHIP_SEARCHPATH || "boundary-service/boundary-relationships/_search",
    boundaryServiceSearch: process.env.EGOV_BOUNDARY_SERVICE_SEARCHPATH || "boundary-service/boundary/_search",
    boundaryHierarchy: process.env.EGOV_BOUNDARY_HIERARCHY_SEARCHPATH || "boundary-service/boundary-hierarchy-definition/_search",
    projectCreate: process.env.HEALTH_PROJECT_CREATE_PATH || "health-project/v1/_create",
    projectUpdate: process.env.HEALTH_PROJECT_UPDATE_PATH || "health-project/v1/_update",
    projectSearch: process.env.HEALTH_PROJECT_SEARCH_PATH || "health-project/v1/_search",
    staffCreate: process.env.EGOV_PROJECT_STAFF_CREATE_PATH || "health-project/staff/v1/_create",
    projectResourceCreate: process.env.EGOV_PROJECT_RESOURCE_CREATE_PATH || "health-project/resource/v1/_create",
    projectFacilityCreate: process.env.EGOV_PROJECT_RESOURCE_FACILITY_PATH || "health-project/facility/v1/_create",
    staffBulkCreate: process.env.EGOV_PROJECT_STAFF_BULK_CREATE_PATH || "health-project/staff/v1/bulk/_create",
    projectResourceBulkCreate: process.env.EGOV_PROJECT_RESOURCE_BULK_CREATE_PATH || "health-project/resource/v1/bulk/_create",
    projectFacilityBulkCreate: process.env.EGOV_PROJECT_FACILITY_BULK_CREATE_PATH || "health-project/facility/v1/bulk/_create",
    userSearch: process.env.EGOV_USER_SEARCH_PATH || "user/_search",
    facilitySearch: process.env.EGOV_FACILITY_SEARCH_PATH || "facility/v1/_search",
    productVariantSearch: process.env.EGOV_PRODUCT_VARIANT_SEARCH_PATH || "product/variant/v1/_search",
    boundaryEntity: process.env.EGOV_BOUNDARY_ENTITY_SEARCHPATH || "boundary-service/boundary/_search",
    facilityCreate: process.env.EGOV_FACILITY_CREATE_PATH || "facility/v1/_create",
    hrmsEmployeeCreate: process.env.EGOV_HRMS_EMPLOYEE_CREATE_PATH || "health-hrms/employees/_create",
    hrmsEmployeeSearch: process.env.EGOV_HRMS_EMPLOYEE_SEARCH_PATH || "health-hrms/employees/_search",
    localizationSearch: process.env.EGOV_LOCALIZATION_SEARCH || "localization/messages/v1/_search",
    localizationCreate: "localization/messages/v1/_upsert",
    cacheBurst: process.env.CACHE_BURST || "localization/messages/cache-bust",
    boundaryRelationshipCreate: "boundary-service/boundary-relationships/_create",
    healthIndividualSearch: process.env.EGOV_HEALTH_INDIVIDUAL_SEARCH || "health-individual/v1/_search",
    projectFacilitySearch: process.env.EGOV_HEALTH_PROJECT_FACILITY_SEARCH || "health-project/facility/v1/_search",
    // Site link worker update: next to the configured project-facility search (health-project or project, per environment)
    get projectFacilityUpdate(): string { return siblingPath(this.projectFacilitySearch, "_update"); },
    projectResourceSearch: process.env.EGOV_PROJECT_RESOURCE_SEARCH_PATH || "health-project/resource/v1/_search",
    projectStaffSearch: process.env.EGOV_HEALTH_PROJECT_STAFF_SEARCH || "health-project/staff/v1/_search",
    projectFacilityDelete: process.env.EGOV_HEALTH_PROJECT_FACILITY_BULK_DELETE || "health-project/facility/v1/bulk/_delete",
    projectStaffDelete: process.env.EGOV_HEALTH_PROJECT_STAFF_BULK_DELETE || "health-project/staff/v1/bulk/_delete",
    planFacilitySearch: process.env.EGOV_PLAN_FACILITY_SEARCH || "plan-service/plan/facility/_search",
    planConfigSearch: process.env.EGOV_PLAN_FACILITY_CONFIG_SEARCH || "plan-service/config/_search",
    planSearch: process.env.EGOV_PLAN_SEARCH || "plan-service/plan/_search",
    censusSearch: process.env.EGOV_CENSUS_SEARCH || "census-service/_search",
    workerRegistryBulkCreate: process.env.EGOV_WORKER_REGISTRY_BULK_CREATE || "worker/v1/bulk/_create",
    workerRegistryBulkUpdate: process.env.EGOV_WORKER_REGISTRY_BULK_UPDATE || "worker/v1/bulk/_update",
    workerRegistrySearch: process.env.EGOV_WORKER_REGISTRY_SEARCH || "worker/v1/_search",
    excelIngestionSheetSearch: process.env.EXCEL_INGESTION_SHEET_SEARCH || "excel-ingestion/v1/data/sheet/_search",
    excelIngestionProcess: process.env.EXCEL_INGESTION_PROCESS || "excel-ingestion/v1/data/process/_create",
    // Upload checks of an edit's file: next to the configured process path
    get excelIngestionProcessSearch(): string { return siblingPath(this.excelIngestionProcess, "_search"); },
    excelIngestionGenerate: process.env.EXCEL_INGESTION_GENERATE || "excel-ingestion/v1/data/generate/_init",
    excelIngestionGenerateSearch: process.env.EXCEL_INGESTION_GENERATE_SEARCH || "excel-ingestion/v1/data/generate/_search",
    attendanceRegisterCreate: process.env.ATTENDANCE_REGISTER_CREATE_PATH || "health-attendance/v1/_create",
    attendanceRegisterSearch: process.env.ATTENDANCE_REGISTER_SEARCH_PATH || "health-attendance/v1/_search",
    attendanceRegisterUpdate: process.env.ATTENDANCE_REGISTER_UPDATE_PATH || "health-attendance/v1/_update",
    attendanceAttendeeCreate: process.env.ATTENDANCE_ATTENDEE_CREATE_PATH || "health-attendance/attendee/v1/_create",
    attendanceAttendeeDelete: process.env.ATTENDANCE_ATTENDEE_DELETE_PATH || "health-attendance/attendee/v1/_delete",
    attendanceAttendeeUpdateTag: process.env.ATTENDANCE_ATTENDEE_UPDATE_TAG_PATH || "health-attendance/attendee/v1/_updateTag",
    attendanceAttendeeSearch: process.env.ATTENDANCE_ATTENDEE_SEARCH_PATH || "health-attendance/attendee/v1/_search",
    attendanceStaffCreate: process.env.ATTENDANCE_STAFF_CREATE_PATH || "health-attendance/staff/v1/_create",
    attendanceStaffDelete: process.env.ATTENDANCE_STAFF_DELETE_PATH || "health-attendance/staff/v1/_delete",
    attendanceStaffSearch: process.env.ATTENDANCE_STAFF_SEARCH_PATH || "health-attendance/staff/v1/_search",
    serviceDefinitionSearch: process.env.EGOV_SERVICE_DEFINITION_SEARCH_PATH || "health-service-request/service/definition/v1/_search",
    serviceDefinitionCreate: process.env.EGOV_SERVICE_DEFINITION_CREATE_PATH || "health-service-request/service/definition/v1/_create",
  },
      // General application values
    values: {
    skipParentProjectConfirmation: process.env.SKIP_PARENT_PROJECT_CONFIRMATION === "true",
    unfrozeTillRow: process.env.UNFROZE_TILL_ROW || "5010",
    unfrozeTillColumn: process.env.UNFROZE_TILL_COLUMN || "26",
    moduleName: process.env.MODULE_NAME || "HCM-ADMIN-CONSOLE",
    formConfigTemplateName: process.env.FORM_CONFIG_TEMPLATE_NAME || "FormConfigTemplate",
    formConfigName: process.env.FORM_CONFIG_NAME || "FormConfig",
    transformedFormConfigName: process.env.TRANSFORMED_FORM_CONFIG_NAME || "TransformedFormConfig",
    appFlowConfigName: process.env.APP_FLOW_CONFIG_NAME || "AppFlowConfig",
    appConfigCloneSearchPageSize: process.env.APP_CONFIG_CLONE_SEARCH_PAGE_SIZE ? parseInt(process.env.APP_CONFIG_CLONE_SEARCH_PAGE_SIZE, 10) : 500,
    appConfigCloneCreateAttempts: process.env.APP_CONFIG_CLONE_CREATE_ATTEMPTS ? parseInt(process.env.APP_CONFIG_CLONE_CREATE_ATTEMPTS, 10) : 3,
    appConfigCloneConfirmRetries: process.env.APP_CONFIG_CLONE_CONFIRM_RETRIES ? parseInt(process.env.APP_CONFIG_CLONE_CONFIRM_RETRIES, 10) : 10,
    appConfigCloneConfirmPollIntervalMs: process.env.APP_CONFIG_CLONE_CONFIRM_POLL_INTERVAL_MS ? parseInt(process.env.APP_CONFIG_CLONE_CONFIRM_POLL_INTERVAL_MS, 10) : 1000,
    emailNotificationId: process.env.EMAIL_NOTIFICATION_ID || "support@egov.org.in" ,
    egovLogoLink: process.env.EGOV_LOGO_LINK || "https://digit-sandbox-prod-s3.s3.ap-south-1.amazonaws.com/assets/Reverse+Orange+%26+White.png",
    readMeTab: process.env.READ_ME_TAB || "HCM_README_SHEETNAME",
    userMainBoundary: process.env.USER_MAIN_BOUNDARY || "mz",
    userMainBoundaryType: process.env.USER_MAIN_BOUNDARY_TYPE || "Country",
    idgen: {
      format: process.env.CMP_IDGEN_FORMAT || "CMP-[cy:yyyy-MM-dd]-[SEQ_EG_CMP_ID]",
      idName: process.env.CMP_IDGEN_IDNAME || "campaign.number",
      idNameForUserNameGeneration: "username.name",
      formatForUserName: "USR-[SEQ_EG_USER_NAME]"
    },
    notCreateUserIfAlreadyThere: process.env.NOT_CREATE_USER_IF_ALREADY_THERE === "true",
    maxHttpRetries: process.env.MAX_HTTP_RETRIES || "4",
    autoRetryIfHttpError: process.env.AUTO_RETRY_IF_HTTP_ERROR || "socket hang up" ,
    latLongColumns: process.env.LAT_LONG_SUBSTRINGS || "HCM_ADMIN_CONSOLE_FACILITY_LATITUDE_OPTIONAL_MICROPLAN,HCM_ADMIN_CONSOLE_FACILITY_LONGITUDE_OPTIONAL_MICROPLAN,HCM_ADMIN_CONSOLE_TARGET_LAT_OPT,HCM_ADMIN_CONSOLE_TARGET_LONG_OPT",
    validateCampaignIdInMetadata: process.env.VALIDATE_CAMPAIGN_ID_IN_METADATA === "true",
  },
  resourceCreationConfig: {
    maxAttemptsForResourceCreationOrMapping: Number(process.env.MAX_RESOURCE_CREATION_ATTEMPTS || 200),

    waitTimeOfEachAttemptOfResourceCreationOrMappping: Number(process.env.WAIT_TIME_OF_EACH_ATTEMPT_MS || 40000),
  },
      // Excel ingestion configuration
    excelIngestion: {

    sheetFetchPageSize: process.env.EXCEL_INGESTION_PAGE_SIZE ? parseInt(process.env.EXCEL_INGESTION_PAGE_SIZE, 10) : 2000,
    persistenceStallTimeoutMs: process.env.EXCEL_INGESTION_PERSISTENCE_STALL_TIMEOUT_MS ? parseInt(process.env.EXCEL_INGESTION_PERSISTENCE_STALL_TIMEOUT_MS, 10) : 120000,
    persistencePollIntervalMs: process.env.EXCEL_INGESTION_PERSISTENCE_POLL_INTERVAL_MS ? parseInt(process.env.EXCEL_INGESTION_PERSISTENCE_POLL_INTERVAL_MS, 10) : 10000,
    // Upload checks of an edit's file read at its Submit (validateEditFile): page size and number of pages
    uploadCheckPageSize: process.env.EXCEL_INGESTION_UPLOAD_CHECK_PAGE_SIZE ? parseInt(process.env.EXCEL_INGESTION_UPLOAD_CHECK_PAGE_SIZE, 10) : 100,
    uploadCheckMaxPages: process.env.EXCEL_INGESTION_UPLOAD_CHECK_MAX_PAGES ? parseInt(process.env.EXCEL_INGESTION_UPLOAD_CHECK_MAX_PAGES, 10) : 10,
  }
};

if (!config.basesecret) {
  throw new Error('BASE_SECRET is undefined. Please set "BASE_SECRET" in env.');
}

export default config;