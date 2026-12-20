package org.egov.workerregistry.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.egov.common.contract.request.RequestInfo;
import org.egov.tracer.model.CustomException;
import org.egov.workerregistry.config.WorkerRegistryConfiguration;
import org.egov.workerregistry.repository.ServiceRequestRepository;
import org.egov.workerregistry.service.PaymentFieldRuleService.PaymentFieldRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaymentFieldRuleServiceTest {

    private static final RequestInfo REQUEST_INFO = RequestInfo.builder().build();

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ServiceRequestRepository repository;
    private AtomicLong nowMillis;
    private PaymentFieldRuleService service;

    @BeforeEach
    void setUp() {
        repository = mock(ServiceRequestRepository.class);
        nowMillis = new AtomicLong(1_000_000L);
        WorkerRegistryConfiguration config = WorkerRegistryConfiguration.builder()
                .mdmsHost("http://mdms:8080/")
                .mdmsV2SearchEndpoint("egov-mdms-service/v2/_search")
                .paymentFieldSchemaCode("HCM-ADMIN-CONSOLE.schemas")
                .paymentFieldSchemaName("user-microplan-ingestion")
                .paymentFieldCacheTtlSeconds(300L)
                .build();
        Clock clock = new Clock() {
            public ZoneOffset getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return Instant.ofEpochMilli(nowMillis.get()); }
        };
        service = new PaymentFieldRuleService(repository, config, objectMapper, clock);
    }

    private static Map<String, Object> mdmsResponse(String bankAccountPattern, String errorMessage) {
        Map<String, Object> bankAccount = new java.util.HashMap<>();
        bankAccount.put("name", "HCM_ADMIN_CONSOLE_USER_BANK_ACCOUNT");
        bankAccount.put("pattern", bankAccountPattern);
        bankAccount.put("errorMessage", errorMessage);
        Map<String, Object> data = Map.of(
                "title", "user-microplan-ingestion",
                "properties", Map.of(
                        "enumProperties", List.of(Map.of("name", "HCM_ADMIN_CONSOLE_USER_PAYMENT_PROVIDER")),
                        "stringProperties", List.of(
                                bankAccount,
                                Map.of("name", "HCM_ADMIN_CONSOLE_USER_BANK_CODE", "pattern", "^[0-9]{5}$"),
                                Map.of("name", "HCM_ADMIN_CONSOLE_USER_BENEFICIARY_CODE", "pattern", "^[A-Z]{2}[0-9]+$"))));
        return Map.of("mdms", List.of(Map.of("data", data)));
    }

    @Test
    void readsTenantPatternsAndMessageFromMdms() {
        when(repository.fetchResult(any(), any())).thenReturn(mdmsResponse("^[0-9]{9}$", "Bank Account must be 9 digits"));

        PaymentFieldRules rules = service.getRules("mz", REQUEST_INFO);

        assertTrue(rules.bankAccount().matches("123456789"));
        assertFalse(rules.bankAccount().matches("1234567890"));
        assertEquals("Bank Account must be 9 digits", rules.bankAccount().message());
        assertTrue(rules.bankCode().matches("12345"));
        assertTrue(rules.beneficiaryCode().matches("AB12"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchesTheConfiguredRecordForTheTenant() {
        when(repository.fetchResult(any(), any())).thenReturn(mdmsResponse("^[0-9]{9}$", null));

        service.getRules("mz", REQUEST_INFO);

        ArgumentCaptor<StringBuilder> uri = ArgumentCaptor.forClass(StringBuilder.class);
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(repository).fetchResult(uri.capture(), body.capture());
        assertEquals("http://mdms:8080/egov-mdms-service/v2/_search", uri.getValue().toString());
        Map<String, Object> criteria = (Map<String, Object>) ((Map<String, Object>) body.getValue()).get("MdmsCriteria");
        assertEquals("mz", criteria.get("tenantId"));
        assertEquals("HCM-ADMIN-CONSOLE.schemas", criteria.get("schemaCode"));
        assertEquals(List.of("user-microplan-ingestion"), criteria.get("uniqueIdentifiers"));
    }

    @Test
    void keepsDefaultMessageWhenMdmsHasNone() {
        when(repository.fetchResult(any(), any())).thenReturn(mdmsResponse("^[0-9]{9}$", null));

        PaymentFieldRules rules = service.getRules("mz", REQUEST_INFO);

        assertEquals(PaymentFieldRuleService.DEFAULT_RULES.bankAccount().message(), rules.bankAccount().message());
    }

    @Test
    void usesDefaultForMissingOrInvalidPattern() {
        when(repository.fetchResult(any(), any())).thenReturn(mdmsResponse("^[0-9{9}$", null));

        PaymentFieldRules rules = service.getRules("mz", REQUEST_INFO);

        assertSame(PaymentFieldRuleService.DEFAULT_RULES.bankAccount(), rules.bankAccount());
    }

    @Test
    void cachesPerTenantUntilTtlExpires() {
        when(repository.fetchResult(any(), any())).thenReturn(mdmsResponse("^[0-9]{9}$", null));

        service.getRules("mz", REQUEST_INFO);
        service.getRules("mz", REQUEST_INFO);
        verify(repository, times(1)).fetchResult(any(), any());

        service.getRules("ng", REQUEST_INFO);
        verify(repository, times(2)).fetchResult(any(), any());

        nowMillis.addAndGet(301_000L);
        service.getRules("mz", REQUEST_INFO);
        verify(repository, times(3)).fetchResult(any(), any());
    }

    @Test
    void fallsBackToDefaultsWithoutCachingWhenMdmsFails() {
        when(repository.fetchResult(any(), any())).thenThrow(new CustomException("SERVICE_REQUEST_ERROR", "down"));

        assertSame(PaymentFieldRuleService.DEFAULT_RULES, service.getRules("mz", REQUEST_INFO));
        assertSame(PaymentFieldRuleService.DEFAULT_RULES, service.getRules("mz", REQUEST_INFO));
        verify(repository, times(2)).fetchResult(any(), any());
    }

    @Test
    void fallsBackToDefaultsWhenRecordIsMissing() {
        when(repository.fetchResult(any(), any())).thenReturn(Map.of("mdms", List.of()));

        assertSame(PaymentFieldRuleService.DEFAULT_RULES, service.getRules("mz", REQUEST_INFO));
    }

    @Test
    void usesDefaultsWithoutCallingMdmsForBlankTenant() {
        assertSame(PaymentFieldRuleService.DEFAULT_RULES, service.getRules("", REQUEST_INFO));
        verify(repository, never()).fetchResult(any(), any());
    }
}
