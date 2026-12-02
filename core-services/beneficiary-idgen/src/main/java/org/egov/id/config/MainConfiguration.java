package org.egov.id.config;


import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.DeserializationFeature;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;

@Import({Boot4TracerConfiguration.class})
@Configuration
@ComponentScan(basePackages = {"org.egov"}, excludeFilters = @ComponentScan.Filter(
        type = org.springframework.context.annotation.FilterType.REGEX,
        pattern = {"org\\.egov\\.tracer\\.config\\.TracerConfiguration", "^org\\.egov\\.MdmsClientApplication$"}))
public class MainConfiguration {

    @Value("${app.timezone}")
    private String timeZone;

    @Value("${spring.data.redis.host}")
    private String redisHost;

    @PostConstruct
    public void initialize() {
        TimeZone.setDefault(TimeZone.getTimeZone(timeZone));
    }

    @Bean
    @Qualifier("objectMapper")
    public JsonMapper objectMapper(){
        return JsonMapper.builder().configureForJackson2()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .defaultTimeZone(TimeZone.getTimeZone(timeZone))
                .build();
    }

    @Bean
    @Qualifier("redisObjectMapper")
    public ObjectMapper redisObjectMapper() {
        return JsonMapper.builder().configureForJackson2()
                .changeDefaultVisibility(visibility -> visibility.withVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.ANY))
                .activateDefaultTyping(BasicPolymorphicTypeValidator.builder().allowIfBaseType(Object.class).build(), DefaultTyping.NON_FINAL, JsonTypeInfo.As.WRAPPER_ARRAY)
                .build();
    }

    @Bean
    public JacksonJsonHttpMessageConverter jacksonConverter(@Qualifier("objectMapper") JsonMapper objectMapper) {
        return new JacksonJsonHttpMessageConverter(objectMapper);
    }
}
