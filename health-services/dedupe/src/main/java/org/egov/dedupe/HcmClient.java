package org.egov.dedupe;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

/**
 * Calls the public HCM APIs. Records stay raw JSON, so an update sends back every field that the
 * search returned, also fields that this service does not know.
 */
@Component
class HcmClient {
    private static final int PAGE = 100;

    private final RestTemplate rest;
    private final ObjectMapper mapper;
    private final DedupeProperties properties;

    HcmClient(RestTemplateBuilder builder, ObjectMapper mapper, DedupeProperties properties) {
        this.rest = builder.setConnectTimeout(Duration.ofSeconds(5)).setReadTimeout(Duration.ofSeconds(30)).build();
        this.mapper = mapper;
        this.properties = properties;
    }

    /** Active records where {@code field} is one of {@code values}. */
    List<ObjectNode> search(Entity entity, String tenantId, String field, List<String> values) {
        List<ObjectNode> found = new ArrayList<>();
        for (int from = 0; from < values.size(); from += PAGE) {
            List<String> part = values.subList(from, Math.min(from + PAGE, values.size()));
            for (int offset = 0; ; offset += PAGE) {
                JsonNode page = call(entity, "/_search?tenantId={tenant}&limit=" + PAGE + "&offset=" + offset,
                        tenantId, mapper.valueToTree(Map.of(field, part))).path(entity.responseKey);
                page.forEach(node -> found.add((ObjectNode) node));
                if (page.size() < PAGE) {
                    break;
                }
            }
        }
        return found.stream().filter(node -> !node.path("isDeleted").asBoolean(false)).toList();
    }

    /** HCM checks the update at once and saves it a short time later. */
    void update(Entity entity, String tenantId, ObjectNode record) {
        call(entity, "/_update?tenantId={tenant}", tenantId, record);
    }

    /** The project ids from the top project to this project, joined with a dot. */
    String projectPath(String tenantId, String projectId) {
        ObjectNode body = mapper.createObjectNode();
        ArrayNode projects = body.putArray("Projects");
        projects.addObject().put("id", projectId).put("tenantId", tenantId);
        JsonNode project = post(properties.host().project() + "/project/v1/_search?tenantId={tenant}&limit=1&offset=0",
                tenantId, body).path("Project").path(0);
        String path = project.path("projectHierarchy").asText("");
        return path.isEmpty() ? projectId : path;
    }

    private JsonNode call(Entity entity, String suffix, String tenantId, JsonNode payload) {
        ObjectNode body = mapper.createObjectNode();
        body.set(entity.requestKey, payload);
        return post(entity.host(properties.host()) + entity.path + suffix, tenantId, body);
    }

    private JsonNode post(String url, String tenantId, ObjectNode body) {
        body.set("RequestInfo", requestInfo(tenantId));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String path = url.replaceFirst("\\?.*", "").replaceFirst("https?://[^/]+", "");
        try {
            JsonNode answer = rest.postForObject(url, new HttpEntity<>(body, headers), JsonNode.class, tenantId);
            return answer == null ? mapper.createObjectNode() : answer;
        } catch (RestClientResponseException e) {
            throw new HcmException(path + " answered " + e.getStatusCode().value() + " " + errorCodes(e));
        } catch (RestClientException e) {
            throw new HcmException(path + " did not answer");
        }
    }

    /** Only the codes: the error text of HCM can hold the record. */
    private List<String> errorCodes(RestClientResponseException e) {
        try {
            return mapper.readTree(e.getResponseBodyAsByteArray()).findValuesAsText("code").stream()
                    .filter(code -> code.matches("[A-Za-z0-9_.]{1,80}")).distinct().limit(5).toList();
        } catch (Exception unreadable) {
            return List.of();
        }
    }

    private ObjectNode requestInfo(String tenantId) {
        ObjectNode info = mapper.createObjectNode().put("apiId", "dedupe").put("msgId", "dedupe|en_IN");
        ObjectNode user = info.putObject("userInfo").put("uuid", properties.serviceUser().uuid())
                .put("userName", properties.serviceUser().username()).put("type", "SYSTEM").put("tenantId", tenantId);
        ArrayNode roles = user.putArray("roles");
        properties.serviceUser().roles().forEach(role ->
                roles.addObject().put("code", role).put("name", role).put("tenantId", tenantId));
        return info;
    }
}
