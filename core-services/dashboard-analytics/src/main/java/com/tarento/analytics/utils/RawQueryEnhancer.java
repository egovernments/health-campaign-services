package com.tarento.analytics.utils;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.egov.tracer.model.CustomException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.constant.Constants;
import com.tarento.analytics.dto.AggregateRequestDto;
import com.tarento.analytics.dto.FacilityFilter;
import com.tarento.analytics.dto.PaginationDto;
import com.tarento.analytics.dto.RangeFilter;
import com.tarento.analytics.dto.SortCriteria;

/**
 * Adds request-driven filtering, sorting and continuation paging onto a raw-document Elasticsearch
 * query that was otherwise taken verbatim from chart configuration.
 *
 * <p>Everything here is additive and opt-in: when a request carries no pagination and no explicit
 * filters, the query is returned exactly as configuration defined it.
 */
@Component
public class RawQueryEnhancer {

	private static final Logger logger = LoggerFactory.getLogger(RawQueryEnhancer.class);
	private static final ObjectMapper MAPPER = new ObjectMapper();

	// Defaulted so the class can be unit-tested without a Spring context; Spring injects over it.
	@Autowired
	private StockSummaryAggregation stockSummaryAggregation = new StockSummaryAggregation();

	@Autowired
	private TransactionCountsAggregation transactionCountsAggregation = new TransactionCountsAggregation();

	private static final int MAX_SEARCH_LENGTH = 100;
	private static final String REGEXP_OPERATORS = ".?+*|{}[]()\"\\#@&<>~";
	private static final String[] SEARCH_FIELDS = { "Data.id.keyword", "Data.facilityName.keyword",
			"Data.transactingFacilityName.keyword", "Data.productName.keyword", "Data.nameOfUser.keyword" };
	private static final String CAMPAIGN_NUMBER = "campaignNumber";

	private static final String QUERY = "query";
	private static final String BOOL = "bool";
	private static final String FILTER = "filter";
	private static final String TERM = "term";
	private static final String TERMS = "terms";
	private static final String RANGE = "range";
	private static final String ORDER = "order";
	private static final String GTE = "gte";
	private static final String LTE = "lte";
	private static final String SOURCE = "_source";
	private static final String KEYWORD_SUFFIX = ".keyword";
	private static final java.util.regex.Pattern NUMERIC_BOUND = java.util.regex.Pattern.compile("-?\\d+(\\.\\d+)?");

	static final String SIZE = "size";
	static final String SORT = "sort";
	static final String SEARCH_AFTER = "search_after";
	static final String TRACK_TOTAL_HITS = "track_total_hits";

	/**
	 * Field appended to every paginated sort so that documents sharing a sort value cannot be
	 * repeated across pages or skipped between them.
	 *
	 * <p>Held in code rather than per-tenant configuration deliberately: it is identical for every
	 * tenant, and the indexer nests every document under {@code Data} with an {@code id}, so this
	 * holds for any index this service reads. Confirm the field is mapped with a keyword sub-field
	 * before relying on paging against a new index.
	 */
	static final String TIEBREAKER_FIELD = "Data.id.keyword";

	/**
	 * Applies the request's explicit filters and paging controls to {@code queryRoot} in place.
	 *
	 * @param queryRoot   the Elasticsearch request body built from chart configuration
	 * @param request     the incoming dashboard request
	 * @param queryConfig the chart's query configuration node; decides whether this dataset returns
	 *                    documents at all, and bounds which fields the caller may name
	 */
	public void enhance(ObjectNode queryRoot, AggregateRequestDto request, JsonNode queryConfig) {
		if (queryRoot == null || request == null || !returnsDocuments(queryConfig)) {
			return;
		}
		if (request.usesRecordOptions()) {
			requireCampaign(request, queryConfig);
		}
		Set<String> allowedFields = projectedFields(queryConfig);
		applyExplicitFilters(queryRoot, request.getTermFilters(), request.getRangeFilters(), allowedFields);
		boolean narrowed = applyFacilityFilter(queryRoot, request.getFacilityFilter(), allowedFields)
				| applySearchText(queryRoot, request.getSearchText(), allowedFields);
		if (narrowed && request.getStockSummary() != null) {
			// Totals over a narrowed set of records would look right and be wrong.
			throw new CustomException("INVALID_STOCK_SUMMARY",
					"stockSummary cannot be combined with facilityFilter or searchText");
		}
		applyPagination(queryRoot, request.getPagination(), allowedFields);
		// Totals are computed over everything the filters match, independently of how many documents
		// this page happens to return.
		stockSummaryAggregation.applyAggregation(queryRoot, request.getStockSummary());
		if (Boolean.TRUE.equals(request.getTransactionCounts())) {
			requireAllowed(StockSummaryAggregation.FIELD_ENTRY_TYPE, allowedFields, "count");
			requireAllowed(StockSummaryAggregation.FIELD_STATUS, allowedFields, "count");
			transactionCountsAggregation.applyAggregation(queryRoot, true);
		}
	}

