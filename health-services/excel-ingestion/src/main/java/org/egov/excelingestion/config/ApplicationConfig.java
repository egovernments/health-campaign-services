package org.egov.excelingestion.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.egov.tracer.config.TracerProperties;
import org.egov.common.tracer.RestTemplateLoggingInterceptor;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestTemplate;

@Configuration
public class ApplicationConfig {

    @Bean
    public JsonMapper objectMapper() {
        return JsonMapper.builder()
                .configureForJackson2()
                .disable(tools.jackson.databind.SerializationFeature.FAIL_ON_EMPTY_BEANS)
                .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .changeDefaultPropertyInclusion(incl -> incl.withContentInclusion(JsonInclude.Include.NON_NULL).withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
    }

    @Bean
    public RestTemplate restTemplate(JsonMapper objectMapper, TracerProperties tracerProperties) {
        // Keep RestTemplate bean for FileStoreService multipart file upload
        RestTemplate restTemplate = new RestTemplate();
        restTemplate.getMessageConverters().add(0, new JacksonJsonHttpMessageConverter(objectMapper));
        restTemplate.getInterceptors().add(new RestTemplateLoggingInterceptor(tracerProperties));
        return restTemplate;
    }
}
