package com.tarento.analytics.dto;

import java.util.List;
import java.util.Locale;

import org.egov.tracer.model.CustomException;

/**
 * Opt-in request for per-facility, per-product stock totals computed by the service.
 *
 * <p>Without this the same figures are produced by pulling every transaction into the browser and
 * looping over them, which is only correct while the whole campaign fits in one response.
 *
 * <p>Both limits bound how many buckets Elasticsearch is asked to build, and their product is
 * additionally bounded by the aggregation's bucket budget (see
 * {@code StockSummaryAggregation.MAX_BUCKET_BUDGET}) so that a request can never trip the
 * cluster's bucket breaker — that failure is swallowed upstream and would surface as a silently
 * empty response, the exact defect this feature exists to remove. The defaults sit inside the
 * budget; a caller raising one limit may need to lower the other. Whether the facility list
 * should instead come from the campaign hierarchy is an open question; until it is settled the
 * limit is the caller's, and the response reports when it was hit rather than quietly truncating.
 */
public class StockSummaryRequest {

	private static final int DEFAULT_FACILITY_LIMIT = 250;
	private static final int DEFAULT_PRODUCT_LIMIT = 15;
	private static final int MAX_LIMIT = 10000;

	/** Maximum number of facilities to return totals for. */
	private Integer facilityLimit;

	/** Maximum number of products per facility. */
	private Integer productLimit;

	/**
	 * Which facilities appear as rows. Null means every facility the filters touch, which is the
	 * honest default when the caller has not said whose summary this is.
	 */
	private FacilityScope facilityScope;

	private static final int MAX_FACILITY_IDS = 200;
	private static final int MAX_SEARCH_LENGTH = 100;

	/** Totals for exactly these facilities. Cannot be combined with a scope or a page. */
	private List<String> facilityIds;

	/** Return the facilities of {@link #facilityScope} page by page, sorted by name. */
	private StockSummaryPage page;

	/** Contains-search on facility name and id; used with {@link #page}. */
	private String facilitySearchText;

	public List<String> getFacilityIds() {
		return facilityIds;
	}

	public void setFacilityIds(List<String> facilityIds) {
		this.facilityIds = facilityIds;
	}

	public StockSummaryPage getPage() {
		return page;
	}

	public void setPage(StockSummaryPage page) {
		this.page = page;
	}

	public String getFacilitySearchText() {
		return facilitySearchText;
	}

	public void setFacilitySearchText(String facilitySearchText) {
		this.facilitySearchText = facilitySearchText;
	}

	public boolean pagingRequested() {
		return page != null || resolvedFacilitySearchText() != null;
	}

	/** Lower-cased search text, or null when there is nothing to search for. */
	public String resolvedFacilitySearchText() {
		if (facilitySearchText == null || facilitySearchText.trim().isEmpty()) {
			return null;
		}
		String text = facilitySearchText.trim();
		if (text.length() > MAX_SEARCH_LENGTH) {
			throw new CustomException("INVALID_SEARCH_TEXT",
					"stockSummary.facilitySearchText can have at most " + MAX_SEARCH_LENGTH + " characters");
		}
		return text.toLowerCase(Locale.ROOT);
	}

	/** Refuses unclear requests up front, because a rejected query comes back as an empty success. */
	public void validate() {
		resolvedFacilitySearchText();
		if (facilityIds != null) {
			if (facilityIds.isEmpty() || facilityIds.size() > MAX_FACILITY_IDS
					|| facilityIds.stream().anyMatch(id -> id == null || id.trim().isEmpty())) {
				throw new CustomException("INVALID_STOCK_SUMMARY",
						"stockSummary.facilityIds must have 1 to " + MAX_FACILITY_IDS + " non-blank ids");
			}
			if (facilityScope != null || pagingRequested()) {
				throw new CustomException("INVALID_STOCK_SUMMARY",
						"stockSummary.facilityIds cannot be combined with facilityScope, page or facilitySearchText");
			}
		}
		if (pagingRequested()) {
			if (facilityScope == null) {
				throw new CustomException("INVALID_STOCK_SUMMARY",
						"stockSummary.page and facilitySearchText need facilityScope");
			}
			if (page != null) {
				page.resolvedSize();
				page.resolvedAfter();
			}
		}
	}

	public Integer getFacilityLimit() {
		return facilityLimit;
	}

	public void setFacilityLimit(Integer facilityLimit) {
		this.facilityLimit = facilityLimit;
	}

	public Integer getProductLimit() {
		return productLimit;
	}

	public void setProductLimit(Integer productLimit) {
		this.productLimit = productLimit;
	}

	public FacilityScope getFacilityScope() {
		return facilityScope;
	}

	public void setFacilityScope(FacilityScope facilityScope) {
		this.facilityScope = facilityScope;
	}

	public int resolvedFacilityLimit() {
		return clamp(facilityLimit, DEFAULT_FACILITY_LIMIT);
	}

	public int resolvedProductLimit() {
		return clamp(productLimit, DEFAULT_PRODUCT_LIMIT);
	}

	private int clamp(Integer requested, int fallback) {
		if (requested == null) {
			return fallback;
		}
		if (requested <= 0) {
			throw new CustomException("INVALID_STOCK_SUMMARY", "stockSummary limits must be greater than zero");
		}
		return Math.min(requested, MAX_LIMIT);
	}
}
