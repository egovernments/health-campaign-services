package org.egov.workerregistry.repository;

import tools.jackson.databind.ObjectMapper;
import org.egov.tracer.model.CustomException;
import org.egov.tracer.model.ServiceCallException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

@Repository
public class ServiceRequestRepository {

    private final RestTemplate restTemplate;

    private final ObjectMapper mapper;

    @Autowired
    public ServiceRequestRepository(RestTemplate restTemplate, ObjectMapper mapper) {
        this.restTemplate = restTemplate;
        this.mapper = mapper;
    }


    public Object fetchResult(StringBuilder uri, Object request) {
        Object response = null;
        try {
            response = restTemplate.postForObject(uri.toString(), request, Map.class);
        } catch (HttpClientErrorException e) {
            throw new ServiceCallException(e.getResponseBodyAsString());
        } catch (Exception e) {
            throw new CustomException("SERVICE_REQUEST_ERROR", e.getMessage());
        }

        return response;
    }
}
