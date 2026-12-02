package org.egov.processor.config;

import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import tools.jackson.databind.SerializationFeature;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Component
@Data
@Import({ Boot4TracerConfiguration.class })
@NoArgsConstructor
@AllArgsConstructor
@Setter
@Getter
public class Configuration {

    @Bean
    public JsonMapperBuilderCustomizer emptyBeanSerializationCustomizer() {
        return builder -> builder.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    }

	// MDMS
	@Value("${egov.mdms.host}")
	private String mdmsHost;

	@Value("${egov.mdms.search.endpoint}")
	private String mdmsEndPoint;

	@Value("${egov.mdms.search.v2.endpoint}")
	private String mdmsV2EndPoint;

	@Value("${egov.plan.config.host}")
	private String planConfigHost;

	@Value("${egov.plan.config.endpoint}")
	private String planConfigEndPoint;

	@Value("${egov.plan.search.endpoint}")
	private String planSearchEndPoint;

	@Value("${egov.plan.facility.search.endpoint}")
	private String planFacilitySearchEndPoint;

	// Filestore

	@Value("${egov.filestore.service.host}")
	private String fileStoreHost;

	@Value("${egov.filestore.endpoint}")
	private String fileStoreEndpoint;

	@Value("${egov.filestore.upload.endpoint}")
	private String fileStoreUploadEndpoint;

	@Value("${egov.plan.create.endpoint}")
	private String planCreateEndPoint;

	@Value("${egov.project.factory.search.endpoint}")
	private String campaignIntegrationSearchEndPoint;

	@Value("${egov.project.factory.update.endpoint}")
	private String campaignIntegrationUpdateEndPoint;

	@Value("${egov.project.factory.data.create.endpoint}")
	private String campaignIntegrationDataCreateEndPoint;

	@Value("${egov.project.factory.fetch.from.microplan.endpoint}")
	private String campaignIntegrationFetchFromMicroplanEndPoint;

	@Value("${egov.project.factory.host}")
	private String projectFactoryHostEndPoint;

	@Value("${integrate.with.admin.console}")
	private boolean isIntegrateWithAdminConsole;

	@Value("${egov.boundary.service.host}")
	private String egovBoundaryServiceHost;

	@Value("${egov.boundary.relationship.search.endpoint}")
	private String egovBoundaryRelationshipSearchEndpoint;
	
	@Value("${egov.locale.service.host}")
	private String egovLocaleServiceHost;
		
	@Value("${egov.locale.search.endpoint}")
	private String egovLocaleSearchEndpoint;

	//trigger statuses
	@Value("${plan.config.trigger.plan.estimates.status}")
	private String planConfigTriggerPlanEstimatesStatus;

	@Value("${plan.config.trigger.census.records.status}")
	private String planConfigTriggerCensusRecordsStatus;

	@Value("${plan.config.update.plan.estimates.into.output.file.status}")
	private String planConfigUpdatePlanEstimatesIntoOutputFileStatus;

	@Value("${plan.config.trigger.plan.facility.mappings.status}")
	private String planConfigTriggerPlanFacilityMappingsStatus;

	//Kafka topics for creating or updating records in dependent microservices
	@Value("${resource.microplan.create.topic}")
	private String resourceMicroplanCreateTopic;

	@Value("${resource.update.plan.config.consumer.topic}")
	private String resourceUpdatePlanConfigConsumerTopic;

	@Value("${resource.census.create.topic}")
	private String resourceCensusCreateTopic;

	//Default
	@Value("${default.offset.for.mdms.data}")
	private Integer defaultOffsetForMdms;

	@Value("${default.limit.for.mdms.data}")
	private Integer defaultLimitForMdms;

	@Value("${batch.size}")
	private Integer batchSize;

	//census additional field configs
	@Value("${census.additional.field.override.keys}")
	public List<String> censusAdditionalFieldOverrideKeys;

	@Value("${census.additional.field.prefix.append.keys}")
	public List<String> censusAdditionalPrefixAppendKeys;

	@Value("${census.additional.field.show.on.ui.false.keys}")
	public List<String> censusAdditionalFieldShowOnUIFalseKeys;

	//census host
	@Value("${egov.census.host}")
	private String censusHost;

	@Value("${egov.census.search.endpoint}")
	private String censusSearchEndPoint;

	@Value("${enable.lock.on.plan.estimation.sheet}")
	private boolean enableLockOnPlanEstimationSheet;

}
