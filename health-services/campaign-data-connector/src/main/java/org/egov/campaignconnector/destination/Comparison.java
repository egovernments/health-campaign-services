package org.egov.campaignconnector.destination;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.List;

/**
 * What was sent against what the outside system holds now.
 *
 * @param zerosNotStored zeros the system leaves out on purpose; that is not a difference
 */
public record Comparison(int sent, int matched, int zerosNotStored, List<String> missing, List<String> different) {

    @JsonIgnore
    public boolean isClean() {
        return missing.isEmpty() && different.isEmpty();
    }
}
