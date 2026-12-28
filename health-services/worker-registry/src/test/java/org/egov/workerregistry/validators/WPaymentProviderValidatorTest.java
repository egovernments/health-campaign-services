package org.egov.workerregistry.validators;

import org.egov.common.contract.request.RequestInfo;
import org.egov.common.models.Error;
import org.egov.workerregistry.constants.WorkerRegistryConstants;
import org.egov.workerregistry.service.PaymentFieldRuleService;
import org.egov.workerregistry.service.PaymentFieldRuleService.PaymentFieldRule;
import org.egov.workerregistry.service.PaymentFieldRuleService.PaymentFieldRules;
import org.egov.workerregistry.web.models.Worker;
import org.egov.workerregistry.web.models.WorkerBulkRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WPaymentProviderValidatorTest {

    private static final PaymentFieldRules NINE_DIGIT_RULES = new PaymentFieldRules(
            new PaymentFieldRule(Pattern.compile("^[0-9]{9}$"), "Bank Account must be 9 digits"),
            PaymentFieldRuleService.DEFAULT_RULES.bankCode(),
            PaymentFieldRuleService.DEFAULT_RULES.beneficiaryCode());

    private PaymentFieldRuleService ruleService;
    private WPaymentProviderValidator validator;

    @BeforeEach
    void setUp() {
        ruleService = mock(PaymentFieldRuleService.class);
        when(ruleService.getRules(any(), any())).thenReturn(PaymentFieldRuleService.DEFAULT_RULES);
        validator = new WPaymentProviderValidator(ruleService);
    }

    private static Worker bankWorker(String tenantId, String bankAccount, String bankCode, String beneficiaryCode) {
        Worker worker = Worker.builder()
                .name("Worker")
                .paymentProvider("BANK")
                .payeeName("John Doe")
                .bankAccount(bankAccount)
                .bankCode(bankCode)
                .beneficiaryCode(beneficiaryCode)
                .build();
        worker.setTenantId(tenantId);
        return worker;
    }

    private static WorkerBulkRequest request(Worker... workers) {
        return WorkerBulkRequest.builder()
                .requestInfo(RequestInfo.builder().build())
                .workers(new ArrayList<>(List.of(workers)))
                .build();
    }

    private static List<String> codes(Map<Worker, List<Error>> errors, Worker worker) {
        return errors.getOrDefault(worker, List.of()).stream().map(Error::getErrorCode).toList();
    }

    @Test
    void acceptsValidWorkerWithDefaultRules() {
        Worker worker = bankWorker("mz", "1234567890", "", "ABC123");

        assertTrue(validator.validate(request(worker)).isEmpty());
    }

    @Test
    void appliesTheTenantPatternAndMessage() {
        when(ruleService.getRules(eq("gb"), any())).thenReturn(NINE_DIGIT_RULES);
        Worker nineDigits = bankWorker("gb", "123456789", "", "ABC123");
        Worker tenDigits = bankWorker("gb", "1234567890", "", "ABC123");

        Map<Worker, List<Error>> errors = validator.validate(request(nineDigits, tenDigits));

        assertTrue(codes(errors, nineDigits).isEmpty());
        assertEquals(List.of(WorkerRegistryConstants.INVALID_BANK_ACCOUNT), codes(errors, tenDigits));
        assertEquals("Bank Account must be 9 digits", errors.get(tenDigits).get(0).getErrorMessage());
    }

    @Test
    void keepsRequiredChecksAndErrorCodes() {
        Worker worker = bankWorker("mz", "", "12", "");
        worker.setPayeeName("");

        Map<Worker, List<Error>> errors = validator.validate(request(worker));

        assertEquals(List.of(
                WorkerRegistryConstants.MISSING_PAYEE_NAME,
                WorkerRegistryConstants.MISSING_BENEFICIARY_CODE,
                WorkerRegistryConstants.MISSING_BANK_ACCOUNT,
                WorkerRegistryConstants.INVALID_BANK_CODE), codes(errors, worker));
    }

    @Test
    void looksUpRulesOncePerTenantPerRequest() {
        validator.validate(request(
                bankWorker("mz", "1234567890", "", "A1"),
                bankWorker("mz", "1234567890", "", "A2"),
                bankWorker("ng", "1234567890", "", "A3")));

        verify(ruleService, times(1)).getRules(eq("mz"), any());
        verify(ruleService, times(1)).getRules(eq("ng"), any());
    }

    @Test
    void doesNotLoadRulesForMtnWorkers() {
        Worker mtn = Worker.builder().name("W").paymentProvider("MTN").payeeName("José").payeePhoneNumber("123").build();
        mtn.setTenantId("mz");

        assertTrue(validator.validate(request(mtn)).isEmpty());
        verify(ruleService, never()).getRules(any(), any());
    }
}
