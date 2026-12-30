package com.tarento.analytics.dto;

import java.util.List;

import org.egov.tracer.model.CustomException;

/** Keeps only the stock records in which one of these facilities is the sender or the receiver. */
public class FacilityFilter {

	private static final int MAX_FACILITIES = 10_000;

	public enum Role {
		ANY, SENDER, RECEIVER
	}

	private List<String> facilityIds;
	/** ANY when not sent. */
	private String role;

	public List<String> getFacilityIds() {
		return facilityIds;
	}

	public void setFacilityIds(List<String> facilityIds) {
		this.facilityIds = facilityIds;
	}

	public String getRole() {
		return role;
	}

	public void setRole(String role) {
		this.role = role;
	}

	/** An empty list is refused: ignoring it would silently return the whole campaign. */
	public void validate() {
		if (facilityIds == null || facilityIds.isEmpty() || facilityIds.size() > MAX_FACILITIES
				|| facilityIds.stream().anyMatch(id -> id == null || id.trim().isEmpty())) {
			throw new CustomException("INVALID_FACILITY_FILTER",
					"facilityFilter.facilityIds must have 1 to " + MAX_FACILITIES + " non-blank ids");
		}
		resolvedRole();
	}

	public Role resolvedRole() {
		if (role == null || role.trim().isEmpty()) {
			return Role.ANY;
		}
		for (Role candidate : Role.values()) {
			if (candidate.name().equals(role.trim())) {
				return candidate;
			}
		}
		throw new CustomException("INVALID_FACILITY_FILTER",
				"facilityFilter.role must be ANY, SENDER or RECEIVER; got '" + role + "'");
	}
}
