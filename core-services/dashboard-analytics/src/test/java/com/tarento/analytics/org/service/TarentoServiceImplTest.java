package com.tarento.analytics.org.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.ConfigurationLoader;
import com.tarento.analytics.dto.AggregateDto;
import com.tarento.analytics.dto.AggregateRequestDto;
import com.tarento.analytics.handler.IResponseHandler;
import com.tarento.analytics.handler.InsightsHandlerFactory;
import com.tarento.analytics.handler.ResponseHandlerFactory;
import com.tarento.analytics.service.QueryService;
import com.tarento.analytics.service.impl.RestService;
import com.tarento.analytics.utils.RemovedStaffFilter;
import com.tarento.analytics.utils.StockFacilityPager;

/** Requests with the record options (paging, filters, totals) are never cached and never accept a partial answer. */
@SpringJUnitConfig
class TarentoServiceImplTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String CHART = "{\"stock\":{\"chartType\":\"rawResponse\",\"queries\":[{\"module\":\"COMMON\","
			+ "\"indexName\":\"stock-index\",\"key\":\"stock\",\"transformData\":\"rawDocuments\"}]}}";

	@Configuration
	@EnableCaching
	static class Config {
		@Bean
		CacheManager cacheManager() {
			return new ConcurrentMapCacheManager("versions");
		}

		@Bean
		ClientService service() {
			return new TarentoServiceImpl();
		}
	}

	@MockBean
	private QueryService queryService;
	@MockBean
	private RestService restService;
	@MockBean
	private ConfigurationLoader configurationLoader;
	@MockBean
	private ResponseHandlerFactory responseHandlerFactory;
	@MockBean
	private InsightsHandlerFactory insightsHandlerFactory;
	@MockBean
	private MdmsApiMappings mdmsApiMappings;
	@MockBean
	private StockFacilityPager stockFacilityPager;
	@MockBean
	private RemovedStaffFilter removedStaffFilter;

	@Autowired
	private ClientService service;
	@Autowired
	private CacheManager cacheManager;
	private final IResponseHandler handler = mock(IResponseHandler.class);

	@BeforeEach
	void setUp() throws Exception {
		cacheManager.getCache("versions").clear();
		when(configurationLoader.get(anyString())).thenReturn((ObjectNode) MAPPER.readTree(CHART));
		when(queryService.getChartConfigurationQueryRaw(any(), any(), any(), any()))
				.thenAnswer(call -> MAPPER.createObjectNode());
		when(responseHandlerFactory.getInstance(any())).thenReturn(handler);
		when(handler.translate(any(), any())).thenReturn(new AggregateDto());
	}

	private JsonNode dataset(String request, String answer, int calls) throws Exception {
		when(restService.search(any(), any(), any())).thenReturn(answer == null ? null : MAPPER.readTree(answer));
		for (int i = 0; i < calls; i++) {
			AggregateRequestDto dto = MAPPER.readValue(request, AggregateRequestDto.class);
			dto.setVisualizationCode("stock");
			dto.setModuleLevel("HOME");
			dto.setFilters(new HashMap<>());
			dto.setHashKey(request.hashCode());
			service.getAggregatedData(dto, null);
		}
		ArgumentCaptor<ObjectNode> read = ArgumentCaptor.forClass(ObjectNode.class);
		verify(handler, times(calls)).translate(any(), read.capture());
		return read.getValue().at("/aggregations/stock");
	}

	@Test
	@DisplayName("a paged request is answered fresh each time")
	void pagedRequestsAreNotCached() throws Exception {
		dataset("{\"pagination\":{\"size\":10}}", "{\"_shards\":{\"failed\":0},\"hits\":{}}", 2);
	}

	@Test
	@DisplayName("an older request still uses the cache")
	void olderRequestsAreCached() throws Exception {
		dataset("{}", "{\"hits\":{}}", 1);
		AggregateRequestDto same = new AggregateRequestDto();
		same.setHashKey("{}".hashCode());
		service.getAggregatedData(same, null);
		verify(handler, times(1)).translate(any(), any());
	}

	@Test
	@DisplayName("an answer from only some of the shards is no answer")
	void partialAnswersAreRefused() throws Exception {
		String partial = "{\"_shards\":{\"total\":3,\"failed\":1},\"hits\":{}}";
		assertEquals(true, dataset("{\"transactionCounts\":true}", partial, 1).isNull());
	}

	@Test
	@DisplayName("an answer cut by the time limit is no answer")
	void timedOutAnswersAreRefused() throws Exception {
		assertEquals(true, dataset("{\"transactionCounts\":true}", "{\"timed_out\":true,\"hits\":{}}", 1).isNull());
	}

	@Test
	@DisplayName("an older request gets what it got before")
	void olderRequestsKeepPartialAnswers() throws Exception {
		assertEquals(true, dataset("{}", "{\"_shards\":{\"total\":3,\"failed\":1},\"hits\":{}}", 1).has("hits"));
	}

	@Test
	@DisplayName("removed staff are left out before the query is sent")
	void removedStaffAreLeftOutBeforeTheSearch() throws Exception {
		doAnswer(call -> call.getArgument(4, ObjectNode.class).put("withoutRemovedStaff", true))
				.when(removedStaffFilter).apply(any(), any(), any(), any(), any());

		dataset("{}", "{\"hits\":{}}", 1);

		ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
		verify(restService).search(any(), sent.capture(), any());
		assertEquals("{\"withoutRemovedStaff\":true}", sent.getValue());
	}
}
