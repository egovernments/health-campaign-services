package com.tarento.analytics.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.dto.AggregateRequestDto;
import com.tarento.analytics.service.QueryService;
import com.tarento.analytics.service.impl.RestService;

/** The number of synced users must be counted from the same people as the number of staff. */
class RemovedStaffFilterTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String STAFF = "{\"indexName\":\"project-staff-index-v1\",\"transformData\":\"linearAggregation\"}";
	private static final String SYNC = "{\"indexName\":\"user-sync-index-v1\",\"transformData\":\"linearAggregation\"}";
	private static final String SYNC_LIST = "{\"indexName\":\"user-sync-index-v1\",\"transformData\":\"termsAggregation\"}";
	/** What the chart counts as staff: the role from its settings, the campaign, and nobody who was removed. */
	private static final String STAFF_QUERY = "{\"bool\":{\"must\":[{\"term\":{\"Data.role.keyword\":\"WAREHOUSE_MANAGER\"}}],"
			+ "\"filter\":[{\"terms\":{\"Data.campaignNumber.keyword\":[\"C-1\"]}}],\"must_not\":[{\"term\":{\"Data.isDeleted\":true}}]}}";
	private static final String SYNC_QUERY = "{\"size\":1,\"query\":{\"bool\":{\"must\":[{\"range\":{\"Data.syncedTimeStamp\":{\"gte\":1}}}],"
			+ "\"filter\":[{\"terms\":{\"Data.campaignNumber.keyword\":[\"C-1\"]}}]}}}";

	private final RestService restService = mock(RestService.class);
	private final QueryService queryService = mock(QueryService.class);
	private final RemovedStaffFilter filter = new RemovedStaffFilter();

	@BeforeEach
	void setUp() throws Exception {
		ReflectionTestUtils.setField(filter, "restService", restService);
		ReflectionTestUtils.setField(filter, "queryService", queryService);
		ObjectNode staffQuery = MAPPER.createObjectNode();
		staffQuery.set("query", MAPPER.readTree(STAFF_QUERY));
		when(queryService.getChartConfigurationQueryRaw(any(), any(), eq("project-staff-index-v1"), any())).thenReturn(staffQuery);
	}

	private static JsonNode users(String... ids) throws Exception {
		ObjectNode response = (ObjectNode) MAPPER.readTree("{\"_shards\":{\"failed\":0},\"aggregations\":{\"users\":{\"buckets\":[]}}}");
		for (String id : ids) {
			response.with("aggregations").with("users").withArray("buckets").addObject().put("key", id);
		}
		return response;
	}

	private ObjectNode apply(String query, String... chartQueries) throws Exception {
		ObjectNode syncQuery = (ObjectNode) MAPPER.readTree(SYNC_QUERY);
		filter.apply(new AggregateRequestDto(), MAPPER.readTree("[" + String.join(",", chartQueries) + "]"),
				MAPPER.readTree(query), "", syncQuery);
		return syncQuery;
	}

	@Test
	@DisplayName("a manager who synced and was removed later is not counted as synced")
	void removedStaffAreLeftOut() throws Exception {
		when(restService.search(eq("project-staff-index-v1"), anyString(), any())).thenReturn(users("U-1", "U-2"), users());

		ObjectNode query = apply(SYNC, STAFF, SYNC);

		assertEquals("[{\"terms\":{\"Data.syncedUserId.keyword\":[\"U-1\",\"U-2\"]}}]",
				query.at("/query/bool/must_not").toString());
		assertEquals(1, query.at("/query/bool/must").size(), "the rest of the query stays as it was");
		assertEquals(1, query.at("/query/bool/filter").size());
	}

	@Test
	@DisplayName("a manager who moved to another area still counts")
	void movedStaffStillCount() throws Exception {
		when(restService.search(anyString(), anyString(), any())).thenReturn(users("U-1", "U-2"), users("U-2"));

		assertEquals("[\"U-1\"]", apply(SYNC, STAFF, SYNC)
				.at("/query/bool/must_not/0/terms/Data.syncedUserId.keyword").toString());
	}

	@Test
	@DisplayName("removed people are read in the campaign of the request, and still count only if the chart counts them as staff")
	void lookupsUseTheStaffQueryOfTheChart() throws Exception {
		when(restService.search(anyString(), anyString(), any())).thenReturn(users("U-1"), users());
		apply(SYNC, STAFF, SYNC);

		ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
		verify(restService, times(2)).search(eq("project-staff-index-v1"), sent.capture(), any());
		assertEquals("{\"bool\":{\"filter\":[{\"terms\":{\"Data.campaignNumber.keyword\":[\"C-1\"]}},{\"term\":{\"Data.isDeleted\":true}}]}}",
				MAPPER.readTree(sent.getAllValues().get(0)).path("query").toString());
		// With the role in it, a removed manager who is now a distributor is not counted as a synced manager.
		assertEquals("{\"bool\":{\"filter\":[" + STAFF_QUERY + ",{\"terms\":{\"Data.userId.keyword\":[\"U-1\"]}}]}}",
				MAPPER.readTree(sent.getAllValues().get(1)).path("query").toString());
	}

	@Test
	@DisplayName("with no removed staff the query is not changed and only one lookup is made")
	void nothingRemoved() throws Exception {
		when(restService.search(anyString(), anyString(), any())).thenReturn(users());

		assertEquals(MAPPER.readTree(SYNC_QUERY), apply(SYNC, STAFF, SYNC));
		verify(restService, times(1)).search(anyString(), anyString(), any());
	}

	@Test
	@DisplayName("other queries, the user list and charts without a staff number are not touched")
	void otherQueriesAreNotTouched() throws Exception {
		assertEquals(MAPPER.readTree(SYNC_QUERY), apply(STAFF, STAFF, SYNC));
		assertEquals(MAPPER.readTree(SYNC_QUERY), apply(SYNC_LIST, STAFF, SYNC_LIST));
		assertEquals(MAPPER.readTree(SYNC_QUERY), apply(SYNC, SYNC));
		verify(restService, never()).search(any(), any(), any());
	}

	@Test
	@DisplayName("when the lookup fails or is only partly answered, the number stays as it was")
	void failedLookupChangesNothing() throws Exception {
		JsonNode partial = MAPPER.readTree("{\"_shards\":{\"failed\":1},\"aggregations\":{\"users\":{\"buckets\":[{\"key\":\"U-1\"}]}}}");
		when(restService.search(anyString(), anyString(), any()))
				.thenReturn(null).thenReturn(partial).thenReturn(users("U-1"), partial);

		assertFalse(apply(SYNC, STAFF, SYNC).at("/query/bool").has("must_not"));
		assertFalse(apply(SYNC, STAFF, SYNC).at("/query/bool").has("must_not"));
		assertFalse(apply(SYNC, STAFF, SYNC).at("/query/bool").has("must_not"));
		verify(restService, times(4)).search(anyString(), anyString(), any());
		assertTrue(MAPPER.readTree(SYNC_QUERY).at("/query/bool").has("filter"));
	}
}
