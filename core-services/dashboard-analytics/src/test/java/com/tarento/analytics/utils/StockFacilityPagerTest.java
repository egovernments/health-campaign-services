package com.tarento.analytics.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.dto.FacilityScope;
import com.tarento.analytics.dto.StockSummaryPage;
import com.tarento.analytics.dto.StockSummaryRequest;
import com.tarento.analytics.service.impl.RestService;

/** ROOT ships to B and A, A ships to staff member U. X ships to Y and is not below ROOT. */
class StockFacilityPagerTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private final StockFacilityPager pager = new StockFacilityPager();
	private boolean refuse;

	@BeforeEach
	void setUp() {
		ReflectionTestUtils.setField(pager, "restService", new RestService() {
			@Override
			public JsonNode search(String index, String query, String filterPath) {
				return refuse ? null : answer(query);
			}
		});
	}

	private JsonNode answer(String query) {
		String groups = "";
		if (query.contains("\"event\"")) {
			groups = link("DISPATCHED", "ROOT", "B") + "," + link("RECEIVED", "A", "ROOT") + ","
					+ link("DISPATCHED", "A", "U") + "," + link("DISPATCHED", "X", "Y");
		} else if (query.contains("Data.transactingFacilityName.keyword")) {
			groups = name("A", "Old Alpha", 1) + "," + name("A", "alpha store", 2) + "," + name("B", "Beta Store", 1)
					+ "," + name("U", "U", 9);
		} else if (query.contains("Data.nameOfUser.keyword")) {
			groups = name("U", "Azim", 1);
		}
		try {
			return MAPPER.readTree("{\"aggregations\":{\"groups\":{\"buckets\":[" + groups + "]}}}");
		} catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static String link(String event, String facility, String other) {
		return "{\"key\":{\"event\":\"" + event + "\",\"facility\":\"" + facility + "\",\"other\":\"" + other + "\"}}";
	}

	private static String name(String id, String name, int time) {
		return "{\"key\":{\"facility\":\"" + id + "\",\"name\":\"" + name + "\"},\"latest\":{\"value\":" + time + "}}";
	}

	private static StockSummaryRequest request(Integer size, String after, String search) {
		StockSummaryRequest request = new StockSummaryRequest();
		FacilityScope scope = new FacilityScope();
		scope.setRootFacilityIds(Collections.singletonList("ROOT"));
		request.setFacilityScope(scope);
		StockSummaryPage page = new StockSummaryPage();
		page.setSize(size);
		page.setAfter(after);
		request.setPage(page);
		request.setFacilitySearchText(search);
		return request;
	}

	private static ObjectNode query() {
		ObjectNode query = MAPPER.createObjectNode();
		query.with("query").with("bool").withArray("filter");
		return query;
	}

	private static List<String> ids(JsonNode page) {
		return page.get("facilities").findValuesAsText("facilityId");
	}

	@Test
	@DisplayName("pages follow the name order, use the latest name, and stop at the last facility")
	void pagesInNameOrder() {
		ObjectNode query = query();
		JsonNode first = pager.prepare("stock", query, request(2, null, null));
		assertEquals(List.of("A", "U"), ids(first), "staff are sorted by user name");
		assertEquals("alpha store", first.get("facilities").get(0).get("facilityName").asText());
		assertEquals("Azim", first.get("facilities").get(1).get("nameOfUser").asText());
		assertEquals(3, first.get("totalFacilities").asInt());
		assertEquals("[\"A\",\"U\"]", query.path("aggs").path(StockSummaryAggregation.AGG_BY_FACILITY).path("terms")
				.path("include").toString(), "totals are asked for only this page");

		JsonNode second = pager.prepare("stock", query(), request(2, first.get("nextPage").asText(), null));
		assertEquals(List.of("B"), ids(second));
		assertFalse(second.has("nextPage"));
	}

	@Test
	@DisplayName("search looks in the name and the id and changes the total")
	void searchNarrowsTheList() {
		assertEquals(List.of("B"), ids(pager.prepare("stock", query(), request(50, null, "BETA"))));
		assertEquals(List.of("U"), ids(pager.prepare("stock", query(), request(50, null, "azi"))));

		ObjectNode query = query();
		JsonNode none = pager.prepare("stock", query, request(50, null, "zzz"));
		assertEquals(0, none.get("totalFacilities").asInt());
		assertFalse(query.has("aggs"), "no totals are asked for when no facility matches");
	}

	@Test
	@DisplayName("a refused lookup is not shown as an empty list")
	void refusedLookupGivesNoPage() {
		refuse = true;
		assertNull(pager.prepare("stock", query(), request(50, null, null)));
	}

	@Test
	@DisplayName("the response has the page, its rows in page order, and the boundary")
	@SuppressWarnings("unchecked")
	void responseIsAssembled() throws Exception {
		StockSummaryRequest request = request(50, null, null);
		JsonNode page = pager.prepare("stock", query(), request);
		String issued = "{\"doc_count\":1,\"qty\":{\"value\":5}}";
		String product = "\"doc_count\":1,\"byProduct\":{\"buckets\":[{\"key\":\"P\",\"issuedOut\":" + issued + "}]}";
		JsonNode response = MAPPER.readTree("{\"aggregations\":{"
				+ "\"stockSummaryByFacility\":{\"buckets\":[{\"key\":\"B\"," + product + "},{\"key\":\"A\"," + product + "}]},"
				+ "\"stockSummaryByTransactingFacility\":{\"buckets\":[]},"
				+ "\"stockFacilityBoundary\":{\"other\":{\"buckets\":[{\"key\":\"B\",\"latest\":{\"hits\":{\"hits\":["
				+ "{\"_source\":{\"Data\":{\"boundaryHierarchyCode\":{\"country\":\"DEMO\"}}}}]}}}]}}}}");
		pager.attach(response, page);

		Map<String, Object> summary = new StockSummaryAggregation().assembleFor(response, request);
		List<Map<String, Object>> facilities = (List<Map<String, Object>>) summary.get("facilities");
		assertEquals(List.of("A", "U", "B"), facilities.stream().map(f -> f.get("facilityId")).collect(Collectors.toList()));
		assertFalse(facilities.get(0).containsKey("sortName"));
		assertNull(facilities.get(0).get("boundaryHierarchyCode"));
		assertEquals("DEMO", ((JsonNode) facilities.get(2).get("boundaryHierarchyCode")).get("country").asText());
		assertEquals(List.of("A", "B"), ((List<Map<String, Object>>) summary.get("rows")).stream()
				.map(r -> r.get("facilityId")).collect(Collectors.toList()));
		assertEquals("SHIPMENT_DERIVED", summary.get("facilityScopeRule"));
		assertEquals(true, summary.get("facilityScopeComplete"));
		assertTrue(((Integer) summary.get("totalFacilities")) == 3);
	}
}
