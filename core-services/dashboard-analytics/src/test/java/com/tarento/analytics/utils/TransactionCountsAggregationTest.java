package com.tarento.analytics.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

class TransactionCountsAggregationTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private final TransactionCountsAggregation counts = new TransactionCountsAggregation();

	@Test
	@DisplayName("nothing is added unless the caller asks for counts")
	void countsAreOptIn() {
		ObjectNode query = MAPPER.createObjectNode();
		counts.applyAggregation(query, null);
		counts.applyAggregation(query, false);
		assertFalse(query.has("aggs"));
	}

	@Test
	@DisplayName("all five counts are asked for and read back")
	void countsAreReadBack() throws Exception {
		ObjectNode query = MAPPER.createObjectNode();
		counts.applyAggregation(query, true);
		assertEquals(5, query.path("aggs").path("transactionCounts").path("filters").path("filters").size());

		assertEquals("{total=9, completed=4, pending=2, rejected=2, returned=1}",
				counts.assemble(MAPPER.readTree("{\"aggregations\":{\"transactionCounts\":{\"buckets\":{"
						+ "\"total\":{\"doc_count\":9},\"completed\":{\"doc_count\":4},\"pending\":{\"doc_count\":2},"
						+ "\"rejected\":{\"doc_count\":2},\"returned\":{\"doc_count\":1}}}}}")).toString());
	}

	@Test
	@DisplayName("a failed or unrelated response gives no counts instead of zeros")
	void missingAggregationGivesNull() throws Exception {
		assertNull(counts.assemble(null));
		assertNull(counts.assemble(MAPPER.readTree("null")));
		assertNull(counts.assemble(MAPPER.readTree("{\"hits\":{}}")));
	}
}
