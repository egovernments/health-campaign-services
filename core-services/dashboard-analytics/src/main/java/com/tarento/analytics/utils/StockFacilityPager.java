package com.tarento.analytics.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.dto.AggregateRequestDto;
import com.tarento.analytics.dto.StockSummaryPage;
import com.tarento.analytics.dto.StockSummaryRequest;
import com.tarento.analytics.service.impl.RestService;

/**
 * Finds the facilities of one stock summary page before the totals query runs, so the totals are
 * asked for only those facilities and none is dropped, however many the campaign has.
 */
@Component
public class StockFacilityPager {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final int GROUPS_PER_CALL = 10_000;
	// Stops a runaway walk; the response then says facilityScopeComplete = false.
	private static final int MAX_CALLS = 50;

	static final String PAGE_NODE = "stockFacilityPage";
	static final String AGG_BOUNDARY = "stockFacilityBoundary";
	private static final String FIELD_BOUNDARY = "Data.boundaryHierarchyCode";
	private static final String FIELD_CREATED_TIME = "Data.createdTime";
	private static final String FACILITY = "facility";
	private static final String OTHER = "other";
	private static final String TYPE = "type";

	@Autowired
	private RestService restService;

	@Autowired
	private StockSummaryAggregation stockSummaryAggregation = new StockSummaryAggregation();

	@Autowired
	private FacilityScopeResolver facilityScopeResolver = new FacilityScopeResolver();

