package org.egov.dedupe;

import org.egov.dedupe.DedupeProperties.Host;

/** The HCM records that dedupe reads or updates, with the names their APIs use. */
enum Entity {
    INDIVIDUAL("/individual/v1", "Individual", "Individual"),
    HOUSEHOLD("/household/v1", "Household", "Households"),
    MEMBER("/household/member/v1", "HouseholdMember", "HouseholdMembers"),
    BENEFICIARY("/project/beneficiary/v1", "ProjectBeneficiary", "ProjectBeneficiaries"),
    TASK("/project/task/v1", "Task", "Tasks"),
    STAFF("/project/staff/v1", "ProjectStaff", "ProjectStaff"),
    SIDE_EFFECT("/referralmanagement/side-effect/v1", "SideEffect", "SideEffects"),
    REFERRAL("/referralmanagement/v1", "Referral", "Referrals");

    final String path;
    final String requestKey;
    final String responseKey;

    Entity(String path, String requestKey, String responseKey) {
        this.path = path;
        this.requestKey = requestKey;
        this.responseKey = responseKey;
    }

    String host(Host host) {
        return switch (this) {
            case INDIVIDUAL -> host.individual();
            case HOUSEHOLD, MEMBER -> host.household();
            case BENEFICIARY, TASK, STAFF -> host.project();
            case SIDE_EFFECT, REFERRAL -> host.referral();
        };
    }
}
