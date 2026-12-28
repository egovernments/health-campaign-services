jest.mock('../utils/logger', () => ({
    logger: { info: jest.fn(), error: jest.fn(), warn: jest.fn(), debug: jest.fn() },
}));
jest.mock('../config', () => ({
    __esModule: true,
    default: {
        workerRegistry: {
            paymentFieldSchemaCode: 'HCM-ADMIN-CONSOLE.schemas',
            paymentFieldSchemaName: 'user-microplan-ingestion',
        },
    },
}));
jest.mock('../api/coreApis', () => ({
    searchMDMSDataViaV2Api: jest.fn(),
}));

import { searchMDMSDataViaV2Api } from '../api/coreApis';
import { TenantId } from '../config/models/brandedTypes';
import {
    DEFAULT_PAYMENT_FIELD_RULES,
    PaymentFieldRules,
    extractPaymentFieldRules,
    getPaymentFieldRules,
    validatePaymentFields,
} from '../utils/paymentValidationUtils';

const TENANT = 'mz' as TenantId;

function schemaData(bankAccountPattern: string | undefined, errorMessage?: string): Record<string, unknown> {
    return {
        title: 'user-microplan-ingestion',
        properties: {
            enumProperties: [{ name: 'HCM_ADMIN_CONSOLE_USER_PAYMENT_PROVIDER', enum: ['BANK', 'MTN'] }],
            stringProperties: [
                { name: 'HCM_ADMIN_CONSOLE_USER_BANK_ACCOUNT', pattern: bankAccountPattern, errorMessage },
                { name: 'HCM_ADMIN_CONSOLE_USER_BANK_CODE', pattern: '^[0-9]{5}$' },
                { name: 'HCM_ADMIN_CONSOLE_USER_BENEFICIARY_CODE', pattern: '^[A-Z]{2}[0-9]+$' },
            ],
        },
    };
}

const bankWorker = (overrides: Record<string, string>): Record<string, string> => ({
    paymentProvider: 'BANK',
    payeeName: 'John Doe',
    beneficiaryCode: 'ABC123',
    bankAccount: '1234567890',
    bankCode: '123',
    ...overrides,
});

describe('extractPaymentFieldRules', () => {
    it('reads the three patterns from any property group', () => {
        const rules = extractPaymentFieldRules(schemaData('^[0-9]{9}$'));
        expect(rules.bankAccount.pattern.test('123456789')).toBe(true);
        expect(rules.bankCode.pattern.test('12345')).toBe(true);
        expect(rules.beneficiaryCode.pattern.test('AB12')).toBe(true);
    });

    it('uses the MDMS errorMessage when present', () => {
        const rules = extractPaymentFieldRules(schemaData('^[0-9]{9}$', 'Bank Account must be 9 digits'));
        expect(rules.bankAccount.message).toBe('Bank Account must be 9 digits');
    });

    it('keeps the default message when MDMS has none', () => {
        const rules = extractPaymentFieldRules(schemaData('^[0-9]{9}$'));
        expect(rules.bankAccount.message).toBe(DEFAULT_PAYMENT_FIELD_RULES.bankAccount.message);
    });

    it('falls back to the default rule when a field has no pattern', () => {
        const rules = extractPaymentFieldRules(schemaData(undefined));
        expect(rules.bankAccount).toBe(DEFAULT_PAYMENT_FIELD_RULES.bankAccount);
    });

    it('falls back to the default rule when the pattern is not a valid regex', () => {
        const rules = extractPaymentFieldRules(schemaData('^[0-9{9}$'));
        expect(rules.bankAccount).toBe(DEFAULT_PAYMENT_FIELD_RULES.bankAccount);
    });

    it('returns all defaults for data without properties', () => {
        expect(extractPaymentFieldRules({ title: 'x' })).toEqual(DEFAULT_PAYMENT_FIELD_RULES);
        expect(extractPaymentFieldRules(undefined)).toEqual(DEFAULT_PAYMENT_FIELD_RULES);
    });
});

