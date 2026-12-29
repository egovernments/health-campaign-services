package org.egov.campaignconnector.source;

import org.egov.campaignconnector.config.ConnectorProperties;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * ClickHouse over its HTTP interface. Queries go as GET, which ClickHouse itself treats as read only. No settings are
 * sent, because a read-only database user isn't allowed to change any.
 */
@Component
public class ClickHouseClient {

    /** ClickHouse couldn't be reached or refused the query. */
    public static class ClickHouseException extends RuntimeException {
        ClickHouseException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final RestClient http;
    private final ConnectorProperties.ClickHouse settings;

    public ClickHouseClient(ConnectorProperties props) {
        this.settings = props.clickhouse();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(settings.connectTimeout()).build());
        factory.setReadTimeout(settings.readTimeout());
        this.http = RestClient.builder().requestFactory(factory)
                .defaultHeader("X-ClickHouse-User", settings.username())
                .defaultHeader("X-ClickHouse-Key", settings.password()).build();
    }

    /** Rows of the answer, one JSON object per row. */
    public JsonNode query(String sql, Map<String, String> params) {
        // without this ClickHouse would be tried as its full-rights user "default"
        if (settings.username().isBlank()) throw new ClickHouseException("no ClickHouse login: set CLICKHOUSE_USERNAME and CLICKHOUSE_PASSWORD", null);
        StringBuilder uri = new StringBuilder(settings.url()).append("/?wait_end_of_query=1&database=").append(encode(settings.database()))
                .append("&query=").append(encode(sql + "\nFORMAT JSON"));
        params.forEach((name, value) -> uri.append("&param_").append(name).append('=').append(encode(escape(value))));
        try {
            JsonNode body = http.get().uri(URI.create(uri.toString())).retrieve().body(JsonNode.class);
            return body == null ? tools.jackson.databind.node.JsonNodeFactory.instance.arrayNode() : body.path("data");
        } catch (RestClientResponseException e) {
            throw new ClickHouseException("ClickHouse refused the query: " + reason(e.getResponseBodyAsString()), e);
        } catch (ResourceAccessException e) {
            throw new ClickHouseException("ClickHouse can't be reached at " + settings.url(), e);
        }
    }

    /** The message alone; it may come inside a half-written JSON answer. */
    private static String reason(String body) {
        String text = body.substring(Math.max(0, body.indexOf("DB::Exception:"))).strip();
        return text.substring(0, Math.min(500, text.length()));
    }

    /** Parameter values are read as tab-separated text, where these characters have a meaning. */
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }
}
