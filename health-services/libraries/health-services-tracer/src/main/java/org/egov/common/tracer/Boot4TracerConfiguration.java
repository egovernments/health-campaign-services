package org.egov.common.tracer;

import org.egov.tracer.config.ObjectMapperFactory;
import org.egov.tracer.config.TracerProperties;
import org.egov.tracer.http.filters.TracerFilter;
import org.egov.tracer.kafka.MdcRecordInterceptor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.PropertySource;
import org.springframework.core.env.Environment;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.web.client.RestTemplate;

/** Boot 4 API port of DIGIT tracer 2.9.3 configuration, retaining its tracer services. */
@Configuration
@EnableAspectJAutoProxy
@ComponentScan(basePackages = "org.egov.tracer", excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX, pattern = "org\\.egov\\.tracer\\.config\\.TracerConfiguration"))
@PropertySource("classpath:tracer.properties")
@EnableConfigurationProperties(TracerProperties.class)
public class Boot4TracerConfiguration {

    @Bean
    public ObjectMapperFactory objectMapperFactory(TracerProperties tracerProperties, Environment environment) {
        return new ObjectMapperFactory(tracerProperties, environment);
    }

    @Bean(name = "logAwareRestTemplate")
    public RestTemplate logAwareRestTemplate(RestTemplateBuilder builder, TracerProperties tracerProperties) {
        return builder.requestFactory(() -> new BufferingClientHttpRequestFactory(
                        new SimpleClientHttpRequestFactory()))
                .interceptors(new RestTemplateLoggingInterceptor(tracerProperties))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "tracer.kafka.mdc.enabled", havingValue = "true", matchIfMissing = true)
    public RecordInterceptor<Object, Object> mdcRecordInterceptor() {
        return new MdcRecordInterceptor();
    }

    @Bean
    @ConditionalOnProperty(name = "tracer.filter.enabled", havingValue = "true", matchIfMissing = true)
    public FilterRegistrationBean<TracerFilter> tracerFilter(
            ObjectMapperFactory objectMapperFactory, TracerProperties tracerProperties) {
        TracerFilter filter = new TracerFilter(tracerProperties, objectMapperFactory);
        FilterRegistrationBean<TracerFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        registration.setName("TracerFilter");
        registration.setOrder(1);
        return registration;
    }
}
