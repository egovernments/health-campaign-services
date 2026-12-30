package org.egov.stock.validator;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.egov.common.models.Error;
import org.egov.common.models.core.AdditionalFields;
import org.egov.common.models.core.Field;
import org.egov.common.models.stock.Stock;
import org.egov.common.models.stock.StockBulkRequest;
import org.egov.common.validator.Validator;
import org.egov.stock.helper.StockTestBuilder;
import org.egov.stock.repository.StockRepository;
import org.egov.stock.validator.stock.SReturnStatusValidator;
import org.egov.stock.validator.stock.SRowVersionValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ReturnStatusValidatorTest {

    @Mock
    private StockRepository stockRepository;

    private SReturnStatusValidator validator;

    @BeforeEach
    void setUp() {
        validator = new SReturnStatusValidator(stockRepository);
    }

    @Test
    @DisplayName("should refuse to change a return that is already accepted or rejected")
    void shouldRefuseToChangeFinalStatus() throws Exception {
        assertEquals("INVALID_STOCK_STATUS_CHANGE", errorCode(stock("RETURNED", "ACCEPTED"), stock("RETURNED", "REJECTED")));
        assertEquals("INVALID_STOCK_STATUS_CHANGE", errorCode(stock("RETURNED", "REJECTED"), stock("RETURNED", "ACCEPTED")));
        assertEquals("INVALID_STOCK_STATUS_CHANGE", errorCode(stock("RETURNED", "ACCEPTED"), stock("RETURNED", "IN_TRANSIT")));
    }

    @Test
    @DisplayName("should refuse to remove the status of a return that is already accepted")
    void shouldRefuseToRemoveFinalStatus() throws Exception {
        assertEquals("INVALID_STOCK_STATUS_CHANGE", errorCode(stock("RETURNED", "ACCEPTED"), stock("RETURNED", null)));
        assertEquals("INVALID_STOCK_STATUS_CHANGE", errorCode(stock("RETURNED", "ACCEPTED"), stock(null, null)));
    }

    @Test
    @DisplayName("should allow the same status again and the first accept or reject")
    void shouldAllowSameStatusAndFirstDecision() throws Exception {
        assertEquals(null, errorCode(stock("RETURNED", "ACCEPTED"), stock("RETURNED", "ACCEPTED")));
        assertEquals(null, errorCode(stock("RETURNED", "REJECTED"), stock("RETURNED", "REJECTED")));
        assertEquals(null, errorCode(stock("RETURNED", "IN_TRANSIT"), stock("RETURNED", "ACCEPTED")));
        assertEquals(null, errorCode(stock("RETURNED", null), stock("RETURNED", "REJECTED")));
    }

    @Test
    @DisplayName("should not check records that are not returns")
    void shouldNotCheckOtherRecords() throws Exception {
        assertEquals(null, errorCode(stock("ISSUED", "ACCEPTED"), stock("ISSUED", "REJECTED")));
        assertEquals(null, errorCode(stock(null, null), stock("RETURNED", "REJECTED")));
    }

    @Test
    @DisplayName("should refuse only the wrong record of a bulk request")
    void shouldRefuseOnlyTheWrongRecord() throws Exception {
        Stock good = stock("RETURNED", "ACCEPTED");
        good.setClientReferenceId("ref-2");
        Stock storedGood = stock("RETURNED", "IN_TRANSIT");
        storedGood.setClientReferenceId("ref-2");
        Stock wrong = stock("RETURNED", "REJECTED");
        whenStored(stock("RETURNED", "ACCEPTED"), storedGood);

        Map<Stock, List<Error>> errors = validator.validate(StockBulkRequest.builder().stock(Arrays.asList(wrong, good)).build());

        assertEquals(1, errors.size());
        assertTrue(errors.containsKey(wrong));
        assertEquals(Boolean.FALSE, good.getHasErrors());
    }

    @Test
    @DisplayName("should skip records that already have an error")
    void shouldSkipRecordsWithErrors() {
        Stock update = stock("RETURNED", "REJECTED");
        update.setHasErrors(true);

        assertTrue(validator.validate(StockBulkRequest.builder().stock(Collections.singletonList(update)).build()).isEmpty());
        verifyNoInteractions(stockRepository);
    }

    @Test
    @DisplayName("should run before the row version check, which puts the database copy back in the cache")
    void shouldRunBeforeRowVersionCheck() {
        List<Validator<StockBulkRequest, Stock>> validators = Arrays.asList(new SRowVersionValidator(stockRepository), validator);
        AnnotationAwareOrderComparator.sort(validators);

        assertEquals(SReturnStatusValidator.class, validators.get(0).getClass());
    }

    private String errorCode(Stock stored, Stock update) throws Exception {
        whenStored(stored);
        Map<Stock, List<Error>> errors = validator.validate(StockBulkRequest.builder().stock(Collections.singletonList(update)).build());
        return errors.isEmpty() ? null : errors.get(update).get(0).getErrorCode();
    }

    private void whenStored(Stock... stored) throws Exception {
        lenient().when(stockRepository.findById(anyString(), anyList(), anyBoolean(), eq("clientReferenceId")))
                .thenReturn(Arrays.asList(stored));
    }

    private Stock stock(String entryType, String status) {
        Map<String, String> values = new HashMap<>();
        values.put("stockEntryType", entryType);
        values.put("status", status);
        List<Field> fields = values.entrySet().stream().filter(entry -> entry.getValue() != null)
                .map(entry -> Field.builder().key(entry.getKey()).value(entry.getValue()).build())
                .collect(Collectors.toList());
        Stock stock = StockTestBuilder.builder().withStock().withId("some-id").build();
        stock.setClientReferenceId("ref-1");
        stock.setAdditionalFields(fields.isEmpty() ? null : AdditionalFields.builder().fields(fields).build());
        return stock;
    }
}
