package org.egov.campaignconnector.destination;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.TargetCheck;

/** Makes the {@link TargetSystem} of a profile. */
public interface TargetFactory extends TargetCheck {

    /** The name used for {@code target.type} in profile.yml. */
    String type();

    TargetSystem open(Profile profile);
}
