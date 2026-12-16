package org.egov.excelingestion.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.egov.common.contract.request.RequestInfo;
import org.egov.excelingestion.web.models.mdms.ExcelIngestionProcessData;
import org.egov.excelingestion.config.ProcessingConstants;
import org.egov.excelingestion.web.models.mdms.ExcelIngestionGenerateData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Service for caching MDMS configuration data with 5-minute TTL
 */
@Service
@Slf4j
public class MDMSConfigService {

    public static final String ATTENDANCE_WORKER_SHEET = "HCM_REGISTER_WORKER_SHEET";
    public static final String ATTENDANCE_MARKER_SHEET = "HCM_REGISTER_MARKER_SHEET";
    public static final String ATTENDANCE_APPROVER_SHEET = "HCM_REGISTER_APPROVER_SHEET";
    public static final List<String> ATTENDANCE_SHEET_PRIORITY =
            List.of(ATTENDANCE_APPROVER_SHEET, ATTENDANCE_MARKER_SHEET, ATTENDANCE_WORKER_SHEET);
    public static final Map<String, List<String>> FALLBACK_ATTENDANCE_ROLE_CONFIG = Map.of(
            ATTENDANCE_APPROVER_SHEET, List.of("PROXIMITY_SUPERVISOR", "CAMPAIGN_SUPERVISOR"),
            ATTENDANCE_MARKER_SHEET, List.of("TEAM_SUPERVISOR", "WAREHOUSE_MANAGER"),
            ATTENDANCE_WORKER_SHEET, List.of("DISTRIBUTOR", "REGISTRAR", "FIELD_SUPPORT", "HEALTH_FACILITY_WORKER")
    );

    private final MDMSService mdmsService;
    private final ObjectMapper objectMapper;

    public MDMSConfigService(MDMSService mdmsService, ObjectMapper objectMapper) {
        this.mdmsService = mdmsService;
        this.objectMapper = objectMapper;
    }

    /**
     * Get excel ingestion process configuration from MDMS with caching
     * 
     * @param requestInfo Request info
     * @param tenantId Tenant ID
     * @param uniqueIdentifier Unique identifier for the config (e.g., "unified-console-parse")
     * @return MDMS config data or null if not found
     */
    @Cacheable(value = "mdmsExcelIngestionProcess", key = "#tenantId + '_' + #uniqueIdentifier", 
               cacheManager = "cacheManager")
    public ExcelIngestionProcessData getExcelIngestionProcessConfig(RequestInfo requestInfo, String tenantId, 
                                                                  String uniqueIdentifier) {
        log.info("Fetching excel ingestion process config from MDMS for: {}", uniqueIdentifier);
        
        Map<String, Object> filters = new HashMap<>();
        filters.put("excelIngestionProcessName", uniqueIdentifier);
        
        List<Map<String, Object>> results = mdmsService.searchMDMS(
            requestInfo,
            tenantId,
            "HCM-ADMIN-CONSOLE.excelIngestionProcess",
            filters,
            1,
            0
        );
        
        if (!results.isEmpty()) {
            try {
                Map<String, Object> result = results.get(0);
                Map<String, Object> data = (Map<String, Object>) result.get("data");
                if (data != null) {
                    ExcelIngestionProcessData processData = objectMapper.convertValue(data, ExcelIngestionProcessData.class);
                    log.info("Found excel ingestion process config for: {}", uniqueIdentifier);
                    return processData;
                }
            } catch (Exception e) {
                log.error("Error converting MDMS data to ExcelIngestionProcessData for: {}", uniqueIdentifier, e);
            }
        }
        
        log.warn("No excel ingestion process config found for: {}", uniqueIdentifier);
        return null;
    }

