package com.tarento.analytics.utils;

import java.util.LinkedHashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.constant.Constants;
import com.tarento.analytics.constant.ElasticSearchConstants;
import com.tarento.analytics.dto.AggregateRequestDto;
import com.tarento.analytics.service.QueryService;
import com.tarento.analytics.service.impl.RestService;

/**
 * Leaves removed staff out of the number of synced users, in charts that compare it with the number of
 * staff. The staff number already leaves them out, so without this a chart can show "11 of 10 synced".
 */
@Component
public class RemovedStaffFilter {

	private static final Logger logger = LoggerFactory.getLogger(RemovedStaffFilter.class);
	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final String SYNC_INDEX_FRAGMENT = "user-sync-index";
	private static final String NUMBER_ONLY = "linearAggregation";
	private static final String FIELD_SYNCED_USER = "Data.syncedUserId.keyword";
	private static final String FIELD_STAFF_USER = "Data.userId.keyword";
	// The most values the search store takes in one terms condition.
	private static final int MAX_USERS = 65_536;

	@Autowired
	private RestService restService;

	@Autowired
	private QueryService queryService;

	public void apply(AggregateRequestDto request, JsonNode chartQueries, JsonNode queryConfig, String interval,
			ObjectNode syncQuery) {
		JsonNode staffConfig = staffQueryOf(chartQueries);
		if (staffConfig == null || !countsSyncedUsers(queryConfig)) {
			return;
		}
		String staffIndex = staffConfig.path(Constants.JsonPaths.INDEX_NAME).asText();
		JsonNode countedStaff = queryService.getChartConfigurationQueryRaw(request, staffConfig, staffIndex, interval)
				.path("query");

		ObjectNode removedStaff = MAPPER.createObjectNode();
		countedStaff.path("bool").path("filter").forEach(removedStaff.with("bool").withArray("filter")::add);
		removedStaff.with("bool").withArray("filter").addObject().with("term")
				.put(ElasticSearchConstants.IS_DELETED_FIELD, true);
		Set<String> removed = findUsers(staffIndex, removedStaff);
		if (removed == null || removed.isEmpty()) {
			return;
		}

		// Someone who moved to another area has a removed and a current record, and still counts.
		ObjectNode stillCounted = MAPPER.createObjectNode();
		stillCounted.with("bool").withArray("filter").add(countedStaff).addObject().with("terms")
				.set(FIELD_STAFF_USER, MAPPER.valueToTree(removed));
		Set<String> current = findUsers(staffIndex, stillCounted);
		if (current == null) {
			return;
		}
		removed.removeAll(current);
		if (!removed.isEmpty()) {
			syncQuery.with("query").with("bool").withArray("must_not").addObject().with("terms")
					.set(FIELD_SYNCED_USER, MAPPER.valueToTree(removed));
		}
	}

	private static JsonNode staffQueryOf(JsonNode chartQueries) {
		for (JsonNode query : chartQueries) {
			if (query.path(Constants.JsonPaths.INDEX_NAME).asText()
					.contains(ElasticSearchConstants.PROJECT_STAFF_INDEX_FRAGMENT)) {
				return query;
			}
		}
		return null;
	}

	/** A list of users is not touched: it also shows who synced before being removed. */
	private static boolean countsSyncedUsers(JsonNode queryConfig) {
		return queryConfig.path(Constants.JsonPaths.INDEX_NAME).asText().contains(SYNC_INDEX_FRAGMENT)
				&& NUMBER_ONLY.equals(queryConfig.path(Constants.JsonPaths.TRANSFORM_DATA).asText());
	}

	/** @return null when the search store refused the lookup or answered only a part; nobody is left out then */
	private Set<String> findUsers(String staffIndex, ObjectNode query) {
		ObjectNode body = MAPPER.createObjectNode().put("size", 0);
		body.set("query", query);
		body.with("aggs").with("users").with("terms").put("field", FIELD_STAFF_USER).put("size", MAX_USERS);

		JsonNode response = restService.search(staffIndex, body.toString(), null);
		if (response == null || RestService.isPartial(response)) {
			logger.error("Could not read the removed staff from {}, so the synced count may include them", staffIndex);
			return null;
		}
		Set<String> users = new LinkedHashSet<>();
		response.path("aggregations").path("users").path("buckets")
				.forEach(bucket -> users.add(bucket.path("key").asText()));
		return users;
	}
}
