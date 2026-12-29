package org.egov.campaignconnector.dhis2;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.destination.TargetFactory;
import org.egov.campaignconnector.destination.TargetHttpFactory;
import org.egov.campaignconnector.destination.TargetSystem;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Component
public class Dhis2TargetFactory implements TargetFactory {

    static final String TYPE = "DHIS2";

    private static final Set<String> COLUMNS = Set.of("indicator", "bucket", "targetCode", DataValue.CATEGORY, DataValue.ATTRIBUTE, "name");

    private final TargetHttpFactory http;

    public Dhis2TargetFactory(TargetHttpFactory http) {
        this.http = http;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public List<String> mistakes(Map<String, Object> options, Set<String> boundaryColumns, Set<String> indicatorColumns) {
        List<String> out = new ArrayList<>();
        options.forEach((name, value) -> {
            if (!name.equals(DataValue.ATTRIBUTE) || !(value instanceof String)) out.add("target.options can only have " + DataValue.ATTRIBUTE + ", a text");
        });
        // a typing mistake in a combo column would send every value to the default combo
        indicatorColumns.stream().filter(c -> !COLUMNS.contains(c))
                .forEach(c -> out.add("unknown column '" + c + "' in indicator-mapping.csv, possible are " + new TreeSet<>(COLUMNS)));
        return out;
    }

    @Override
    public TargetSystem open(Profile profile) {
        return new Dhis2Target(new Dhis2Client(http.open(TYPE, profile.target(), HttpHeaders.AUTHORIZATION, "ApiToken ", Map.of())),
                (String) profile.target().options().get(DataValue.ATTRIBUTE));
    }
}