	/** Without a campaign the query matches the records of every campaign, which looks right and is wrong. */
	private void requireCampaign(AggregateRequestDto request, JsonNode queryConfig) {
		boolean filtersByCampaign;
		try {
			filtersByCampaign = MAPPER.readTree(queryConfig.path("requestQueryMap").asText("{}")).has(CAMPAIGN_NUMBER);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("requestQueryMap of the chart is not valid JSON", e);
		}
		Object campaign = request.getFilters() == null ? null : request.getFilters().get(CAMPAIGN_NUMBER);
		if (filtersByCampaign && (campaign == null || StringUtils.isBlank(campaign.toString())
				|| Constants.Filters.FILTER_ALL.equals(campaign.toString()) || Collections.emptyList().equals(campaign))) {
			throw new CustomException("MISSING_CAMPAIGN_NUMBER", "filters.campaignNumber is mandatory");
		}
	}

	/** @return true when a filter was added */
	private boolean applyFacilityFilter(ObjectNode queryRoot, FacilityFilter filter, Set<String> allowedFields) {
		if (filter == null) {
			return false;
		}
		filter.validate();
		for (String field : new String[] { StockSummaryAggregation.FIELD_FACILITY,
				StockSummaryAggregation.FIELD_TRANSACTING_FACILITY, StockSummaryAggregation.FIELD_ENTRY_TYPE,
				StockSummaryAggregation.FIELD_EVENT_TYPE }) {
			requireAllowed(field, allowedFields, "filter");
		}
		ObjectNode facility = buildTermCondition(StockSummaryAggregation.FIELD_FACILITY, filter.getFacilityIds());
		ObjectNode other = buildTermCondition(StockSummaryAggregation.FIELD_TRANSACTING_FACILITY, filter.getFacilityIds());

		ObjectNode condition = MAPPER.createObjectNode();
		condition.with(BOOL).put("minimum_should_match", 1);
		ArrayNode should = (ArrayNode) condition.with(BOOL).withArray("should");
		if (filter.resolvedRole() == FacilityFilter.Role.ANY) {
			should.add(facility).add(other);
		} else {
			boolean sender = filter.resolvedRole() == FacilityFilter.Role.SENDER;
			// The facility field holds the sender, except in records saved by the receiver.
			ObjectNode usual = MAPPER.createObjectNode();
			usual.with(BOOL).withArray(FILTER).add(sender ? facility : other);
			usual.with(BOOL).withArray("must_not").add(savedByReceiver());
			ObjectNode reversed = MAPPER.createObjectNode();
			reversed.with(BOOL).withArray(FILTER).add(sender ? other : facility).add(savedByReceiver());
			should.add(usual).add(reversed);
		}
		queryRoot.with(QUERY).with(BOOL).withArray(FILTER).add(condition);
		return true;
	}

	/** Records with event type RECEIVED, except returns: a return always keeps the sender in the facility field. */
	private ObjectNode savedByReceiver() {
		ObjectNode condition = MAPPER.createObjectNode();
		condition.with(BOOL).withArray(FILTER)
				.add(buildTermCondition(StockSummaryAggregation.FIELD_EVENT_TYPE, "RECEIVED"));
		condition.with(BOOL).withArray("must_not")
				.add(buildTermCondition(StockSummaryAggregation.FIELD_ENTRY_TYPE, "RETURNED"));
		return condition;
	}

	/** @return true when a filter was added */
	private boolean applySearchText(ObjectNode queryRoot, String searchText, Set<String> allowedFields) {
		if (StringUtils.isBlank(searchText)) {
			return false;
		}
		String text = searchText.trim();
		if (text.length() > MAX_SEARCH_LENGTH) {
			throw new CustomException("INVALID_SEARCH_TEXT",
					"searchText can have at most " + MAX_SEARCH_LENGTH + " characters");
		}
		String pattern = containsPattern(text);
		ObjectNode condition = MAPPER.createObjectNode();
		condition.with(BOOL).put("minimum_should_match", 1);
		ArrayNode should = (ArrayNode) condition.with(BOOL).withArray("should");
		for (String field : SEARCH_FIELDS) {
			requireAllowed(field, allowedFields, "search");
			should.addObject().with("regexp").with(field).put("value", pattern).put("flags", "NONE");
		}
		queryRoot.with(QUERY).with(BOOL).withArray(FILTER).add(condition);
		return true;
	}

