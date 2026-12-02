package org.egov.servicerequest.config;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.DeserializationFeature;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;

@org.springframework.context.annotation.Configuration
@Data
@Import({Boot4TracerConfiguration.class})
@NoArgsConstructor
@AllArgsConstructor
@Setter
@Getter
public class Configuration {
    @Value("${app.timezone}")
    private String timeZone;

    @PostConstruct
    public void initialize() {
        TimeZone.setDefault(TimeZone.getTimeZone(timeZone));
    }

    @Bean
    public JsonMapperBuilderCustomizer serviceRequestJsonMapperCustomizer() {
        return builder -> builder.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .defaultTimeZone(TimeZone.getTimeZone(timeZone));
    }

    @Bean
    public JacksonJsonHttpMessageConverter jacksonConverter(JsonMapper objectMapper) {
        return new JacksonJsonHttpMessageConverter(objectMapper);
    }

    // Pagination
    @Value("${egov.service.request.default.offset}")
    private Integer defaultOffset;

    @Value("${egov.service.request.default.limit}")
    private Integer defaultLimit;

    @Value("${egov.service.request.max.limit}")
    private Integer maxLimit;

    // Kafka topics
    @Value("${egov.service.definition.create.topic}")
    private String serviceDefinitionCreateTopic;

    @Value("${egov.service.definition.update.topic}")
    private String serviceDefinitionUpdateTopic;

    @Value("${egov.service.create.topic}")
    private String serviceCreateTopic;

    @Value("${egov.service.update.topic}")
    private String serviceUpdateTopic;

    @Value("${egov.max.string.input.size}")
    private Integer maxStringInputSize;

}
