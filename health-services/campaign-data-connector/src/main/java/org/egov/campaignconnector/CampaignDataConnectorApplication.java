package org.egov.campaignconnector;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class CampaignDataConnectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(CampaignDataConnectorApplication.class, args);
    }
}
