package org.egov.workerregistry.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Required bank account digit count, per tenant.
 *
 * worker.bank.account.length.default            — length for tenants without an override (default 10)
 * worker.bank.account.length.tenant.overrides   — comma-separated "tenantId:length" pairs, e.g. "gabon:9,xx:12"
 *
 * A worker's tenant is matched exactly first, then by its state-level prefix
 * (the part before the first '.'), then falls back to the default.
 */
@Slf4j
@Component
public class BankAccountLengthConfig {

    private final int defaultLength;
    private final Map<String, Integer> tenantLengths;

    public BankAccountLengthConfig(
            @Value("${worker.bank.account.length.default:10}") int defaultLength,
            @Value("${worker.bank.account.length.tenant.overrides:}") String tenantOverrides) {
        this.defaultLength = defaultLength;
        this.tenantLengths = Collections.unmodifiableMap(parseOverrides(tenantOverrides));
        log.info("Bank account length: default={}, tenant overrides={}", defaultLength, tenantLengths);
    }

    public int getLength(String tenantId) {
        if (!StringUtils.hasText(tenantId)) {
            return defaultLength;
        }
        String tenant = tenantId.trim().toLowerCase(Locale.ROOT);
        Integer length = tenantLengths.get(tenant);
        if (length == null && tenant.contains(".")) {
            length = tenantLengths.get(tenant.substring(0, tenant.indexOf('.')));
        }
        return length != null ? length : defaultLength;
    }

    /** Parses "tenant:length,..." once at startup; malformed entries are skipped with a warning. */
    private static Map<String, Integer> parseOverrides(String overrides) {
        Map<String, Integer> lengths = new HashMap<>();
        if (!StringUtils.hasText(overrides)) {
            return lengths;
        }
        for (String entry : overrides.split(",")) {
            String[] parts = entry.split(":");
            if (parts.length != 2 || !StringUtils.hasText(parts[0])) {
                log.warn("Ignoring malformed bank account length override '{}'", entry);
                continue;
            }
            try {
                int length = Integer.parseInt(parts[1].trim());
                if (length <= 0) {
                    log.warn("Ignoring non-positive bank account length override '{}'", entry);
                    continue;
                }
                lengths.put(parts[0].trim().toLowerCase(Locale.ROOT), length);
            } catch (NumberFormatException e) {
                log.warn("Ignoring malformed bank account length override '{}'", entry);
            }
        }
        return lengths;
    }
}
