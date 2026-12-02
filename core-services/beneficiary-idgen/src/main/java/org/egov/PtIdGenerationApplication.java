package org.egov;

import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;

/**
 * Description : This is initialization class for pt-idGeneration module
 * 
 * @author Pavan Kumar Kamma
 *
 */
@SpringBootApplication
@ComponentScan(basePackages = "org.egov", excludeFilters = {
        @ComponentScan.Filter(type = FilterType.CUSTOM,
                classes = TypeExcludeFilter.class),
        @ComponentScan.Filter(type = FilterType.CUSTOM,
                classes = AutoConfigurationExcludeFilter.class),
        @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = {"org\\.egov\\.tracer\\.config\\.TracerConfiguration", "^org\\.egov\\.MdmsClientApplication$"})
})
@Import({Boot4TracerConfiguration.class})
public class PtIdGenerationApplication {
	public static void main(String[] args) {
		SpringApplication.run(PtIdGenerationApplication.class, args);
	}
}
