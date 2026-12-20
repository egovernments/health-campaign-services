package org.egov.workerregistry.validators;

import lombok.extern.slf4j.Slf4j;
import org.egov.common.models.Error;
import org.egov.common.validator.Validator;
import org.egov.workerregistry.constants.WorkerRegistryConstants;
import org.egov.workerregistry.service.PaymentFieldRuleService;
import org.egov.workerregistry.service.PaymentFieldRuleService.PaymentFieldRules;
import org.egov.workerregistry.web.models.Worker;
import org.egov.workerregistry.web.models.WorkerBulkRequest;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.egov.common.utils.CommonUtils.notHavingErrors;
import static org.egov.common.utils.CommonUtils.populateErrorDetails;

@Component
@Order(3)
@Slf4j
public class WPaymentProviderValidator implements Validator<WorkerBulkRequest, Worker> {

    private final PaymentFieldRuleService paymentFieldRuleService;

    public WPaymentProviderValidator(PaymentFieldRuleService paymentFieldRuleService) {
        this.paymentFieldRuleService = paymentFieldRuleService;
    }

    @Override
    public Map<Worker, List<Error>> validate(WorkerBulkRequest request) {
        Map<Worker, List<Error>> errorDetailsMap = new HashMap<>();
        if (CollectionUtils.isEmpty(request.getWorkers())) return errorDetailsMap;

        // One rule lookup per tenant per request; a bulk request normally carries a single tenant.
        Map<String, PaymentFieldRules> rulesByTenant = new HashMap<>();

        request.getWorkers().stream()
                .filter(notHavingErrors())
                .forEach(worker -> {
                    String provider = worker.getPaymentProvider();
                    if (!StringUtils.hasText(provider)) return;

                    if (WorkerRegistryConstants.PAYMENT_PROVIDER_BANK.equals(provider)) {
                        String tenantId = worker.getTenantId() != null ? worker.getTenantId() : "";
                        PaymentFieldRules rules = rulesByTenant.computeIfAbsent(tenantId,
                                t -> paymentFieldRuleService.getRules(t, request.getRequestInfo()));
                        validateBankFields(worker, rules, errorDetailsMap);
                    } else if (WorkerRegistryConstants.PAYMENT_PROVIDER_MTN.equals(provider)) {
                        validateMtnFields(worker, errorDetailsMap);
                    }
                });

        return errorDetailsMap;
    }

    private void validateBankFields(Worker worker, PaymentFieldRules rules, Map<Worker, List<Error>> errorDetailsMap) {
        if (!StringUtils.hasText(worker.getPayeeName())) {
            addError(worker, WorkerRegistryConstants.MISSING_PAYEE_NAME,
                    "Payee Name is required for Bank payment provider", errorDetailsMap);
        }
        if (!StringUtils.hasText(worker.getBeneficiaryCode())) {
            addError(worker, WorkerRegistryConstants.MISSING_BENEFICIARY_CODE,
                    "Beneficiary Code is required for Bank payment provider", errorDetailsMap);
        } else if (!rules.beneficiaryCode().matches(worker.getBeneficiaryCode())) {
            addError(worker, WorkerRegistryConstants.MISSING_BENEFICIARY_CODE,
                    rules.beneficiaryCode().message(), errorDetailsMap);
        }
        if (!StringUtils.hasText(worker.getBankAccount())) {
            addError(worker, WorkerRegistryConstants.MISSING_BANK_ACCOUNT,
                    "Bank Account is required for Bank payment provider", errorDetailsMap);
        } else if (!rules.bankAccount().matches(worker.getBankAccount())) {
            addError(worker, WorkerRegistryConstants.INVALID_BANK_ACCOUNT,
                    rules.bankAccount().message(), errorDetailsMap);
        }
        String bankCode = worker.getBankCode() != null ? worker.getBankCode() : "";
        if (!rules.bankCode().matches(bankCode)) {
            addError(worker, WorkerRegistryConstants.INVALID_BANK_CODE,
                    rules.bankCode().message(), errorDetailsMap);
        }
    }

    private void validateMtnFields(Worker worker, Map<Worker, List<Error>> errorDetailsMap) {
        if (!StringUtils.hasText(worker.getPayeePhoneNumber())) {
            addError(worker, WorkerRegistryConstants.MISSING_PAYEE_PHONE_NUMBER,
                    "Payee Phone Number is required for MTN payment provider", errorDetailsMap);
        }
        if (!StringUtils.hasText(worker.getPayeeName())) {
            addError(worker, WorkerRegistryConstants.MISSING_PAYEE_NAME,
                    "Payee Name is required for MTN payment provider", errorDetailsMap);
        }
    }

    private void addError(Worker worker, String code, String message, Map<Worker, List<Error>> errorDetailsMap) {
        Error error = Error.builder()
                .errorMessage(message)
                .errorCode(code)
                .type(Error.ErrorType.NON_RECOVERABLE)
                .build();
        populateErrorDetails(worker, error, errorDetailsMap);
    }
}
