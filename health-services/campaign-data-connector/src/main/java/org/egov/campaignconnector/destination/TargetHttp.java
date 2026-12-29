package org.egov.campaignconnector.destination;

import org.egov.campaignconnector.config.ConnectorProperties;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.util.Map;
import java.util.function.Supplier;

/** HTTP for one outside system: address, login, timeouts, and retries of what fails on the way. */
public final class TargetHttp {

    private static final int BODY_EXCERPT = 200;

    private final String name;
    private final RestClient client;
    private final ConnectorProperties.Send settings;

    TargetHttp(String name, String baseUrl, Map<String, String> headers, ConnectorProperties.Send settings) {
        this.name = name;
        this.settings = settings;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(settings.connectTimeout()).build());
        factory.setReadTimeout(settings.readTimeout());
        this.client = RestClient.builder().requestFactory(factory).baseUrl(baseUrl).defaultHeaders(h -> headers.forEach(h::set))
                .defaultStatusHandler(HttpStatusCode::is3xxRedirection, (request, response) -> {
                    throw new TargetException(name + " redirects, usually to its login page", true, null);
                }).build();
    }

    public RestClient client() {
        return client;
    }

    /** Runs a request that is safe to repeat. */
    public <T> T call(Supplier<T> request) {
        for (int attempt = 0; ; attempt++) {
            try {
                return request.get();
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                boolean busy = status == 429 || status >= 500, login = status == 401 || status == 403;
                if (!busy || attempt >= settings.maxRetries()) {
                    throw new TargetException(name + " answered " + status + (status == 401 ? ": wrong login"
                            : status == 403 ? ": the login has no right to do this" : excerpt(e)), login, e);
                }
            } catch (ResourceAccessException e) {
                if (attempt >= settings.maxRetries()) throw new TargetException(name + " can't be reached or didn't answer in time", false, e);
            } catch (RestClientException e) {
                throw new TargetException(name + " gave an answer that can't be read, often a login or error page", false, e);
            }
            pause(attempt);
        }
    }

    private static String excerpt(RestClientResponseException e) {
        String body = e.getResponseBodyAsString().strip();
        return body.isEmpty() || body.startsWith("<") ? "" : ": " + body.substring(0, Math.min(body.length(), BODY_EXCERPT));
    }

    private void pause(int attempt) {
        try {
            Thread.sleep(settings.retryBackoff().multipliedBy(1L << attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TargetException("Stopped while waiting to try again", false, e);
        }
    }
}
