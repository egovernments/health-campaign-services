package org.egov.common.tracer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.egov.tracer.config.TracerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpMessage;
import org.springframework.http.HttpRequest;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.util.CollectionUtils;

/**
 * Spring 7 API port reconstructed from the DIGIT tracer 2.9.3 interceptor bytecode.
 * Keep its logger category, header propagation, body selection and exception handling.
 */
public class RestTemplateLoggingInterceptor implements ClientHttpRequestInterceptor {
    private static final Logger log = LoggerFactory.getLogger(
            "org.egov.tracer.http.RestTemplateLoggingInterceptor");
    private static final String EMPTY_BODY = "<NOT-AVAILABLE>";
    private static final List<String> JSON_MEDIA_TYPES = Arrays.asList(
            "application/json;charset=UTF-8", "application/json");

    private final TracerProperties tracerProperties;

    public RestTemplateLoggingInterceptor(TracerProperties tracerProperties) {
        this.tracerProperties = tracerProperties;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body,
            ClientHttpRequestExecution execution) throws IOException {
        try {
            request.getHeaders().add("x-correlation-id", MDC.get("CORRELATION_ID"));
            List<String> tenantIds = request.getHeaders().get("tenantId");
            if (CollectionUtils.isEmpty(tenantIds)) {
                request.getHeaders().add("tenantId", MDC.get("TENANTID"));
            }
            logRequest(request, body);
            ClientHttpResponse response = execution.execute(request, body);
            if (tracerProperties.isRestTemplateDetailedLoggingEnabled() && isBodyCompatibleForParsing(request)) {
                logResponse(response, request);
            } else {
                log.info("Received response from {}", request.getURI());
            }
            return response;
        } catch (Exception exception) {
            log.warn(String.format("Received error response from %s", request.getURI()), exception);
            throw exception;
        }
    }

    private void logResponse(ClientHttpResponse response, HttpRequest request) throws IOException {
        if (tracerProperties.isRestTemplateDetailedLoggingEnabled() && isBodyCompatibleForParsing(request)) {
            String body = getBodyString(response);
            log.info("Received from {} response code {} and body {}:", request.getURI(),
                    response.getStatusCode(), body);
        } else {
            log.info("Received response from {}", request.getURI());
        }
    }

    private void logRequest(HttpRequest request, byte[] body) {
        if (tracerProperties.isRestTemplateDetailedLoggingEnabled() && isBodyCompatibleForParsing(request)) {
            log.info("Sending request to {} with verb {} with body {}", request.getURI(),
                    request.getMethod().name(), getBody(body));
        } else {
            log.info("Sending request to {} with verb {}", request.getURI(), request.getMethod().name());
        }
    }

    private String getBody(byte[] body) {
        return body == null ? EMPTY_BODY : new String(body);
    }

    private boolean isBodyCompatibleForParsing(HttpMessage message) {
        MediaType contentType = message.getHeaders().getContentType();
        return contentType != null && JSON_MEDIA_TYPES.contains(contentType.toString());
    }

    private String getBodyString(ClientHttpResponse response) {
        try {
            if (response != null && response.getBody() != null) {
                return new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
            }
            return EMPTY_BODY;
        } catch (IOException exception) {
            log.error("Error reading response body", exception);
            return EMPTY_BODY;
        }
    }
}
