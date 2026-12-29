package org.egov.campaignconnector.destination;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.TargetCheck;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The kinds of outside systems this build can send to. */
@Component
public class Targets {

    private final Map<String, TargetFactory> factories;

    public Targets(List<TargetFactory> factories) {
        this.factories = factories.stream().collect(Collectors.toMap(TargetFactory::type, Function.identity()));
    }

    /** Type -> what it checks in a profile. */
    public Map<String, TargetCheck> types() {
        return Map.copyOf(factories);
    }

    public TargetSystem of(Profile profile) {
        return factories.get(profile.target().type()).open(profile);
    }
}
