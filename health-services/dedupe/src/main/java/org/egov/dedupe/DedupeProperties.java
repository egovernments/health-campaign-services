package org.egov.dedupe;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("dedupe")
public record DedupeProperties(Host host, ServiceUser serviceUser, String reviewerRole,
                               int reviewerAreaMaxAgeHours, Detect detect, Merge merge) {

    public record Host(String individual, String household, String project, String referral) {
    }

    public record ServiceUser(String uuid, String username, List<String> roles) {
    }

    public record Detect(int delaySeconds, long intervalMs, int birthDateWindowDays, int maxAgeYears,
                         double minNameScore) {
    }

    public record Merge(int verifySeconds, long intervalMs) {
    }
}
