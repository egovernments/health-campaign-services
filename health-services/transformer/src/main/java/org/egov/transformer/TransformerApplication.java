package org.egov.transformer;

import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
@Import({ Boot4TracerConfiguration.class })
@SpringBootApplication
public class TransformerApplication {
    public static void main(String[] args) {
        SpringApplication.run(TransformerApplication.class, args);
    }
}