	/**
	 * Every letter is given in both forms, because case_insensitive of Elasticsearch works only for English letters.
	 * All other characters are plain text.
	 */
	private static String containsPattern(String text) {
		StringBuilder pattern = new StringBuilder(".*");
		text.codePoints().forEach(character -> {
			int lower = Character.toLowerCase(character);
			int upper = Character.toUpperCase(character);
			if (lower != upper) {
				pattern.append('[').appendCodePoint(lower).appendCodePoint(upper).append(']');
				return;
			}
			if (REGEXP_OPERATORS.indexOf(character) >= 0) {
				pattern.append('\\');
			}
			pattern.appendCodePoint(character);
		});
		return pattern.append(".*").toString();
	}

	/**
	 * A chart may mix document queries with aggregation queries, and the caller's paging describes
	 * only the document list. Applying it to an aggregation dataset would rewrite its {@code size: 0}
	 * and impose a sort it never asked for, so those datasets are left exactly as configured.
	 *
	 * <p>This is the same distinction {@code CompletenessCalculator} draws when deciding which
	 * datasets can meaningfully be called truncated.
	 */
	static boolean returnsDocuments(JsonNode queryConfig) {
		if (queryConfig == null || !queryConfig.hasNonNull(Constants.JsonPaths.TRANSFORM_DATA)) {
			return false;
		}
		return Constants.JsonPaths.TRANSFORM_DATA_RAW_DOCUMENTS
				.equalsIgnoreCase(queryConfig.get(Constants.JsonPaths.TRANSFORM_DATA).asText());
	}

	/**
	 * The fields a caller may filter or sort on: exactly those the chart's own {@code _source}
	 * projection already returns.
	 *
	 * <p>Bounding it this way keeps a caller from naming a field the chart does not expose — sort
	 * values come back in the continuation token, so an unbounded field name would be readable one
	 * value at a time. An empty set means the chart declared no projection, and nothing can be
	 * inferred about its fields.
	 */
	Set<String> projectedFields(JsonNode queryConfig) {
		Set<String> fields = new HashSet<>();
		if (queryConfig == null) {
			return fields;
		}
		JsonNode aggrQuery = queryConfig.get(Constants.JsonPaths.AGGREGATION_QUERY);
		if (aggrQuery == null || !aggrQuery.isTextual()) {
			return fields;
		}
		try {
			JsonNode source = MAPPER.readTree(aggrQuery.asText()).get(SOURCE);
			if (source != null && source.isArray()) {
				for (JsonNode field : source) {
					fields.add(field.asText());
				}
			}
		} catch (Exception ex) {
			logger.warn("Could not read the configured _source projection; caller-named fields will not be "
					+ "restricted for this query: {}", ex.getMessage());
		}
		return fields;
	}

	/**
	 * @param field         a caller-supplied field path, possibly with a {@code .keyword} sub-field
	 * @param allowedFields the chart's projection; an empty set imposes no restriction
	 */
	private void requireAllowed(String field, Set<String> allowedFields, String usage) {
		if (allowedFields.isEmpty()) {
			return;
		}
		String base = field.endsWith(KEYWORD_SUFFIX)
				? field.substring(0, field.length() - KEYWORD_SUFFIX.length())
				: field;
		if (allowedFields.contains(base) || allowedFields.contains(field)) {
			return;
		}
		// A projection may be a wildcard ("Data.*"): the chart returns everything under that prefix,
		// so any field under it is fair game. Without this, a wildcard-projected chart could never
		// use request-driven sorting or filtering at all.
		for (String allowed : allowedFields) {
			if (allowed.endsWith("*") && base.startsWith(allowed.substring(0, allowed.length() - 1))) {
				return;
			}
		}
		throw new CustomException("INVALID_REQUEST_FIELD", "Cannot " + usage + " on '" + field
				+ "': this chart returns only " + allowedFields);
	}

	/**
	 * Appends exact-match and range conditions to the query's bool filter clause.
	 *
	 * <p>These bypass the per-tenant {@code requestQueryMap}, so a tenant whose configuration was
	 * never given a mapping can still filter server-side.
	 */
	void applyExplicitFilters(ObjectNode queryRoot, Map<String, Object> termFilters, List<RangeFilter> rangeFilters,
			Set<String> allowedFields) {
		boolean hasTerms = termFilters != null && !termFilters.isEmpty();
		boolean hasRanges = rangeFilters != null && !rangeFilters.isEmpty();
		if (!hasTerms && !hasRanges) {
			return;
		}

		ArrayNode filterArray = (ArrayNode) queryRoot.with(QUERY).with(BOOL).withArray(FILTER);

		if (hasTerms) {
			for (Map.Entry<String, Object> entry : termFilters.entrySet()) {
				String field = entry.getKey();
				Object value = entry.getValue();
				if (StringUtils.isBlank(field) || value == null) {
					continue;
				}
				String trimmed = field.trim();
				requireAllowed(trimmed, allowedFields, "filter");
				filterArray.add(buildTermCondition(trimmed, value));
			}
		}

		if (hasRanges) {
			for (RangeFilter rangeFilter : rangeFilters) {
				if (rangeFilter == null || StringUtils.isBlank(rangeFilter.getField()) || !rangeFilter.hasBound()) {
					continue;
				}
				String trimmed = rangeFilter.getField().trim();
				requireAllowed(trimmed, allowedFields, "filter");
				requireNumericBounds(trimmed, rangeFilter);
				filterArray.add(buildRangeCondition(trimmed, rangeFilter));
			}
		}
	}

