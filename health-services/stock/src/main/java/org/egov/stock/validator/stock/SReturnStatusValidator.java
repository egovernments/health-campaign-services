package org.egov.stock.validator.stock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;
import org.egov.common.exception.InvalidTenantIdException;
import org.egov.common.models.Error;
import org.egov.common.models.core.Field;
import org.egov.common.models.stock.Stock;
import org.egov.common.models.stock.StockBulkRequest;
import org.egov.common.utils.CommonUtils;
import org.egov.common.validator.Validator;
import org.egov.stock.repository.StockRepository;
import org.egov.tracer.model.CustomException;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import static org.egov.common.utils.CommonUtils.notHavingErrors;
import static org.egov.common.utils.CommonUtils.populateErrorDetails;
import static org.egov.common.utils.ValidatorUtils.getErrorForInvalidTenantId;
import static org.egov.stock.Constants.INVALID_STOCK_STATUS_CHANGE;

/**
 * A return that is already accepted or rejected keeps that status. Sending the same status again is allowed.
 * Runs before the row version check, because that check puts the database copy, which can be older, back in the cache.
 */
@Component
@Slf4j
@Order(3)
public class SReturnStatusValidator implements Validator<StockBulkRequest, Stock> {

    private static final Set<String> FINAL_STATUSES = Set.of("ACCEPTED", "REJECTED");

    private final StockRepository stockRepository;

    public SReturnStatusValidator(StockRepository stockRepository) {
        this.stockRepository = stockRepository;
    }

    @Override
    public Map<Stock, List<Error>> validate(StockBulkRequest request) {
        Map<Stock, List<Error>> errorDetailsMap = new HashMap<>();
        log.info("validating return status of stock");
        Map<String, Stock> updates = request.getStock().stream().filter(notHavingErrors())
                .collect(Collectors.toMap(Stock::getClientReferenceId, stock -> stock, (first, second) -> second));
        if (updates.isEmpty()) {
            return errorDetailsMap;
        }
        String tenantId = CommonUtils.getTenantId(request.getStock());
        try {
            // The cache is keyed by clientReferenceId and gets a new status before the database does.
            List<Stock> storedStocks = stockRepository.findById(tenantId, new ArrayList<>(updates.keySet()), false,
                    "clientReferenceId");
            for (Stock stored : storedStocks) {
                Stock update = updates.get(stored.getClientReferenceId());
                String status = fieldValue(stored, "status");
                if ("RETURNED".equals(fieldValue(stored, "stockEntryType")) && status != null
                        && FINAL_STATUSES.contains(status) && !status.equals(fieldValue(update, "status"))) {
                    populateErrorDetails(update, getErrorForStatusChange(status), errorDetailsMap);
                }
            }
        } catch (InvalidTenantIdException exception) {
            updates.values().forEach(stock -> populateErrorDetails(stock,
                    getErrorForInvalidTenantId(tenantId, exception), errorDetailsMap));
        }
        log.info("return status validation completed, total errors: {}", errorDetailsMap.size());
        return errorDetailsMap;
    }

    /** Last value wins when a key is repeated, same as in the stock index. */
    private String fieldValue(Stock stock, String key) {
        if (stock.getAdditionalFields() == null || stock.getAdditionalFields().getFields() == null) {
            return null;
        }
        String value = null;
        for (Field field : stock.getAdditionalFields().getFields()) {
            if (key.equals(field.getKey())) {
                value = field.getValue();
            }
        }
        return value;
    }

    private Error getErrorForStatusChange(String status) {
        String message = "Return is already " + status + ", its status cannot be changed";
        return Error.builder().errorMessage(message).errorCode(INVALID_STOCK_STATUS_CHANGE)
                .type(Error.ErrorType.NON_RECOVERABLE)
                .exception(new CustomException(INVALID_STOCK_STATUS_CHANGE, message)).build();
    }
}
