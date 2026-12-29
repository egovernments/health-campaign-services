package org.egov.campaignconnector.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Settings of the deployment itself. Everything about a campaign or a project type is in {@code configDir}. */
@ConfigurationProperties(prefix = "connector")
public record ConnectorProperties(String configDir, ClickHouse clickhouse, Send send, Runs runs) {

    public record ClickHouse(String url, String database, String username, String password,
                             Duration connectTimeout, Duration readTimeout) {}

    public record Send(Duration connectTimeout, Duration readTimeout, int maxRetries, Duration retryBackoff) {}

    public record Runs(Duration staleAfter) {}
}
