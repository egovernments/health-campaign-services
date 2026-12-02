package org.egov.healthnotification.config;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.egov.common.utils.MultiStateInstanceUtil;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.jedis.JedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;

@Import({Boot4TracerConfiguration.class, MultiStateInstanceUtil.class})
@Configuration
@ComponentScan(basePackages = {"org.egov.healthnotification", "org.egov.common"},
        excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = {".*\\.Producer.*"}))
public class MainConfiguration {

    @Value("${app.timezone}")
    private String timeZone;

    @Value("${spring.redis.host:localhost}")
    private String redisHost;

    @PostConstruct
    public void initialize() {
        TimeZone.setDefault(TimeZone.getTimeZone(timeZone));
    }

    @Bean
    public JsonMapper objectMapper() {
        return JsonMapper.builder()
                .configureForJackson2()
                .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(tools.jackson.databind.SerializationFeature.FAIL_ON_EMPTY_BEANS)
                .defaultTimeZone(TimeZone.getTimeZone(timeZone))
                .build();
    }

    @Bean
    public JacksonJsonHttpMessageConverter jacksonConverter(JsonMapper objectMapper) {
        return new JacksonJsonHttpMessageConverter(objectMapper);
    }

    /**
     * Redis beans below are required ONLY because GenericRepository's constructor
     * demands RedisTemplate. Caching is disabled (no-op) in ScheduledNotificationRepository.
     * If GenericRepository is ever updated to make RedisTemplate optional,
     * these beans can be removed entirely.
     */
    @Bean
    public RedisConnectionFactory redisConnectionFactory() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration();
        config.setHostName(redisHost);
        return new JedisConnectionFactory(config);
    }

    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory redisConnectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(redisConnectionFactory);
        template.setKeySerializer(new StringRedisSerializer());
        template.setHashKeySerializer(new StringRedisSerializer());
        template.afterPropertiesSet();
        return template;
    }
}
