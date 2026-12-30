package com.tarento.analytics.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/** ROOT ships to B and A, A ships to staff member U (login zoe.01, name Azim). X ships to Y and is not below ROOT. */
class StockFacilityPagerTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private final StockFacilityPager pager = new StockFacilityPager();
	private boolean refuse;
	private boolean partial;
	private String walkQuery;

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
			walkQuery = query;
			groups = link("DISPATCHED", "ROOT", "B") + "," + link("RECEIVED", "A", "ROOT") + ","
					+ link("DISPATCHED", "A", "U") + "," + link("DISPATCHED", "X", "Y");
			if (!query.contains("\"ISSUED\"")) {
				// A returned to ROOT, C saved a receipt, and one record has no other side.
				groups += "," + link("RETURNED", "RECEIVED", "A", "ROOT") + "," + link("RECEIPT", "RECEIVED", "C", "ROOT")
						+ ",{\"key\":{\"event\":\"DISPATCHED\",\"facility\":\"D\",\"other\":null,\"type\":\"LOSS\"}}";
			}
		} else if (query.contains("Data.transactingFacilityName.keyword")) {
			groups = name("A", "Old Alpha", 1) + "," + name("A", "alpha store", 2) + "," + name("B", "Beta Store", 1)
					+ "," + name("U", "zoe.01", 9).replace("\"name\"", "\"type\":\"STAFF\",\"name\"");
		} else if (query.contains("Data.nameOfUser.keyword")) {
			groups = name("U", "Azim", 1);
		}
		try {
			return MAPPER.readTree("{\"_shards\":{\"total\":3,\"failed\":" + (partial ? 1 : 0)
					+ "},\"aggregations\":{\"groups\":{\"buckets\":[" + groups + "]}}}");
		} catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static String link(String event, String facility, String other) {
		return "{\"key\":{\"event\":\"" + event + "\",\"facility\":\"" + facility + "\",\"other\":\"" + other + "\"}}";
	}

	private static String link(String type, String event, String facility, String other) {
		return link(event, facility, other).replace("{\"key\":{", "{\"key\":{\"type\":\"" + type + "\",");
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
		assertEquals(List.of("U"), ids(pager.prepare("stock", query(), request(50, null, "azi"))), "staff by user name");
		assertEquals(List.of("U"), ids(pager.prepare("stock", query(), request(50, null, "ZOE"))), "staff by login name");
		assertEquals(0, pager.prepare("stock", query(), request(50, null, "zzz")).get("totalFacilities").asInt());
	}

	@Test
	@DisplayName("a user without an own facility gets the receivers of every record, returns too")
	void receiversOfEveryRecord() {
		StockSummaryRequest request = request(50, null, null);
		request.setFacilityScope(new FacilityScope());
		assertEquals(Set.of("A", "B", "C", "U", "Y", "ROOT"), Set.copyOf(ids(pager.prepare("stock", query(), request))));

		pager.prepare("stock", query(), request(50, null, null));
		assertTrue(walkQuery.contains("\"ISSUED\""), "from an own facility only dispatches are followed");
	}

	@Test
	@DisplayName("an empty page says when the records have no entry type")
	void emptyPageStillChecksTheEntryType() throws Exception {
		StockSummaryRequest request = request(50, null, "zzz");
		ObjectNode query = query();
		JsonNode page = pager.prepare("stock", query, request);
		assertEquals(1, query.path("aggs").size());
		assertTrue(query.path("aggs").has(StockSummaryAggregation.AGG_TYPED), "no totals are asked for");

		for (int typed : new int[] { 0, 4 }) {
			JsonNode response = MAPPER.readTree("{\"hits\":{\"total\":{\"value\":7}},\"aggregations\":{\""
					+ StockSummaryAggregation.AGG_TYPED + "\":{\"doc_count\":" + typed + "}}}");
			pager.attach(response, page);
			Map<String, Object> summary = new StockSummaryAggregation().assembleFor(response, request);
			assertEquals(typed == 0 ? true : null, summary.get("noMeasuresMatched"));
			assertEquals(List.of(), summary.get("rows"));
		}
	}

	@Test
	@DisplayName("a refused lookup is not shown as an empty list")
	void refusedLookupGivesNoPage() {
		refuse = true;
		assertNull(pager.prepare("stock", query(), request(50, null, null)));
		refuse = false;
		partial = true;
		assertNull(pager.prepare("stock", query(), request(50, null, null)), "answered by only some of the shards");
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
