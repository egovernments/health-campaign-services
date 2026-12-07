package org.egov.excelingestion.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.egov.common.contract.request.RequestInfo;
import org.egov.excelingestion.config.ExcelIngestionConfig;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * WorldPop population per boundary code from the PDI service, used to fill the PDI columns of the
 * generated target sheet. PDI is optional: any failure leaves the columns empty and the sheet is still made.
 */
@Service
@Slf4j
public class PopulationService {

    // PDI rejects more than this many codes in one call (pdi.population.search.max-codes)
    private static final int MAX_CODES_PER_CALL = 5000;

    private final ExcelIngestionConfig config;

    // Its own client with a short timeout: the shared one has none, and filestore uploads need that
    private final RestTemplate pdiRestTemplate;

    public PopulationService(ExcelIngestionConfig config, ObjectMapper objectMapper) {
        this.config = config;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(config.getPdiTimeoutMs());
        requestFactory.setReadTimeout(config.getPdiTimeoutMs());
        this.pdiRestTemplate = new RestTemplate(requestFactory);
        this.pdiRestTemplate.getMessageConverters().add(0, new MappingJackson2HttpMessageConverter(objectMapper));
    }

    /**
     * Population per boundary code for the given groups, e.g. {@code {"B1": {"total": 120, "under5": 20}}}.
     * Empty when the feature flag is off, PDI has no active run, or PDI fails.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Map<String, Object>> fetchPopulation(String tenantId, String hierarchyType,
                                                            List<String> boundaryCodes, List<String> groups,
                                                            RequestInfo requestInfo) {
        Map<String, Map<String, Object>> populationByCode = new HashMap<>();
        if (!config.isPdiEnabled() || boundaryCodes == null || boundaryCodes.isEmpty()) {
            return populationByCode;
        }
        String url = config.getPdiBoundaryPopulationSearchUrl();
        try {
            for (int from = 0; from < boundaryCodes.size(); from += MAX_CODES_PER_CALL) {
                List<String> chunk = new ArrayList<>(
                        boundaryCodes.subList(from, Math.min(from + MAX_CODES_PER_CALL, boundaryCodes.size())));

                Map<String, Object> criteria = new HashMap<>();
                criteria.put("tenantId", tenantId);
                criteria.put("hierarchyType", hierarchyType);
                criteria.put("boundaryCodes", chunk);
                criteria.put("groups", groups);
                Map<String, Object> body = new HashMap<>();
                body.put("RequestInfo", requestInfo);
                body.put("BoundaryPopulationSearchCriteria", criteria);

                Map<String, Object> response = pdiRestTemplate.postForObject(url, body, Map.class);
                List<Map<String, Object>> rows = response == null ? null
                        : (List<Map<String, Object>>) response.get("BoundaryPopulation");
                if (rows == null) {
                    continue;
                }
                for (Map<String, Object> row : rows) {
                    Object code = row.get("boundaryCode");
                    Object population = row.get("population");
                    if (code != null && population instanceof Map) {
                        populationByCode.put(code.toString(), (Map<String, Object>) population);
                    }
                }
            }
            log.info("PDI population for {}/{}: {} codes requested, {} returned",
                    tenantId, hierarchyType, boundaryCodes.size(), populationByCode.size());
        } catch (Exception e) {
            log.warn("PDI population unavailable for {}/{}, target sheet generated without it: {}",
                    tenantId, hierarchyType, e.getMessage());
            populationByCode.clear();
        }
        return populationByCode;
    }
}
