package org.egov.dedupe;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Reads only ids from the HCM events. The values come later from the HCM APIs. */
@Component
class HcmEventListener {
    private static final Logger log = LoggerFactory.getLogger(HcmEventListener.class);

    private final ObjectMapper mapper;
    private final MatchRepository matches;
    private final LinkRepository links;
    private final DedupeProperties properties;

    HcmEventListener(ObjectMapper mapper, MatchRepository matches, LinkRepository links, DedupeProperties properties) {
        this.mapper = mapper;
        this.matches = matches;
        this.links = links;
        this.properties = properties;
    }

    @KafkaListener(topicPattern = "${dedupe.topic.enrolment}")
    void onEnrolment(String event) {
        for (JsonNode record : records(event)) {
            check(record, record.path("beneficiaryClientReferenceId").asText(""));
            mergeAgain(record, "clientReferenceId");
        }
    }

    @KafkaListener(topicPattern = "${dedupe.topic.individual}")
    void onIndividual(String event) {
        for (JsonNode record : records(event)) {
            check(record, record.path("clientReferenceId").asText(""));
        }
    }

    @KafkaListener(topicPattern = "${dedupe.topic.attached}")
    void onAttached(String event) {
        for (JsonNode record : records(event)) {
            mergeAgain(record, "projectBeneficiaryClientReferenceId");
            links.recheckDoses(record.path("tenantId").asText(""), record.path("projectBeneficiaryClientReferenceId").asText(""),
                    properties.merge().verifySeconds());
        }
    }

    /** A phone with old data can still write to a dormant enrolment. Then the merge of that link starts again. */
    private void mergeAgain(JsonNode record, String enrolmentField) {
        links.mergeAgain(record.path("tenantId").asText(""), record.path(enrolmentField).asText(""),
                properties.merge().verifySeconds());
    }

    private void check(JsonNode record, String childRef) {
        String tenantId = record.path("tenantId").asText("");
        if (!childRef.isEmpty() && !tenantId.isEmpty()) {
            matches.addPending(tenantId, childRef, properties.detect().delaySeconds());
        }
    }

    private Iterable<JsonNode> records(String event) {
        try {
            JsonNode root = mapper.readTree(event);
            return root.isArray() ? root : List.of(root);
        } catch (Exception e) {
            // The content is not logged, because it can hold personal data.
            log.warn("An event of {} characters is not JSON and was ignored", event == null ? 0 : event.length());
            return List.of();
        }
    }
}
