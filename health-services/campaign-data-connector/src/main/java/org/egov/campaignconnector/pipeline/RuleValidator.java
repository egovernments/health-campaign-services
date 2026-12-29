package org.egov.campaignconnector.pipeline;

import org.egov.campaignconnector.config.Profile.Rule;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Issue;
import org.egov.campaignconnector.model.Issue.Severity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Compares indicators with each other for every boundary and bucket. */
public final class RuleValidator {

    private RuleValidator() {}

    private record Place(String boundary, String bucket) {}

    public static List<Issue> validate(List<AggregateRow> rows, List<Rule> rules) {
        List<Issue> issues = new ArrayList<>();
        Map<Place, Map<String, BigDecimal>> places = new LinkedHashMap<>();
        for (AggregateRow r : rows) {
            if (r.value().signum() < 0) issues.add(Issue.error("NEGATIVE", r, "value is " + r.value().toPlainString()));
            places.computeIfAbsent(new Place(r.boundary(), r.bucket()), k -> new LinkedHashMap<>()).put(r.indicator(), r.value());
        }
        places.forEach((place, values) -> {
            for (Rule rule : rules) {
                BigDecimal left = sum(rule.left(), values), right = sum(rule.right(), values);
                BigDecimal allowed = right.abs().multiply(BigDecimal.valueOf(rule.tolerancePct())).movePointLeft(2);
                BigDecimal gap = left.subtract(right);
                boolean ok = switch (rule.type()) {
                    case AT_MOST -> gap.compareTo(allowed) <= 0;
                    case SUM_EQUALS -> gap.abs().compareTo(allowed) <= 0;
                };
                if (!ok) {
                    issues.add(new Issue(rule.error() ? Severity.ERROR : Severity.WARN, "RULE_" + rule.id(), null, place.boundary(),
                            place.bucket(), left.toPlainString() + (rule.type() == org.egov.campaignconnector.config.Profile.RuleType.AT_MOST
                            ? " should be at most " : " should equal ") + right.toPlainString()));
                }
            }
        });
        return issues;
    }

    private static BigDecimal sum(List<String> names, Map<String, BigDecimal> values) {
        return values.entrySet().stream().filter(e -> names.stream().anyMatch(n -> matches(n, e.getKey())))
                .map(Map.Entry::getValue).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** {@code *} in a rule stands for any text. */
    public static boolean matches(String name, String indicator) {
        return name.equals(indicator)
                || name.contains("*") && Pattern.matches(Pattern.quote(name).replace("*", "\\E.*\\Q"), indicator);
    }
}
