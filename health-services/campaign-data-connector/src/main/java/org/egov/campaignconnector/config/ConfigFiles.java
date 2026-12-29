package org.egov.campaignconnector.config;

import org.egov.campaignconnector.config.Profile.Bucket;
import org.egov.campaignconnector.config.Profile.MeasureType;
import org.egov.campaignconnector.config.Profile.OnConflict;
import org.egov.campaignconnector.config.Profile.PeriodType;
import org.egov.campaignconnector.config.Profile.RuleType;
import org.egov.campaignconnector.config.Profile.When;
import org.egov.campaignconnector.model.Issue.Severity;

import java.util.List;
import java.util.Map;

/** The YAML files as written. A key that is not here is reported as a mistake, so typos don't pass silently. */
final class ConfigFiles {

    private ConfigFiles() {}

    record ProfileFile(Boolean enabled, String tenantId, String pack, List<String> projectTypes, String boundaryField,
                       String timeZone, TimeFile time, TargetFile target, ScheduleFile schedule, ChecksFile checks,
                       Map<String, Map<Integer, WindowFile>> cycles) {}

    record TimeFile(Bucket bucket, PeriodType periodType) {}

    record TargetFile(String type, String baseUrl, String credentials, Integer chunkSize, OnConflict onConflict,
                      Map<String, Object> options) {}

    record ScheduleFile(When when, Integer graceDays, String startFrom, List<String> excludeCampaigns) {}

    record ChecksFile(Boolean blockOnError, Boolean zeroFill, Integer maxDataAgeHours) {}

    record WindowFile(String start, String end) {}

    record SourcesFile(Map<String, SourceFile> sources) {}

    record SourceFile(String table, Boolean latestOnly, Map<String, String> fields, Object scope) {}

    record IndicatorsFile(Map<String, Object> fragments, Map<String, IndicatorFile> indicators) {}

    record IndicatorFile(String name, String source, Object filter, MeasureFile measure, Boolean push, Boolean cumulative) {}

    record MeasureFile(MeasureType type, String field) {}

    record RulesFile(Map<String, RuleFile> rules) {}

    record RuleFile(String description, RuleType type, List<String> left, List<String> right, Severity severity,
                    Double tolerancePct) {}
}