    /**
     * Get excel ingestion generate configuration from MDMS with caching
     * 
     * @param requestInfo Request info
     * @param tenantId Tenant ID
     * @param uniqueIdentifier Unique identifier for the config (e.g., "unified-console")
     * @return MDMS config data or null if not found
     */
    @Cacheable(value = "mdmsExcelIngestionGenerate", key = "#tenantId + '_' + #uniqueIdentifier", 
               cacheManager = "cacheManager")
    public ExcelIngestionGenerateData getExcelIngestionGenerateConfig(RequestInfo requestInfo, String tenantId, 
                                                                    String uniqueIdentifier) {
        log.info("Fetching excel ingestion generate config from MDMS for: {}", uniqueIdentifier);
        
        Map<String, Object> filters = new HashMap<>();
        filters.put("excelIngestionGenerateName", uniqueIdentifier);
        
        List<Map<String, Object>> results = mdmsService.searchMDMS(
            requestInfo,
            tenantId,
            "HCM-ADMIN-CONSOLE.excelIngestionGenerate",
            filters,
            1,
            0
        );
        
        if (!results.isEmpty()) {
            try {
                Map<String, Object> result = results.get(0);
                Map<String, Object> data = (Map<String, Object>) result.get("data");
                if (data != null) {
                    ExcelIngestionGenerateData generateData = objectMapper.convertValue(data, ExcelIngestionGenerateData.class);
                    log.info("Found excel ingestion generate config for: {}", uniqueIdentifier);
                    return generateData;
                }
            } catch (Exception e) {
                log.error("Error converting MDMS data to ExcelIngestionGenerateData for: {}", uniqueIdentifier, e);
            }
        }
        
        log.warn("No excel ingestion generate config found for: {}", uniqueIdentifier);
        return null;
    }

    public Map<String, List<String>> getAttendanceRoleConfig(RequestInfo requestInfo, String tenantId) {
        Map<String, List<String>> configured = Map.of();
        try {
            ExcelIngestionGenerateData generateData = getExcelIngestionGenerateConfig(
                    requestInfo, tenantId, ProcessingConstants.MDMS_ATTENDANCE_REGISTER_ATTENDEE_CONFIG_NAME);
            if (generateData != null) configured = generateData.getAttendanceRoleConfig();
        } catch (Exception e) {
            log.warn("Failed to fetch attendanceRoleConfig from MDMS for tenant {}, using fallback: {}", tenantId, e.getMessage());
        }
        Map<String, List<String>> resolved = mergeAttendanceRoleConfig(configured);
        log.info("Attendance role config for tenant {}: {}", tenantId, resolved);
        return resolved;
    }

    public static Map<String, List<String>> mergeAttendanceRoleConfig(Map<String, List<String>> configured) {
        Map<String, List<String>> resolved = new LinkedHashMap<>();
        for (String sheet : ATTENDANCE_SHEET_PRIORITY) {
            List<String> roles = configured != null && configured.containsKey(sheet)
                    ? normalizeRoles(configured.get(sheet))
                    : FALLBACK_ATTENDANCE_ROLE_CONFIG.get(sheet);
            resolved.put(sheet, roles);
        }
        return resolved;
    }

    public static Map<String, String> toRoleToSheetMap(Map<String, List<String>> roleConfig) {
        Map<String, String> roleToSheet = new HashMap<>();
        List<String> overlapping = new ArrayList<>();
        for (String sheet : ATTENDANCE_SHEET_PRIORITY) {
            for (String role : roleConfig.getOrDefault(sheet, List.of())) {
                if (roleToSheet.putIfAbsent(role, sheet) != null) overlapping.add(role);
            }
        }
        if (!overlapping.isEmpty()) {
            log.warn("attendanceRoleConfig lists roles under more than one sheet (APPROVER > MARKER > WORKER wins): {}", overlapping);
        }
        return roleToSheet;
    }

    private static List<String> normalizeRoles(List<String> roles) {
        if (roles == null) return List.of();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String role : roles) {
            if (role == null) continue;
            String code = role.trim().toUpperCase(Locale.ROOT);
            if (!code.isEmpty()) normalized.add(code);
        }
        return List.copyOf(normalized);
    }
}
