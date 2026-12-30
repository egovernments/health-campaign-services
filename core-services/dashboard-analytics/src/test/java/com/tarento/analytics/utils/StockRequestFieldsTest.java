package com.tarento.analytics.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.egov.tracer.model.CustomException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.dto.AggregateRequestDto;
import com.tarento.analytics.dto.StockSummaryRequest;

/** facilityFilter, searchText, transactionCounts and the new stockSummary fields, from client JSON. */
class StockRequestFieldsTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String CHART = "{\"transformData\":\"rawDocuments\"}";

	private ObjectNode enhance(String request) throws Exception {
		return enhance(request, CHART);
	}

	private ObjectNode enhance(String request, String chart) throws Exception {
		ObjectNode query = MAPPER.createObjectNode();
		new RawQueryEnhancer().enhance(query, MAPPER.readValue(request, AggregateRequestDto.class), MAPPER.readTree(chart));
		return query;
	}

	@ParameterizedTest(name = "{1}: {0}")
	@CsvSource(delimiter = '|', value = {
			"{\"facilityFilter\":{}} | INVALID_FACILITY_FILTER",
			"{\"facilityFilter\":{\"facilityIds\":[]}} | INVALID_FACILITY_FILTER",
			"{\"facilityFilter\":{\"facilityIds\":[\" \"]}} | INVALID_FACILITY_FILTER",
			"{\"facilityFilter\":{\"facilityIds\":[\"A\"],\"role\":\"BOTH\"}} | INVALID_FACILITY_FILTER",
			"{\"facilityFilter\":{\"facilityIds\":[\"A\"]},\"stockSummary\":{}} | INVALID_STOCK_SUMMARY",
			"{\"searchText\":\"a\",\"stockSummary\":{}} | INVALID_STOCK_SUMMARY",
			"{\"stockSummary\":{\"facilityIds\":[]}} | INVALID_STOCK_SUMMARY",
			"{\"stockSummary\":{\"facilityIds\":[\"A\"],\"facilityScope\":{}}} | INVALID_STOCK_SUMMARY",
			"{\"stockSummary\":{\"page\":{}}} | INVALID_STOCK_SUMMARY",
			"{\"stockSummary\":{\"facilityScope\":{},\"page\":{\"size\":0}}} | INVALID_STOCK_SUMMARY",
			"{\"stockSummary\":{\"facilityScope\":{},\"page\":{\"size\":201}}} | INVALID_STOCK_SUMMARY",
			"{\"stockSummary\":{\"facilityScope\":{},\"page\":{\"size\":200},\"productLimit\":25}} | INVALID_STOCK_SUMMARY",
			"{\"stockSummary\":{\"facilityScope\":{},\"page\":{\"after\":\"abc\"}}} | INVALID_PAGINATION" })
	void unclearRequestsAreRefused(String request, String code) {
		assertEquals(code, assertThrows(CustomException.class, () -> enhance(request)).getCode());
	}

	@Test
	@DisplayName("search text over 100 characters is refused in both searches")
	void longSearchTextIsRefused() {
		String text = "x".repeat(101);
		assertEquals("INVALID_SEARCH_TEXT", assertThrows(CustomException.class,
				() -> enhance("{\"searchText\":\"" + text + "\"}")).getCode());
		assertEquals("INVALID_SEARCH_TEXT", assertThrows(CustomException.class, () -> enhance(
				"{\"stockSummary\":{\"facilityScope\":{},\"page\":{},\"facilitySearchText\":\"" + text + "\"}}")).getCode());
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', quoteCharacter = '`', value = {
			" a*b?c\\\\d  | .*[aA]\\*[bB]\\?[cC]\\\\[dD].*",
			"x.(1)[2]\\\"~ | .*[xX]\\.\\(1\\)\\[2\\]\\\"\\~.*",
			"D\u00c9P\u00d4T 7-a | .*[dD][\u00e9\u00c9][pP][\u00f4\u00d4][tT] 7-[aA].*",
			"\u0441\u041a | .*[\u0441\u0421][\u043a\u041a].*" })
	@DisplayName("search is plain text and capital or small letters are the same in every language")
	void searchPattern(String text, String pattern) throws Exception {
		JsonNode should = enhance("{\"searchText\":\"" + text + "\"}").at("/query/bool/filter/0/bool/should");
		assertEquals(5, should.size());
		JsonNode regexp = should.get(0).path("regexp").path("Data.id.keyword");
		assertEquals(pattern, regexp.path("value").asText());
		assertEquals("NONE", regexp.path("flags").asText());
	}

	@Test
	@DisplayName("a blank search and an unset filter leave the query as it was")
	void blankSearchIsIgnored() throws Exception {
		assertTrue(enhance("{\"searchText\":\"  \"}").isEmpty());
	}

	@Test
	@DisplayName("a chart that does not return facility fields cannot be filtered by facility")
	void otherChartsAreRefused() {
		String chart = "{\"transformData\":\"rawDocuments\",\"aggrQuery\":\"{\\\"_source\\\":[\\\"Data.taskId\\\"]}\"}";
		assertEquals("INVALID_REQUEST_FIELD", assertThrows(CustomException.class,
				() -> enhance("{\"facilityFilter\":{\"facilityIds\":[\"A\"]}}", chart)).getCode());
	}

	@Test
	@DisplayName("totals for named facilities are limited to them; a paged request waits for its page")
	void summaryAggregations() throws Exception {
		JsonNode named = enhance("{\"stockSummary\":{\"facilityIds\":[\"A\",\"B\"]}}").path("aggs");
		assertEquals(2, named.path(StockSummaryAggregation.AGG_BY_FACILITY).path("terms").path("size").asInt());
		assertEquals("[\"A\",\"B\"]",
				named.path(StockSummaryAggregation.AGG_BY_TRANSACTING_FACILITY).path("terms").path("include").toString());
		assertFalse(enhance("{\"stockSummary\":{\"facilityScope\":{},\"page\":{}}}").has("aggs"));
	}

	@Test
	@DisplayName("stock on the way in is asked for and returned only for named facilities")
	void incomingInTransit() throws Exception {
		String named = "{\"stockSummary\":{\"facilityIds\":[\"D\"]}}";
		assertTrue(enhance(named).toString().contains("inTransitCounterparty"));
		assertFalse(enhance("{\"stockSummary\":{\"facilityScope\":{}}}").toString().contains("inTransit"));

		// 1,000 sent to D and not yet accepted, 100 sent onward by D
		JsonNode response = MAPPER.readTree("{\"aggregations\":{\"stockSummaryTyped\":{\"doc_count\":2},"
				+ "\"stockSummaryByFacility\":{\"buckets\":[{\"key\":\"D\",\"doc_count\":1,\"byProduct\":{\"buckets\":["
				+ "{\"key\":\"P\",\"issuedOut\":{\"doc_count\":1,\"qty\":{\"value\":100}}}]}}]},"
				+ "\"stockSummaryByTransactingFacility\":{\"buckets\":[{\"key\":\"D\",\"doc_count\":1,\"byProduct\":{\"buckets\":["
				+ "{\"key\":\"P\",\"inTransitCounterparty\":{\"doc_count\":1,\"qty\":{\"value\":1000}}}]}}]}}}");
		StockSummaryRequest request = MAPPER.readValue(named, AggregateRequestDto.class).getStockSummary();
		assertEquals("[{\"facilityId\":\"D\",\"productVariantId\":\"P\",\"totalReceived\":0,\"totalAccepted\":0,"
				+ "\"totalIssued\":100,\"totalRejected\":0,\"totalReturned\":0,\"balance\":-100,\"totalInTransitIn\":1000}]",
				MAPPER.valueToTree(new StockSummaryAggregation().assembleFor(response, request)).path("rows").toString());
	}

	@ParameterizedTest(name = "{0} facilities, at most {1} products")
	@CsvSource({ "50,85", "100,42", "200,21" })
	void productLimits(int facilities, int products) throws Exception {
		String ids = IntStream.range(0, facilities).mapToObj(i -> "\"F" + i + "\"").collect(Collectors.joining(","));
		String request = "{\"stockSummary\":{\"facilityIds\":[" + ids + "],\"productLimit\":%d}}";
		enhance(String.format(request, products));
		assertThrows(CustomException.class, () -> enhance(String.format(request, products + 1)));
	}

	@ParameterizedTest(name = "filters {0}")
	@ValueSource(strings = { "{}", "{\"campaignNumber\":\"\"}", "{\"campaignNumber\":\"*\"}", "{\"campaignNumber\":[]}" })
	void campaignIsMandatoryForTheNewFields(String filters) throws Exception {
		String chart = "{\"transformData\":\"rawDocuments\",\"requestQueryMap\":\"{\\\"campaignNumber\\\":\\\"Data.campaignNumber.keyword\\\"}\"}";
		String request = "{\"filters\":" + filters + ",\"pagination\":{\"size\":10}}";
		assertEquals("MISSING_CAMPAIGN_NUMBER",
				assertThrows(CustomException.class, () -> enhance(request, chart)).getCode());
		// Older requests are left as they are.
		enhance("{\"filters\":" + filters + "}", chart);
		enhance("{\"filters\":{\"campaignNumber\":\"C-1\"},\"pagination\":{\"size\":10}}", chart);
	}
}
