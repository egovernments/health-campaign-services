import config from "../config";
import { searchMDMSDataViaV2Api } from "../api/coreApis";
import { TenantId } from "../config/models/brandedTypes";
import { logger } from "./logger";

interface PaymentValidationResult {
    valid: boolean;
    errors: string[];
}

/** The format a payment field must match and the message logged when it does not. */
export interface PaymentFieldRule {
    pattern: RegExp;
    message: string;
}

export interface PaymentFieldRules {
    bankAccount: PaymentFieldRule;
    bankCode: PaymentFieldRule;
    beneficiaryCode: PaymentFieldRule;
}

type PaymentFieldKey = keyof PaymentFieldRules;

const SCHEMA_FIELD_NAMES: Record<PaymentFieldKey, string> = {
    bankAccount: "HCM_ADMIN_CONSOLE_USER_BANK_ACCOUNT",
    bankCode: "HCM_ADMIN_CONSOLE_USER_BANK_CODE",
    beneficiaryCode: "HCM_ADMIN_CONSOLE_USER_BENEFICIARY_CODE",
};

/** Used when MDMS has no usable pattern for a field, so validation never stops for want of configuration. */
export const DEFAULT_PAYMENT_FIELD_RULES: PaymentFieldRules = {
    bankAccount: { pattern: /^[0-9]{10}$/, message: "Bank Account must be exactly 10 digits." },
    bankCode: { pattern: /^$|^[0-9]{3}$|^[0-9]{9}$/, message: "Bank Code must be blank, 3 digits, or 9 digits." },
    beneficiaryCode: { pattern: /^[A-Za-z0-9]{1,35}$/, message: "Beneficiary Code must be alphanumeric and max 35 characters." },
};

function isRecord(value: unknown): value is Record<string, unknown> {
    return typeof value === "object" && value !== null && !Array.isArray(value);
}

function findSchemaProperty(schemaData: unknown, fieldName: string): Record<string, unknown> | undefined {
    if (!isRecord(schemaData) || !isRecord(schemaData.properties)) return undefined;
    for (const group of Object.values(schemaData.properties)) {
        if (!Array.isArray(group)) continue;
        const match: unknown = group.find((property: unknown) => isRecord(property) && property.name === fieldName);
        if (isRecord(match)) return match;
    }
    return undefined;
}

function toRule(schemaData: unknown, key: PaymentFieldKey): PaymentFieldRule {
    const fallback = DEFAULT_PAYMENT_FIELD_RULES[key];
    const property = findSchemaProperty(schemaData, SCHEMA_FIELD_NAMES[key]);
    const pattern = property?.pattern;
    if (typeof pattern !== "string" || !pattern) {
        logger.warn(`No MDMS pattern for ${SCHEMA_FIELD_NAMES[key]}; using the default pattern`);
        return fallback;
    }
    try {
        const errorMessage = property?.errorMessage;
        const message = typeof errorMessage === "string" && errorMessage ? errorMessage : fallback.message;
        return { pattern: new RegExp(pattern), message };
    } catch (error: unknown) {
        logger.warn(`Invalid MDMS pattern for ${SCHEMA_FIELD_NAMES[key]}; using the default pattern`);
        return fallback;
    }
}

/** Reads the bank account, bank code and beneficiary code patterns from the admin-console user schema data. */
export function extractPaymentFieldRules(schemaData: unknown): PaymentFieldRules {
    return {
        bankAccount: toRule(schemaData, "bankAccount"),
        bankCode: toRule(schemaData, "bankCode"),
        beneficiaryCode: toRule(schemaData, "beneficiaryCode"),
    };
}

/** Loads the tenant's payment field patterns from MDMS (Redis-cached); falls back to the defaults if MDMS cannot answer. */
export async function getPaymentFieldRules(tenantId: TenantId): Promise<PaymentFieldRules> {
    try {
        const response = await searchMDMSDataViaV2Api({
            MdmsCriteria: {
                tenantId,
                schemaCode: config.workerRegistry.paymentFieldSchemaCode,
                uniqueIdentifiers: [config.workerRegistry.paymentFieldSchemaName],
            },
        }, true);
        const schemaData: unknown = response?.mdms?.[0]?.data;
        if (!schemaData) {
            logger.warn(`MDMS schema ${config.workerRegistry.paymentFieldSchemaName} not found for tenant ${tenantId}; using default payment field patterns`);
            return DEFAULT_PAYMENT_FIELD_RULES;
        }
        return extractPaymentFieldRules(schemaData);
    } catch (error: unknown) {
        const reason = error instanceof Error ? error.message : String(error);
        logger.warn(`Could not load payment field patterns from MDMS for tenant ${tenantId}; using defaults: ${reason}`);
        return DEFAULT_PAYMENT_FIELD_RULES;
    }
}

/** Validates worker payment fields per provider (BANK requires payee/beneficiary/account, MTN requires phone/payee); returns collected errors. */
export function validatePaymentFields(workerData: {
    paymentProvider?: string;
    payeeName?: string;
    beneficiaryCode?: string;
    bankAccount?: string;
    bankCode?: string;
    payeePhoneNumber?: string;
}, rules: PaymentFieldRules = DEFAULT_PAYMENT_FIELD_RULES): PaymentValidationResult {
    const errors: string[] = [];
    const provider = workerData.paymentProvider?.trim() || "";

    if (provider === "BANK") {
        if (!workerData.payeeName?.trim()) {
            errors.push("Payee Name is required for BANK payment provider.");
        }
        if (!workerData.beneficiaryCode?.trim()) {
            errors.push("Beneficiary Code is required for BANK payment provider.");
        } else if (!rules.beneficiaryCode.pattern.test(workerData.beneficiaryCode.trim())) {
            errors.push(rules.beneficiaryCode.message);
        }
        if (!workerData.bankAccount?.trim()) {
            errors.push("Bank Account is required for BANK payment provider.");
        } else if (!rules.bankAccount.pattern.test(workerData.bankAccount.trim())) {
            errors.push(rules.bankAccount.message);
        }
        const bankCode = workerData.bankCode?.trim() || "";
        if (!rules.bankCode.pattern.test(bankCode)) {
            errors.push(rules.bankCode.message);
        }
    } else if (provider === "MTN") {
        if (!workerData.payeePhoneNumber?.trim()) {
            errors.push("Payee Phone Number is required for MTN payment provider.");
        }
        if (!workerData.payeeName?.trim()) {
            errors.push("Payee Name is required for MTN payment provider.");
        }
    }

    return { valid: errors.length === 0, errors };
}
