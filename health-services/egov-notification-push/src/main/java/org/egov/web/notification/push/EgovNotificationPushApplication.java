package org.egov.web.notification.push;

import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.egov.common.utils.MultiStateInstanceUtil;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.annotation.EnableKafka;

@SpringBootApplication
@Import({Boot4TracerConfiguration.class, MultiStateInstanceUtil.class})
@EnableKafka
public class EgovNotificationPushApplication {

    public static void main(String[] args) {
        SpringApplication.run(EgovNotificationPushApplication.class, args);
    }

    @Primary
    @Bean
    public JsonMapper objectMapper() {
        return JsonMapper.builder()
                .configureForJackson2()
                .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_PROPERTIES, true)
                .build();
    }

}