describe('getPaymentFieldRules', () => {
    afterEach(() => jest.clearAllMocks());

    it('searches the configured schema record for the tenant with caching on', async () => {
        jest.mocked(searchMDMSDataViaV2Api).mockResolvedValue({ mdms: [{ data: schemaData('^[0-9]{9}$') }] } as never);
        await getPaymentFieldRules(TENANT);
        expect(searchMDMSDataViaV2Api).toHaveBeenCalledWith({
            MdmsCriteria: {
                tenantId: 'mz',
                schemaCode: 'HCM-ADMIN-CONSOLE.schemas',
                uniqueIdentifiers: ['user-microplan-ingestion'],
            },
        }, true);
    });

    it('returns the tenant patterns from MDMS', async () => {
        jest.mocked(searchMDMSDataViaV2Api).mockResolvedValue({ mdms: [{ data: schemaData('^[0-9]{9}$') }] } as never);
        const rules = await getPaymentFieldRules(TENANT);
        expect(rules.bankAccount.pattern.test('123456789')).toBe(true);
        expect(rules.bankAccount.pattern.test('1234567890')).toBe(false);
    });

    it('returns the defaults when the schema record is missing', async () => {
        jest.mocked(searchMDMSDataViaV2Api).mockResolvedValue({ mdms: [] } as never);
        await expect(getPaymentFieldRules(TENANT)).resolves.toBe(DEFAULT_PAYMENT_FIELD_RULES);
    });

    it('returns the defaults when MDMS fails', async () => {
        jest.mocked(searchMDMSDataViaV2Api).mockRejectedValue(new Error('timeout'));
        await expect(getPaymentFieldRules(TENANT)).resolves.toBe(DEFAULT_PAYMENT_FIELD_RULES);
    });
});

describe('validatePaymentFields', () => {
    describe('with the default rules', () => {
        it('accepts a valid BANK worker', () => {
            expect(validatePaymentFields(bankWorker({}))).toEqual({ valid: true, errors: [] });
        });

        it('rejects a 9-digit bank account', () => {
            const result = validatePaymentFields(bankWorker({ bankAccount: '123456789' }));
            expect(result.errors).toEqual(['Bank Account must be exactly 10 digits.']);
        });

        it('accepts a blank bank code', () => {
            expect(validatePaymentFields(bankWorker({ bankCode: '' })).valid).toBe(true);
        });
    });

    describe('with tenant rules from MDMS', () => {
        const tenantRules: PaymentFieldRules = extractPaymentFieldRules(schemaData('^[0-9]{9}$', 'Bank Account must be 9 digits'));

        it('accepts a value matching the tenant pattern', () => {
            const result = validatePaymentFields(bankWorker({ bankAccount: '123456789', bankCode: '12345', beneficiaryCode: 'AB1' }), tenantRules);
            expect(result.valid).toBe(true);
        });

        it('reports the MDMS message for a value that no longer matches', () => {
            const result = validatePaymentFields(bankWorker({ bankAccount: '1234567890', bankCode: '12345', beneficiaryCode: 'AB1' }), tenantRules);
            expect(result.errors).toEqual(['Bank Account must be 9 digits']);
        });

        it('keeps the required checks unchanged', () => {
            const result = validatePaymentFields(bankWorker({ bankAccount: '', beneficiaryCode: '', payeeName: '' }), tenantRules);
            expect(result.errors).toEqual(expect.arrayContaining([
                'Payee Name is required for BANK payment provider.',
                'Beneficiary Code is required for BANK payment provider.',
                'Bank Account is required for BANK payment provider.',
            ]));
        });
    });

    it('leaves MTN workers to the presence checks only', () => {
        const result = validatePaymentFields({ paymentProvider: 'MTN', payeeName: 'José', payeePhoneNumber: '' });
        expect(result.errors).toEqual(['Payee Phone Number is required for MTN payment provider.']);
    });
});