	/**
	 * Bounds must be numeric (epoch milliseconds for time fields). A non-numeric bound passes field
	 * validation, but Elasticsearch rejects the whole query — and that rejection is swallowed
	 * upstream into an empty, successful-looking response, which is the exact silent failure this
	 * feature exists to remove. Refusing here keeps the failure loud and attributable to the caller.
	 */
	private void requireNumericBounds(String field, RangeFilter rangeFilter) {
		for (Object bound : new Object[] { rangeFilter.getFrom(), rangeFilter.getTo() }) {
			if (bound == null || bound instanceof Number) {
				continue;
			}
			if (bound instanceof String && NUMERIC_BOUND.matcher((String) bound).matches()) {
				continue;
			}
			throw new CustomException("INVALID_RANGE_FILTER", "Range bound for '" + field
					+ "' must be numeric (epoch milliseconds for time fields); got '" + bound + "'");
		}
	}

	private ObjectNode buildTermCondition(String field, Object value) {
		ObjectNode condition = MAPPER.createObjectNode();
		if (value instanceof Collection || value.getClass().isArray()) {
			condition.with(TERMS).set(field, MAPPER.valueToTree(value));
		} else {
			condition.with(TERM).set(field, MAPPER.valueToTree(value));
		}
		return condition;
	}

	private ObjectNode buildRangeCondition(String field, RangeFilter rangeFilter) {
		ObjectNode condition = MAPPER.createObjectNode();
		ObjectNode bounds = condition.with(RANGE).with(field);
		if (rangeFilter.getFrom() != null) {
			bounds.set(GTE, MAPPER.valueToTree(rangeFilter.getFrom()));
		}
		if (rangeFilter.getTo() != null) {
			bounds.set(LTE, MAPPER.valueToTree(rangeFilter.getTo()));
		}
		return condition;
	}

	/**
	 * Applies page size, sort order, continuation token and exact-count opt-in.
	 *
	 * <p>Paging is continuation-based because Elasticsearch's result-window limit applies to
	 * {@code from + size}; offset paging would hit the same ceiling the unpaged query does.
	 */
	void applyPagination(ObjectNode queryRoot, PaginationDto pagination, Set<String> allowedFields) {
		if (pagination == null || pagination.isEmpty()) {
			return;
		}

		if (pagination.getSize() != null) {
			if (pagination.getSize() < 0) {
				throw new CustomException("INVALID_PAGINATION", "pagination.size must not be negative");
			}
			queryRoot.put(SIZE, pagination.getSize());
		}

		ArrayNode sortArray = null;
		if (pagination.hasSort()) {
			sortArray = buildSortArray(pagination.getSort(), allowedFields);
			queryRoot.set(SORT, sortArray);
		}

		if (pagination.hasSearchAfter()) {
			if (sortArray == null) {
				throw new CustomException("INVALID_PAGINATION",
						"pagination.searchAfter requires pagination.sort: a continuation token is only "
								+ "interpretable against the sort that produced it");
			}
			if (pagination.getSearchAfter().size() != sortArray.size()) {
				throw new CustomException("INVALID_PAGINATION", "pagination.searchAfter has " + pagination.getSearchAfter().size()
						+ " value(s) but the sort has " + sortArray.size()
						+ " clause(s); pass back the nextPageToken exactly as it was returned");
			}
			queryRoot.set(SEARCH_AFTER, MAPPER.valueToTree(pagination.getSearchAfter()));
		}

		if (Boolean.TRUE.equals(pagination.getTrackTotalHits())) {
			queryRoot.put(TRACK_TOTAL_HITS, true);
		}
	}

	/** The caller's sort key, followed by the tiebreaker that makes paging stable. */
	private ArrayNode buildSortArray(SortCriteria criteria, Set<String> allowedFields) {
		String field = criteria.getField().trim();
		requireAllowed(field, allowedFields, "sort");

		String order = criteria.resolvedOrder();
		ArrayNode sortArray = MAPPER.createArrayNode();
		sortArray.add(sortClause(field, order));
		if (!field.equals(TIEBREAKER_FIELD)) {
			sortArray.add(sortClause(TIEBREAKER_FIELD, order));
		}
		return sortArray;
	}

	private ObjectNode sortClause(String field, String order) {
		ObjectNode clause = MAPPER.createObjectNode();
		clause.with(field).put(ORDER, order);
		return clause;
	}
}
