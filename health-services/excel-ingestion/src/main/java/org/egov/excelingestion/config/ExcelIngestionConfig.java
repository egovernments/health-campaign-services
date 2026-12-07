package org.egov.excelingestion.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.List;

@Component
@Getter
@Setter
public class ExcelIngestionConfig {

    @Value("${egov.boundary.host}")
    private String boundaryHost;

    @Value("${egov.hierarchy.search.url}")
    private String hierarchySearchPath;

    @Value("${egov.boundary.relationship.search.url}")
    private String relationshipSearchPath;

    @Value("${egov.filestore.host}")
    private String filestoreHost;

    @Value("${egov.filestore.upload.endpoint}")
    private String filestoreUploadEndpoint;

    @Value("${egov.filestore.url.endpoint}")
    private String filestoreUrlEndpoint;

    @Value("${egov.mdms.host}")
    private String mdmsHost;

    @Value("${egov.mdms.search.path}")
    private String mdmsSearchPath;

    @Value("${egov.campaign.host}")
    private String campaignHost;

    // PDI service: WorldPop population per boundary code for the target sheet
    @Value("${egov.pdi.host:http://localhost:8080/}")
    private String pdiHost;

    @Value("${egov.pdi.boundary.population.search.path:population/v1/boundary-population/_search}")
    private String pdiBoundaryPopulationSearchPath;

    // Connect and read timeout for the PDI call only, so a hung PDI cannot hang sheet generation
    @Value("${egov.pdi.timeout.ms:10000}")
    private int pdiTimeoutMs;

    @Value("${egov.pdi.enabled:false}")
    private boolean pdiEnabled;

    @Value("${excel.ingestion.outside.household.campaign.types:POLIO}")
    private List<String> outsideHouseholdCampaignTypes;

    // A clone that agrees with its source on Outside Household, on the same boundaries, gets the source's filled file as its template
    @Value("${excel.ingestion.clone.reuse.source.template:true}")
    private boolean cloneReuseSourceTemplate;

    // Put the user's localized dropdown labels back into the processed file after validation (codes stay in the saved data)
    @Value("${excel.ingestion.processed.file.keep.localized.enum.values:true}")
    private boolean keepLocalizedEnumValuesInProcessedFile;

    @Value("${egov.campaign.data.search.path}")
    private String campaignDataSearchPath;

    @Value("${excel.row.limit:5000}")
    private int excelRowLimit;

    @Value("${excel.max.process.row.limit:100000}")
    private int maxProcessRowLimit;

    // Default matches Apache POI's hard sheet-name limit (31). A larger default would let
    // over-length localized names slip past the truncation guard and fail at workbook write.
    @Value("${excel.sheet.name.max.length:31}")
    private int sheetNameMaxLength;

    @Value("${default.locale:en_IN}")
    private String defaultLocale;

    @Value("${egov.excel.sheet.password:passwordhere}")
    private String excelSheetPassword;

    @Value("${egov.excel.sheet.zoom:60}")
    private int excelSheetZoom;

    // When true, join-mode templates (unified-console / attendanceRegister) are ALSO sheet-protected at
    // generation so only unlocked (target/entry) cells are editable in Excel; the server-side immutable-join
    // remains the backstop. Default true. Set false to restore the fully-unprotected join-mode template.
    @Value("${egov.excel.join-mode-sheet-protection-enabled:false}")
    private boolean joinModeSheetProtectionEnabled;

    // When true, editing a pre-filled (server-managed/immutable) cell in an unprotected join-mode template
    // makes the upload FAIL, instead of silently reverting the cell to the generated baseline value.
    // Default true. Set false to restore the legacy silent-revert-with-warning behaviour.
    @Value("${egov.excel.immutable-reject-on-change:true}")
    private boolean immutableRejectOnChange;

    // How many changed pre-filled cells the rejection message names; all of them are counted. Default 20.
    @Value("${egov.excel.immutable-reject-max-listed:20}")
    private int immutableRejectMaxListed;

    // When true, the sole editable active/inactive (usage) column is validated server-side against the
    // allowed values {Active, Inactive}. Excel list-validation is bypassed on paste/drag-fill, so this is
    // the real gate against an out-of-list value. Default true.
    @Value("${egov.excel.usage-value-validation-enabled:true}")
    private boolean usageValueValidationEnabled;

    // When true, a row whose boundary selection did not resolve to a boundary code (an out-of-list name
    // entered via paste/drag-fill leaves the VLOOKUP code formula blank) fails validation instead of being
    // silently skipped. Default true.
    @Value("${egov.excel.boundary-selection-validation-enabled:true}")
    private boolean boundarySelectionValidationEnabled;