	/** Raised when the search store refuses one of the lookups; the dataset is then reported as failed. */
	private static final class QueryRefusedException extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}

	public boolean appliesTo(AggregateRequestDto request, JsonNode queryConfig) {
		return request.getStockSummary() != null && request.getStockSummary().pagingRequested()
				&& RawQueryEnhancer.returnsDocuments(queryConfig);
	}

	/**
	 * Works out the page and adds its totals to {@code queryRoot}.
	 *
	 * @return the page to hand to {@link #attach}, or null when the search store refused a lookup
	 */
	public JsonNode prepare(String indexName, ObjectNode queryRoot, StockSummaryRequest request) {
		try {
			JsonNode query = queryRoot.get("query").deepCopy();
			FacilityScopeResolver.Scope scope = walkShipments(indexName, query, request);
			List<ObjectNode> facilities = describe(indexName, query, scope.getFacilityIds());
			return buildPage(queryRoot, request, scope, facilities);
		} catch (QueryRefusedException ex) {
			return null;
		}
	}

	/** Carries the page with the response it belongs to, for the response handler to read. */
	public void attach(JsonNode esResponse, JsonNode page) {
		if (esResponse instanceof ObjectNode && page != null) {
			((ObjectNode) esResponse).set(PAGE_NODE, page);
		}
	}

	private FacilityScopeResolver.Scope walkShipments(String indexName, JsonNode query, StockSummaryRequest request) {
		JsonNode records = query;
		// A user without an own facility gets the receivers of every record, returns too, same as on the screen today.
		if (request.getFacilityScope().hasRoots()) {
			ObjectNode issued = MAPPER.createObjectNode();
			issued.with("bool").withArray("filter").add(query).add(
					term(StockSummaryAggregation.FIELD_ENTRY_TYPE, "ISSUED"));
			records = issued;
		}

		Map<String, Set<String>> shippedTo = new HashMap<>();
		Set<String> receivers = new HashSet<>();
		boolean complete = forEachGroup(indexName, records, null, group -> {
			String facility = keyOf(group, FACILITY);
			String other = keyOf(group, OTHER);
			// A return keeps the sender in the facility field, whoever saved it.
			boolean received = "RECEIVED".equals(keyOf(group, "event")) && !"RETURNED".equals(keyOf(group, TYPE));
			String sender = received ? other : facility;
			String receiver = received ? facility : other;
			if (receiver.isEmpty()) {
				return;
			}
			receivers.add(receiver);
			if (!sender.isEmpty()) {
				shippedTo.computeIfAbsent(sender, k -> new LinkedHashSet<>()).add(receiver);
			}
		}, "event", StockSummaryAggregation.FIELD_EVENT_TYPE, FACILITY, StockSummaryAggregation.FIELD_FACILITY,
				OTHER, StockSummaryAggregation.FIELD_TRANSACTING_FACILITY, TYPE, StockSummaryAggregation.FIELD_ENTRY_TYPE);
		return facilityScopeResolver.walk(shippedTo, receivers, request.getFacilityScope(), complete);
	}

	/** Adds a name to each facility. The facility name of staff is only the login name, so they are sorted by user name. */
	private List<ObjectNode> describe(String indexName, JsonNode query, Set<String> facilityIds) {
		if (facilityIds.isEmpty()) {
			return Collections.emptyList();
		}
		Map<String, String> names = new HashMap<>();
		Map<String, Double> nameTimes = new HashMap<>();
		Set<String> staff = new HashSet<>();
		latestNames(indexName, query, facilityIds, StockSummaryAggregation.FIELD_FACILITY, "Data.facilityName.keyword",
				"Data.facilityType.keyword", names, nameTimes, staff);
		latestNames(indexName, query, facilityIds, StockSummaryAggregation.FIELD_TRANSACTING_FACILITY,
				"Data.transactingFacilityName.keyword", "Data.transactingFacilityType.keyword", names, nameTimes, staff);
		Map<String, String> users = new HashMap<>();
		latestNames(indexName, query, facilityIds, StockSummaryAggregation.FIELD_FACILITY, "Data.nameOfUser.keyword",
				"Data.facilityType.keyword", users, new HashMap<>(), staff);

		List<ObjectNode> facilities = new ArrayList<>(facilityIds.size());
		for (String id : facilityIds) {
			String name = names.getOrDefault(id, id);
			String shownName = staff.contains(id) || !names.containsKey(id) ? users.getOrDefault(id, name) : name;
			ObjectNode facility = MAPPER.createObjectNode();
			facility.put("facilityId", id);
			facility.put("facilityName", name);
			facility.put("nameOfUser", users.get(id));
			facility.put("sortName", StringUtils.stripAccents(shownName.toLowerCase(Locale.ROOT)));
			facility.put("searchText", String.join("\n", shownName, name, id).toLowerCase(Locale.ROOT));
			facilities.add(facility);
		}
		return facilities;
	}

	private void latestNames(String indexName, JsonNode query, Set<String> facilityIds, String idField, String nameField,
			String typeField, Map<String, String> names, Map<String, Double> times, Set<String> staff) {
		ObjectNode latest = MAPPER.createObjectNode();
		latest.with("latest").with("max").put("field", FIELD_CREATED_TIME);
		forEachGroup(indexName, query, latest, group -> {
			String id = keyOf(group, FACILITY);
			String name = keyOf(group, "name");
			if ("STAFF".equals(keyOf(group, TYPE))) {
				staff.add(id);
			}
			// The index stores the id as the name when no real name was found.
			if (name.trim().isEmpty() || name.equals(id) || !facilityIds.contains(id)) {
				return;
			}
			double time = group.path("latest").path("value").asDouble(0d);
			if (!times.containsKey(id) || time > times.get(id)) {
				times.put(id, time);
				names.put(id, name);
			}
		}, FACILITY, idField, "name", nameField, TYPE, typeField);
	}

	private JsonNode buildPage(ObjectNode queryRoot, StockSummaryRequest request, FacilityScopeResolver.Scope scope,
			List<ObjectNode> facilities) {
		String search = request.resolvedFacilitySearchText();
		List<ObjectNode> matched = new ArrayList<>();
		for (ObjectNode facility : facilities) {
			if (search == null || facility.get("searchText").asText().contains(search)) {
				matched.add(facility);
			}
		}
		matched.sort(Comparator.comparing(StockFacilityPager::sortName).thenComparing(StockFacilityPager::id));

		StockSummaryPage paging = request.getPage() == null ? new StockSummaryPage() : request.getPage();
		String[] after = paging.resolvedAfter();
		int start = 0;
		while (after != null && start < matched.size() && !isAfter(matched.get(start), after)) {
			start++;
		}
		int end = Math.min(start + paging.resolvedSize(), matched.size());

		ObjectNode page = MAPPER.createObjectNode();
		ArrayNode shown = page.putArray("facilities");
		List<String> ids = new ArrayList<>();
		for (ObjectNode facility : matched.subList(start, end)) {
			ids.add(id(facility));
			shown.add(facility);
		}
		page.put("totalFacilities", matched.size());
		if (end < matched.size()) {
			ObjectNode last = matched.get(end - 1);
			page.put("nextPage", StockSummaryPage.tokenFor(sortName(last), id(last)));
		}
		page.put("facilityScopeRule", scope.getRule().name());
		page.put("facilityScopeComplete", scope.isComplete());
		if (ids.isEmpty()) {
			stockSummaryAggregation.addTypedCheck(queryRoot);
		} else {
			stockSummaryAggregation.applyForFacilities(queryRoot, ids, request.resolvedProductLimit());
			addBoundary(queryRoot, ids);
		}
		return page;
	}

	private static boolean isAfter(ObjectNode facility, String[] after) {
		int byName = sortName(facility).compareTo(after[0]);
		return byName > 0 || (byName == 0 && id(facility).compareTo(after[1]) > 0);
	}

	private static String sortName(ObjectNode facility) {
		return facility.get("sortName").asText();
	}

	private static String id(ObjectNode facility) {
		return facility.get("facilityId").asText();
	}

	/** Boundary of each facility from its latest own record, else from a record sent to it. */
	private void addBoundary(ObjectNode queryRoot, List<String> ids) {
		ObjectNode boundary = queryRoot.with("aggs").with(AGG_BOUNDARY);
		boundary.with("filter").with("exists").put("field", FIELD_BOUNDARY);
		boundary.with("aggs").set(FACILITY, latestBoundary(StockSummaryAggregation.FIELD_FACILITY, ids));
		boundary.with("aggs").set(OTHER, latestBoundary(StockSummaryAggregation.FIELD_TRANSACTING_FACILITY, ids));
	}

	private ObjectNode latestBoundary(String idField, List<String> ids) {
		ObjectNode grouping = MAPPER.createObjectNode();
		grouping.with("terms").put("field", idField).put("size", ids.size()).set("include", MAPPER.valueToTree(ids));
		ObjectNode hit = grouping.with("aggs").with("latest").with("top_hits");
		hit.put("size", 1).put("_source", FIELD_BOUNDARY);
		hit.putArray("sort").addObject().with(FIELD_CREATED_TIME).put("order", "desc").put("unmapped_type", "long");
		return grouping;
	}

	/** Boundary object per facility id, read back from the totals response. */
	static Map<String, JsonNode> readBoundaries(JsonNode esResponse) {
		Map<String, JsonNode> boundaries = new HashMap<>();
		for (String role : new String[] { FACILITY, OTHER }) {
			for (JsonNode bucket : esResponse.path("aggregations").path(AGG_BOUNDARY).path(role).path("buckets")) {
				JsonNode boundary = bucket.path("latest").path("hits").path("hits").path(0).path("_source").path("Data")
						.path("boundaryHierarchyCode");
				if (boundary.isObject()) {
					boundaries.putIfAbsent(bucket.path("key").asText(), boundary);
				}
			}
		}
		return boundaries;
	}

	/**
	 * Reads every group, however many there are, by paging through them.
	 *
	 * @param namesAndFields group key names and the fields they come from, in pairs
	 * @return false when the call limit was reached before the last group
	 */
	private boolean forEachGroup(String indexName, JsonNode query, ObjectNode subAggregation, Consumer<JsonNode> reader,
			String... namesAndFields) {
		ObjectNode body = MAPPER.createObjectNode();
		body.put("size", 0).put("track_total_hits", false);
		body.set("query", query);
		ObjectNode groups = body.with("aggs").with("groups");
		ObjectNode composite = groups.with("composite").put("size", GROUPS_PER_CALL);
		ArrayNode sources = composite.putArray("sources");
		for (int i = 0; i < namesAndFields.length; i += 2) {
			// Without missing_bucket a record that lacks one of the fields is skipped completely.
			sources.addObject().with(namesAndFields[i]).with("terms").put("field", namesAndFields[i + 1])
					.put("missing_bucket", true);
		}
		if (subAggregation != null) {
			groups.set("aggs", subAggregation);
		}
		for (int call = 0; call < MAX_CALLS; call++) {
			JsonNode response = restService.search(indexName, body.toString(), null);
			if (response == null || RestService.isPartial(response)) {
				throw new QueryRefusedException();
			}
			JsonNode result = response.path("aggregations").path("groups");
			result.path("buckets").forEach(reader);
			if (result.path("buckets").size() < GROUPS_PER_CALL || !result.has("after_key")) {
				return true;
			}
			composite.set("after", result.get("after_key"));
		}
		return false;
	}

	/** Empty when the record has no value for this field. */
	private static String keyOf(JsonNode group, String name) {
		JsonNode value = group.path("key").path(name);
		return value.isNull() ? "" : value.asText();
	}

	private static ObjectNode term(String field, String value) {
		ObjectNode condition = MAPPER.createObjectNode();
		condition.with("term").put(field, value);
		return condition;
	}
}
