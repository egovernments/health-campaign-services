package org.egov.excelingestion.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.egov.excelingestion.service.MDMSConfigService.ATTENDANCE_APPROVER_SHEET;
import static org.egov.excelingestion.service.MDMSConfigService.ATTENDANCE_MARKER_SHEET;
import static org.egov.excelingestion.service.MDMSConfigService.ATTENDANCE_WORKER_SHEET;
import static org.egov.excelingestion.service.MDMSConfigService.FALLBACK_ATTENDANCE_ROLE_CONFIG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MDMSConfigServiceTest {

    private static final Map<String, List<String>> LIBERIA_ROLE_CONFIG = Map.of(
            ATTENDANCE_WORKER_SHEET, List.of("DISTRIBUTOR", "REGISTRAR", "FIELD_SUPPORT",
                    "HEALTH_FACILITY_WORKER", "DISTRICT_SUPERVISOR", "CAMPAIGN_SUPERVISOR"),
            ATTENDANCE_MARKER_SHEET, List.of("TEAM_SUPERVISOR")
    );

    @Mock
    private MDMSService mdmsService;

    private MDMSConfigService service;

    @BeforeEach
    void setUp() {
        service = new MDMSConfigService(mdmsService, new ObjectMapper());
    }

    private void stubMdms(Object roleConfig) {
        when(mdmsService.searchMDMS(any(), anyString(), anyString(), any(), anyInt(), anyInt()))
                .thenReturn(List.of(Map.of("data", Map.of("attendanceRoleConfig", roleConfig))));
    }

    @Test
    void presentKeyIsUsedExactlyAndMissingKeyGetsFullFallback() {
        stubMdms(LIBERIA_ROLE_CONFIG);

        Map<String, List<String>> resolved = service.getAttendanceRoleConfig(null, "lr");

        assertEquals(LIBERIA_ROLE_CONFIG.get(ATTENDANCE_WORKER_SHEET), resolved.get(ATTENDANCE_WORKER_SHEET));
        assertEquals(List.of("TEAM_SUPERVISOR"), resolved.get(ATTENDANCE_MARKER_SHEET));
        assertEquals(List.of("PROXIMITY_SUPERVISOR", "CAMPAIGN_SUPERVISOR"), resolved.get(ATTENDANCE_APPROVER_SHEET));
    }

    @Test
    void liberiaCampaignSupervisorLandsOnApproverByPriority() {
        Map<String, String> roleToSheet = MDMSConfigService.toRoleToSheetMap(
                MDMSConfigService.mergeAttendanceRoleConfig(LIBERIA_ROLE_CONFIG));

        assertEquals(ATTENDANCE_APPROVER_SHEET, roleToSheet.get("CAMPAIGN_SUPERVISOR"));
        assertEquals(ATTENDANCE_APPROVER_SHEET, roleToSheet.get("PROXIMITY_SUPERVISOR"));
        assertEquals(ATTENDANCE_MARKER_SHEET, roleToSheet.get("TEAM_SUPERVISOR"));
        assertEquals(ATTENDANCE_WORKER_SHEET, roleToSheet.get("DISTRICT_SUPERVISOR"));
        assertEquals(null, roleToSheet.get("WAREHOUSE_MANAGER"));
    }

    @Test
    void explicitEmptyListMeansNoRoles() {
        stubMdms(Map.of(ATTENDANCE_APPROVER_SHEET, List.of()));

        assertEquals(List.of(), service.getAttendanceRoleConfig(null, "lr").get(ATTENDANCE_APPROVER_SHEET));
    }

    @Test
    void rolesAreTrimmedUppercasedAndDeduped() {
        stubMdms(Map.of(ATTENDANCE_MARKER_SHEET, List.of(" team_supervisor ", "TEAM_SUPERVISOR", "")));

        assertEquals(List.of("TEAM_SUPERVISOR"), service.getAttendanceRoleConfig(null, "lr").get(ATTENDANCE_MARKER_SHEET));
    }

    @Test
    void noMdmsRecordGivesFullFallback() {
        when(mdmsService.searchMDMS(any(), anyString(), anyString(), any(), anyInt(), anyInt())).thenReturn(List.of());

        assertEquals(FALLBACK_ATTENDANCE_ROLE_CONFIG, service.getAttendanceRoleConfig(null, "lr"));
    }

    @Test
    void mdmsFailureGivesFullFallback() {
        when(mdmsService.searchMDMS(any(), anyString(), anyString(), any(), anyInt(), anyInt()))
                .thenThrow(new RuntimeException("mdms down"));

        assertEquals(FALLBACK_ATTENDANCE_ROLE_CONFIG, service.getAttendanceRoleConfig(null, "lr"));
    }
}
