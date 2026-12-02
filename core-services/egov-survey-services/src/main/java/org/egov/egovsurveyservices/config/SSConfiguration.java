package org.egov.egovsurveyservices.config;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.SerializationFeature;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;

@Component
@Data
@Import({Boot4TracerConfiguration.class})
@NoArgsConstructor
@AllArgsConstructor
public class SSConfiguration {

    @Value("${app.timezone}")
    private String timeZone;

    @PostConstruct
    public void initialize() {
        TimeZone.setDefault(TimeZone.getTimeZone(timeZone));
    }

    @Bean
    public JsonMapperBuilderCustomizer emptyBeanSerializationCustomizer() {
        return builder -> builder.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    }
    @Bean
    public JacksonJsonHttpMessageConverter jacksonConverter(JsonMapper objectMapper) {
        JacksonJsonHttpMessageConverter converter = new JacksonJsonHttpMessageConverter(objectMapper);
        return converter;
    }

}
