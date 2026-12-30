package com.tarento.analytics.dto;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.egov.tracer.model.CustomException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** One page of the stock summary list. A page is counted in facilities, not in rows. */
public class StockSummaryPage {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	public static final int DEFAULT_SIZE = 50;
	public static final int MAX_SIZE = 200;

	private Integer size;
	/** nextPage of the previous response; not sent for the first page. */
	private String after;

	public Integer getSize() {
		return size;
	}

	public void setSize(Integer size) {
		this.size = size;
	}

	public String getAfter() {
		return after;
	}

	public void setAfter(String after) {
		this.after = after;
	}

	public int resolvedSize() {
		if (size == null) {
			return DEFAULT_SIZE;
		}
		if (size < 1 || size > MAX_SIZE) {
			throw new CustomException("INVALID_STOCK_SUMMARY", "stockSummary.page.size must be 1 to " + MAX_SIZE);
		}
		return size;
	}

	/** Name and id of the last facility already shown, or null for the first page. */
	public String[] resolvedAfter() {
		if (after == null || after.trim().isEmpty()) {
			return null;
		}
		try {
			JsonNode token = MAPPER.readTree(Base64.getUrlDecoder().decode(after.trim()));
			if (token.path("n").isTextual() && token.path("i").isTextual()) {
				return new String[] { token.get("n").asText(), token.get("i").asText() };
			}
		} catch (Exception ex) {
			// falls through to the error below
		}
		throw new CustomException("INVALID_PAGINATION",
				"stockSummary.page.after is not valid; pass back nextPage exactly as it was returned");
	}

	public static String tokenFor(String sortName, String facilityId) {
		String json = MAPPER.createObjectNode().put("n", sortName).put("i", facilityId).toString();
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
	}
}
