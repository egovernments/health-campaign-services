package digit.config;

import lombok.*;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import tools.jackson.databind.SerializationFeature;

import java.util.List;
import java.util.Map;

@Component
@Data
@Import({Boot4TracerConfiguration.class})
@NoArgsConstructor
@AllArgsConstructor
@Setter
@Getter
public class Configuration {

    @Bean
    public JsonMapperBuilderCustomizer emptyBeanSerializationCustomizer() {
        return builder -> builder.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    }

    //Role Map
    @Value("#{${role.map}}")
    public Map<String, String> roleMap;

    @Value("${plan.estimation.approver.roles}")
    public List<String> planEstimationApproverRoles;

    //MDMS
    @Value("${egov.mdms.host}")
    private String mdmsHost;

    @Value("${egov.mdms.search.endpoint}")
    private String mdmsEndPoint;

    @Value("${egov.mdms.search.v2.endpoint}")
    private String mdmsV2EndPoint;

    //Project Factory
    @Value("${egov.project.factory.host}")
    private String projectFactoryHost;

    @Value("${egov.project.factory.search.endpoint}")
    private String projectFactorySearchEndPoint;

    //User Service
    @Value("${egov.user.service.host}")
    private String userServiceHost;

    @Value("${egov.user.search.endpoint}")
    private String userSearchEndPoint;

    // Boundary Service
    @Value("${egov.boundary.service.host}")
    private String boundaryServiceHost;

    @Value("${egov.boundary.relationship.search.endpoint}")
    private String boundaryRelationshipSearchEndpoint;

    @Value("${egov.boundary.hierarchy.search.endpoint}")
    private String boundaryHierarchySearchEndpoint;

    //Persister Topic
    @Value("${plan.configuration.create.topic}")
    private String planConfigCreateTopic;

    @Value("${plan.configuration.update.topic}")
    private String planConfigUpdateTopic;

    @Value("${plan.employee.assignment.create.topic}")
    private String planEmployeeAssignmentCreateTopic;

    @Value("${plan.employee.assignment.update.topic}")
    private String planEmployeeAssignmentUpdateTopic;

    @Value("${plan.create.topic}")
    private String planCreateTopic;

    @Value("${plan.update.topic}")
    private String planUpdateTopic;

    @Value("${plan.bulk.update.topic}")
    private String planBulkUpdateTopic;

    @Value("${plan.facility.create.topic}")
    private String planFacilityCreateTopic;

    @Value("${plan.facility.update.topic}")
    private String planFacilityUpdateTopic;

    @Value("${plan.default.offset}")
    private Integer defaultOffset;

    @Value("${plan.default.limit}")
    private Integer defaultLimit;

    @Value("${plan.max.limit}")
    private Integer maxLimit;

    //Census
    @Value("${egov.census.host}")
    private String censusHost;

    @Value("${egov.census.search.endpoint}")
    private String censusSearchEndPoint;

    //Facility
    @Value("${egov.facility.host}")
    private String facilityHost;

    @Value("${egov.facility.search.endpoint}")
    private String facilitySearchEndPoint;

    //Workflow
    @Value("${egov.workflow.host}")
    private String wfHost;

    @Value("${egov.workflow.transition.path}")
    private String wfTransitionPath;

    @Value("${egov.business.service.search.endpoint}")
    private String businessServiceSearchEndpoint;

    @Value("${workflow.initiate.action}")
    private List<String> wfInitiateActions;

    @Value("${workflow.intermediate.action}")
    private List<String> wfIntermediateActions;

    @Value("${workflow.send.back.actions}")
    private List<String> wfSendBackActions;

}
