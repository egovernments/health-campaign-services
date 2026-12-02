package org.egov.pgr;

import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.egov.common.utils.MultiStateInstanceUtil;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;

import java.util.TimeZone;

@SpringBootApplication
@ComponentScan(basePackages = { "org.egov.pgr", "org.egov.pgr.web.controllers" , "org.egov.pgr.config"})
@Import({ Boot4TracerConfiguration.class, MultiStateInstanceUtil.class })
public class PGRApp {

        @Value("${app.timezone}")
        private String timeZone;

        @Bean
        public JsonMapper objectMapper(){
            return JsonMapper.builder().configureForJackson2()
                .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
                .configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_PROPERTIES, true)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .defaultTimeZone(TimeZone.getTimeZone(timeZone))
                .build();
        }

        public static void main(String[] args) throws Exception {
            SpringApplication.run(PGRApp.class, args);
        }


    }
