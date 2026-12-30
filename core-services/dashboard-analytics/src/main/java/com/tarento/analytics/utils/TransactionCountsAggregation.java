package com.tarento.analytics.utils;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Counts stock transactions by outcome, with the same rules the Transaction Summary tiles use. */
@Component
public class TransactionCountsAggregation {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	static final String AGG_COUNTS = "transactionCounts";
	private static final String[] NAMES = { "total", "completed", "pending", "rejected", "returned" };

	private static final String TYPE = "\"" + StockSummaryAggregation.FIELD_ENTRY_TYPE + "\"";
	private static final String STATUS = "\"" + StockSummaryAggregation.FIELD_STATUS + "\"";
	private static final String SHIPMENT = "{\"terms\":{" + TYPE + ":[\"ISSUED\",\"RETURNED\"]}}";

	// total also holds types that no other count holds, such as DAMAGED and LOSS
	private static final String FILTERS = "{"
			+ "\"total\":{\"match_all\":{}},"
			+ "\"completed\":{\"bool\":{\"minimum_should_match\":1,\"should\":["
			+ "{\"bool\":{\"filter\":[{\"term\":{" + TYPE + ":\"ISSUED\"}},{\"term\":{" + STATUS + ":\"ACCEPTED\"}}]}},"
			+ "{\"terms\":{" + TYPE + ":[\"RECEIPT\",\"EXCESS\",\"LESS\"]}}]}},"
			+ "\"pending\":{\"bool\":{\"filter\":[" + SHIPMENT + "],"
			+ "\"must_not\":[{\"terms\":{" + STATUS + ":[\"ACCEPTED\",\"REJECTED\"]}}]}},"
			+ "\"rejected\":{\"bool\":{\"filter\":[" + SHIPMENT + ",{\"term\":{" + STATUS + ":\"REJECTED\"}}]}},"
			+ "\"returned\":{\"bool\":{\"filter\":[{\"term\":{" + TYPE + ":\"RETURNED\"}},{\"term\":{" + STATUS
			+ ":\"ACCEPTED\"}}]}}}";

	public void applyAggregation(ObjectNode queryRoot, Boolean requested) {
		if (queryRoot == null || !Boolean.TRUE.equals(requested)) {
			return;
		}
		try {
			queryRoot.with("aggs").with(AGG_COUNTS).with("filters").set("filters", MAPPER.readTree(FILTERS));
		} catch (java.io.IOException ex) {
			throw new IllegalStateException("Transaction count filters are not valid JSON", ex);
		}
	}

	/** @return the five counts, or null when the response carries no such aggregation */
	public Map<String, Object> assemble(JsonNode esResponse) {
		JsonNode buckets = esResponse == null ? null
				: esResponse.path("aggregations").path(AGG_COUNTS).get("buckets");
		if (buckets == null) {
			return null;
		}
		Map<String, Object> counts = new LinkedHashMap<>();
		for (String name : NAMES) {
			counts.put(name, buckets.path(name).path("doc_count").asLong(0L));
		}
		return counts;
	}
}
