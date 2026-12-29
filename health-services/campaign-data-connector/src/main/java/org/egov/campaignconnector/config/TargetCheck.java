package org.egov.campaignconnector.config;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** What a kind of target checks in a profile at startup. */
@FunctionalInterface
public interface TargetCheck {

    /**
     * Mistakes in the settings only this kind of target knows; empty = none.
     *
     * @param boundaryColumns  columns of boundary-mapping.csv
     * @param indicatorColumns columns of indicator-mapping.csv
     */
    List<String> mistakes(Map<String, Object> options, Set<String> boundaryColumns, Set<String> indicatorColumns);
}
