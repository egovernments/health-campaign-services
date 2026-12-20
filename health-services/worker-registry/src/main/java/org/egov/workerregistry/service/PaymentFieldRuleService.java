package org.egov.workerregistry.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.egov.common.contract.request.RequestInfo;
import org.egov.workerregistry.config.WorkerRegistryConfiguration;
import org.egov.workerregistry.repository.ServiceRequestRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Supplies the per-tenant format rules for bank account, bank code and beneficiary code, read from the
 * admin-console user schema in MDMS (the same record the Excel upload validates against), so a tenant's
 * rule can change without a code change. Falls back to the built-in rules when MDMS cannot answer.
 */
@Slf4j
@Service
public class PaymentFieldRuleService {

    static final String BANK_ACCOUNT_FIELD = "HCM_ADMIN_CONSOLE_USER_BANK_ACCOUNT";
    static final String BANK_CODE_FIELD = "HCM_ADMIN_CONSOLE_USER_BANK_CODE";
    static final String BENEFICIARY_CODE_FIELD = "HCM_ADMIN_CONSOLE_USER_BENEFICIARY_CODE";

    public static final PaymentFieldRules DEFAULT_RULES = new PaymentFieldRules(
            new PaymentFieldRule(Pattern.compile("^[0-9]{10}$"), "Bank Account must be exactly 10 digits"),
            new PaymentFieldRule(Pattern.compile("^$|^[0-9]{3}$|^[0-9]{9}$"), "Bank Code must be blank, 3 digits, or 9 digits"),
            new PaymentFieldRule(Pattern.compile("^[A-Za-z0-9]{1,35}$"), "Beneficiary Code must be alphanumeric and max 35 characters"));

    /** The format a field must match and the error message returned when it does not. */
    public record PaymentFieldRule(Pattern pattern, String message) {
        public boolean matches(String value) {
            return pattern.matcher(value).matches();
        }
    }

    public record PaymentFieldRules(PaymentFieldRule bankAccount, PaymentFieldRule bankCode,
                                    PaymentFieldRule beneficiaryCode) {
    }

    private record CachedRules(PaymentFieldRules rules, long expiresAtMillis) {
    }

    private final ServiceRequestRepository serviceRequestRepository;
    private final WorkerRegistryConfiguration config;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Map<String, CachedRules> cache = new ConcurrentHashMap<>();

    @Autowired
    public PaymentFieldRuleService(ServiceRequestRepository serviceRequestRepository,
                                   WorkerRegistryConfiguration config, ObjectMapper objectMapper) {
        this(serviceRequestRepository, config, objectMapper, Clock.systemUTC());
    }

    PaymentFieldRuleService(ServiceRequestRepository serviceRequestRepository,
                            WorkerRegistryConfiguration config, ObjectMapper objectMapper, Clock clock) {
        this.serviceRequestRepository = serviceRequestRepository;
        this.config = config;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * Returns the tenant's rules, cached for the configured TTL. A failed or empty MDMS answer is not
     * cached, so the defaults are used only until MDMS answers again.
     */
    public PaymentFieldRules getRules(String tenantId, RequestInfo requestInfo) {
        if (!StringUtils.hasText(tenantId)) return DEFAULT_RULES;

        long now = clock.millis();
        CachedRules cached = cache.get(tenantId);
        if (cached != null && cached.expiresAtMillis() > now) return cached.rules();

        Optional<PaymentFieldRules> loaded = loadFromMdms(tenantId, requestInfo);
        if (loaded.isEmpty()) return DEFAULT_RULES;

        Long ttlSeconds = config.getPaymentFieldCacheTtlSeconds();
        long ttlMillis = ttlSeconds == null ? 0L : Math.max(0L, ttlSeconds) * 1000L;
        cache.put(tenantId, new CachedRules(loaded.get(), now + ttlMillis));
        return loaded.get();
    }

    private Optional<PaymentFieldRules> loadFromMdms(String tenantId, RequestInfo requestInfo) {
        try {
            Object response = serviceRequestRepository.fetchResult(
                    new StringBuilder(config.getMdmsHost() + config.getMdmsV2SearchEndpoint()),
                    buildSearchRequest(tenantId, requestInfo));
            JsonNode schemaData = objectMapper.valueToTree(response).path("mdms").path(0).path("data");
            if (schemaData.isMissingNode() || schemaData.isNull()) {
                log.warn("MDMS schema {} not found for tenant {}; using default payment field patterns",
                        config.getPaymentFieldSchemaName(), tenantId);
                return Optional.empty();
            }
            return Optional.of(extractRules(schemaData));
        } catch (Exception e) {
            log.warn("Could not load payment field patterns from MDMS for tenant {}; using defaults: {}",
                    tenantId, e.getMessage());
            return Optional.empty();
        }
    }

    private Map<String, Object> buildSearchRequest(String tenantId, RequestInfo requestInfo) {
        Map<String, Object> criteria = new HashMap<>();
        criteria.put("tenantId", tenantId);
        criteria.put("schemaCode", config.getPaymentFieldSchemaCode());
        criteria.put("uniqueIdentifiers", List.of(config.getPaymentFieldSchemaName()));
        criteria.put("limit", 1);
        criteria.put("offset", 0);

        Map<String, Object> request = new HashMap<>();
        request.put("RequestInfo", requestInfo);
        request.put("MdmsCriteria", criteria);
        return request;
    }

    /** Reads the three field patterns from the schema data; a field without a usable pattern keeps its default. */
    static PaymentFieldRules extractRules(JsonNode schemaData) {
        return new PaymentFieldRules(
                toRule(schemaData, BANK_ACCOUNT_FIELD, DEFAULT_RULES.bankAccount()),
                toRule(schemaData, BANK_CODE_FIELD, DEFAULT_RULES.bankCode()),
                toRule(schemaData, BENEFICIARY_CODE_FIELD, DEFAULT_RULES.beneficiaryCode()));
    }

    private static PaymentFieldRule toRule(JsonNode schemaData, String fieldName, PaymentFieldRule fallback) {
        JsonNode property = findProperty(schemaData, fieldName);
        String pattern = property == null ? null : property.path("pattern").asText(null);
        if (!StringUtils.hasText(pattern)) {
            log.warn("No MDMS pattern for {}; using the default pattern", fieldName);
            return fallback;
        }
        try {
            String errorMessage = property.path("errorMessage").asText(null);
            String message = StringUtils.hasText(errorMessage) ? errorMessage : fallback.message();
            return new PaymentFieldRule(Pattern.compile(pattern), message);
        } catch (PatternSyntaxException e) {
            log.warn("Invalid MDMS pattern for {}; using the default pattern", fieldName);
            return fallback;
        }
    }

    private static JsonNode findProperty(JsonNode schemaData, String fieldName) {
        Iterator<JsonNode> groups = schemaData.path("properties").elements();
        while (groups.hasNext()) {
            JsonNode group = groups.next();
            if (!group.isArray()) continue;
            for (JsonNode property : group) {
                if (fieldName.equals(property.path("name").asText(null))) return property;
            }
        }
        return null;
    }
}