    @Value("${egov.excel.validation.error.color:#ff0000}")
    private String validationErrorColor;

    @Value("${egov.health.individual.host}")
    private String healthIndividualHost;

    @Value("${egov.health.individual.search.path}")
    private String healthIndividualSearchPath;

    @Value("${egov.facility.host}")
    private String facilityHost;

    @Value("${egov.facility.search.path}")
    private String facilitySearchPath;

    // Page size of the facility search by campaign root boundary (includeDescendants): every call carries the whole
    // boundary list below the root, so few large pages are much faster than many small ones
    @Value("${egov.facility.search.descendants.page.size:1000}")
    private Integer facilitySearchDescendantsPageSize;

    @Value("${egov.attendance.host}")
    private String attendanceHost;

    @Value("${egov.attendance.register.search.path}")
    private String attendanceRegisterSearchPath;

    @Value("${egov.attendance.attendee.search.path}")
    private String attendanceAttendeeSearchPath;

    @Value("${egov.attendance.staff.search.path}")
    private String attendanceStaffSearchPath;

    @Value("${egov.attendance.attendee.search.page.size:500}")
    private int attendanceAttendeeSearchPageSize;

    @Value("${egov.attendance.staff.search.page.size:100}")
    private int attendanceStaffSearchPageSize;

    @Value("${egov.attendance.register.search.batch.size:100}")
    private int attendanceRegisterSearchBatchSize;

    @Value("${egov.attendance.register.search.parallel.calls:5}")
    private int attendanceRegisterSearchParallelCalls;

    // Bounded concurrency for the user existence searches (phone/username) in UserValidationProcessor.
    // At large row counts these run as many 50-id batches; firing them with bounded parallelism instead
    // of sequentially is the dominant scale win for unified-console validation.
    @Value("${egov.excel.user.search.parallel.calls:20}")
    private int userSearchParallelCalls;

    // Number of phone/username ids per individual-search call. Fewer, larger batches mean fewer HTTP
    // round-trips. Default 100 (verified working in-app; ~halves the round-trips vs 50). The individual
    // search now paginates results, so a batch can never silently truncate matches; the only ceiling is
    // the individual-search API's per-query id-list cap (100 confirmed safe; raise with care).
    @Value("${egov.excel.user.search.batch.size:100}")
    private int userSearchBatchSize;

    @Value("${egov.hrms.host}")
    private String hrmsHost;

    @Value("${egov.hrms.employee.search.path}")
    private String hrmsEmployeeSearchPath;

    @Value("${egov.hrms.employee.search.parallel.calls:100}")
    private int hrmsEmployeeSearchParallelCalls;

    @Value("${egov.worker.registry.host}")
    private String workerRegistryHost;

    @Value("${egov.worker.registry.search.path}")
    private String workerRegistrySearchPath;

    @Value("${egov.worker.registry.search.batch.size:100}")
    private int workerRegistrySearchBatchSize;

    @Value("${app.timezone:UTC}")
    private String serverTimezone;

    private String defaultHeaderColor = "#93c47d";

    public ZoneId getServerZoneId() {
        return ZoneId.of(serverTimezone);
    }

    public String getHierarchySearchUrl() {
        return boundaryHost + hierarchySearchPath;
    }

    public String getRelationshipSearchUrl() {
        return boundaryHost + relationshipSearchPath;
    }

    public String getMdmsSearchUrl() {
        return mdmsHost + mdmsSearchPath;
    }

    public String getPdiBoundaryPopulationSearchUrl() {
        return pdiHost + pdiBoundaryPopulationSearchPath;
    }

    public String getCampaignDataSearchUrl() {
        return campaignHost + campaignDataSearchPath;
    }

    public String getFacilitySearchUrl() {
        return facilityHost + facilitySearchPath;
    }

    public String getAttendanceRegisterSearchUrl() {
        return attendanceHost + attendanceRegisterSearchPath;
    }

    public String getAttendanceAttendeeSearchUrl() {
        return attendanceHost + attendanceAttendeeSearchPath;
    }

    public String getAttendanceStaffSearchUrl() {
        return attendanceHost + attendanceStaffSearchPath;
    }

    public int getAttendanceAttendeeSearchPageSize() {
        return attendanceAttendeeSearchPageSize;
    }

    public int getAttendanceStaffSearchPageSize() {
        return attendanceStaffSearchPageSize;
    }

    public String getWorkerRegistrySearchUrl() {
        return workerRegistryHost + workerRegistrySearchPath;
    }

    public String getHrmsEmployeeSearchUrl() {
        return hrmsHost + hrmsEmployeeSearchPath;
    }
}