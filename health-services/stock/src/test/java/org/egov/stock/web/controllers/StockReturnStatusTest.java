package org.egov.stock.web.controllers;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.egov.common.data.query.builder.SelectQueryBuilder;
import org.egov.common.models.core.AdditionalFields;
import org.egov.common.models.core.Field;
import org.egov.common.models.stock.Stock;
import org.egov.common.models.stock.StockRequest;
import org.egov.common.producer.Producer;
import org.egov.common.service.IdGenService;
import org.egov.stock.TestConfiguration;
import org.egov.stock.config.MainConfiguration;
import org.egov.stock.config.StockConfiguration;
import org.egov.stock.helper.StockRequestTestBuilder;
import org.egov.stock.helper.StockTestBuilder;
import org.egov.stock.repository.StockRepository;
import org.egov.stock.repository.rowmapper.StockRowMapper;
import org.egov.stock.service.StockReconciliationService;
import org.egov.stock.service.StockService;
import org.egov.stock.service.enrichment.StockEnrichmentService;
import org.egov.stock.validator.stock.SReturnStatusValidator;
import org.egov.stock.validator.stock.SRowVersionValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** What a caller of /v1/_update gets when a return was already accepted or rejected. */
@WebMvcTest(StockApiController.class)
@Import({TestConfiguration.class, StockService.class, StockRepository.class, StockRowMapper.class,
        SReturnStatusValidator.class, SRowVersionValidator.class, StockEnrichmentService.class})
class StockReturnStatusTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private StockReconciliationService stockReconciliationService;

    @MockBean
    private Producer producer;

    @MockBean
    private StockConfiguration configuration;

    @MockBean
    private IdGenService idGenService;

    @MockBean
    private SelectQueryBuilder selectQueryBuilder;

    @MockBean
    private NamedParameterJdbcTemplate jdbcTemplate;

    @MockBean
    private RedisTemplate<String, Object> redisTemplate;

    private Stock databaseRow;

    @BeforeEach
    void setUp() {
        // Same format as the real redis cache, so that reading a stock back from it is tested too.
        Jackson2JsonRedisSerializer<Object> redisFormat =
                new Jackson2JsonRedisSerializer<>(new MainConfiguration().redisObjectMapper(), Object.class);
        Map<Object, byte[]> cache = new HashMap<>();
        HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hash);
        when(hash.multiGet(anyString(), any())).thenAnswer(call -> ((Collection<?>) call.getArgument(1)).stream()
                .map(key -> redisFormat.deserialize(cache.get(key))).collect(Collectors.toList()));
        doAnswer(call -> {
            ((Map<?, ?>) call.getArgument(1)).forEach((key, value) -> cache.put(key, redisFormat.serialize(value)));
            return null;
        }).when(hash).putAll(anyString(), anyMap());
        when(jdbcTemplate.query(anyString(), anyMap(), any(RowMapper.class)))
                .thenAnswer(call -> Collections.singletonList(databaseRow));
        when(configuration.getUpdateStockTopic()).thenReturn("update-stock-topic");
        databaseRow = returnedStock("IN_TRANSIT", 1);
    }

    @Test
    @DisplayName("should refuse to reject a return that the database already has as accepted")
    void shouldRefuseWhenDatabaseHasFinalStatus() throws Exception {
        databaseRow = returnedStock("ACCEPTED", 2);

        assertRefused("INVALID_STOCK_STATUS_CHANGE", update("REJECTED", 2));
        assertEquals(202, update("ACCEPTED", 2).getStatus());
    }

    @Test
    @DisplayName("should refuse to reject a just accepted return while the database still has the old status")
    void shouldRefuseWhenDatabaseIsBehind() throws Exception {
        assertEquals(202, update("ACCEPTED", 1).getStatus());

        assertRefused("INVALID_STOCK_STATUS_CHANGE", update("REJECTED", 1));
    }

    @Test
    @DisplayName("should still refuse an old row version with the same code as before")
    void shouldRefuseOldRowVersion() throws Exception {
        databaseRow = returnedStock("IN_TRANSIT", 2);

        assertRefused("MISMATCHED_ROW_VERSION", update("ACCEPTED", 1));
    }

    private void assertRefused(String code, MockHttpServletResponse response) throws Exception {
        assertEquals(400, response.getStatus());
        JsonNode error = objectMapper.readTree(response.getContentAsString()).path("Errors").path(0);
        assertEquals("VALIDATION_ERROR", error.path("code").asText());
        assertTrue(error.path("message").asText().contains("errorCode=" + code), error.toString());
    }

    private MockHttpServletResponse update(String status, int rowVersion) throws Exception {
        StockRequest request = StockRequestTestBuilder.builder().withStock().withRequestInfo().build();
        request.setStock(returnedStock(status, rowVersion));
        return mockMvc.perform(post("/v1/_update").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request))).andReturn().getResponse();
    }

    private Stock returnedStock(String status, int rowVersion) {
        Stock stock = StockTestBuilder.builder().withStock().withId("some-id").build();
        stock.setClientReferenceId("ref-1");
        stock.setRowVersion(rowVersion);
        stock.setAdditionalFields(AdditionalFields.builder().version(1).fields(Arrays.asList(
                Field.builder().key("stockEntryType").value("RETURNED").build(),
                Field.builder().key("status").value(status).build())).build());
        return stock;
    }
}
