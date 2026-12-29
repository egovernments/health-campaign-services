package org.egov.campaignconnector.destination;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.Code;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.model.Issue;
import org.egov.campaignconnector.pipeline.Periods;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Our boundary, bucket and indicator -> the target's code, period and code. What has no place there becomes an issue. */
public final class Placement {

    public record Result(List<TargetValue> values, List<Issue> issues) {}

    private Placement() {}

    public static Result place(List<AggregateRow> rows, Profile profile, Campaign campaign, TargetSystem target) {
        Map<String, TargetValue> values = new LinkedHashMap<>();
        List<Issue> issues = new ArrayList<>();
        for (AggregateRow r : rows) {
            Code boundary = profile.boundaries().get(r.boundary());
            Optional<String> period = Periods.ofBucket(r.bucket(), profile, campaign);
            List<Code> indicators = profile.codes(r.indicator(), r.bucket());
            if (boundary == null) {
                issues.add(Issue.error("NO_BOUNDARY_CODE", r, "the boundary is not in boundary-mapping.csv"));
            } else if (period.isEmpty()) {
                issues.add(Issue.error("NO_PERIOD", r, "no start date is known for bucket " + r.bucket()));
            } else if (indicators.isEmpty()) {
                issues.add(Issue.error("NO_INDICATOR_CODE", r, "the indicator has no targetCode in indicator-mapping.csv for this bucket"));
            } else {
                for (Code indicator : indicators) {
                    PlacedValue placed = new PlacedValue(r, campaign, boundary, indicator, period.get(), plain(r));
                    String place = target.place(placed);
                    TargetValue other = values.putIfAbsent(place, new TargetValue(r, place, target.payload(placed)));
                    if (other != null) {
                        issues.add(Issue.error("SAME_PLACE", r, "would overwrite " + other.row().indicator() + " of bucket " + other.row().bucket()));
                    }
                }
            }
        }
        return new Result(new ArrayList<>(values.values()), issues);
    }

    private static String plain(AggregateRow r) {
        return r.value().signum() == 0 ? "0" : r.value().stripTrailingZeros().toPlainString();
    }
}
