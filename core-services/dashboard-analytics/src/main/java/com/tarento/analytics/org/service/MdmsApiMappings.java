package com.tarento.analytics.org.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.tarento.analytics.ConfigurationLoader;
import com.tarento.analytics.constant.Constants;
import com.tarento.analytics.service.impl.RestService;
import org.egov.tracer.model.CustomException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.tarento.analytics.constant.Constants.MDMS_REQUESTINFO;
import static com.tarento.analytics.constant.Constants.TENANTID_PLACEHOLDER;

@Component
public class MdmsApiMappings {

    private boolean isTranslate = Boolean.FALSE;
    private final String TESTING_ID = "pb.testing";
    private final String NAME = "name";
    private final String MDMS_CITY_NAME_CONFIG_FILE_NAME = "TenantCodeNameMappings.json";

    private static Logger logger = LoggerFactory.getLogger(MdmsApiMappings.class);

    private Map<String, String> ddrTenantMapping = new HashMap<>();
    private Map<String, List<String>> ddrTenantMapping1 = new HashMap<>();
    private Map<String, String> codeValues = new HashMap<>();
    private Map<String, List<String>> ddrValueMap = new HashMap<>();

    @Autowired
	private ConfigurationLoader configurationLoader;

    @Value("${egov.mdms.host}")
    private String mdmsServiceHost;
    
    @Value("${egov.mdms.search.endpoint}")
    private String mdmsSearchEndpoint;
    

    @Autowired
    private RestService restService;

    @Autowired
    private ObjectMapper mapper;

    @Value("${egov.statelevel.tenantId}")
    private  String stateLevelTenantId ;

    public String valueOf(String code){
        return codeValues.getOrDefault(code, null);
    }

    public void setTranslate(boolean isTranslate){
        this.isTranslate = isTranslate;
    }

    /**
     * This method loads the MDMS city name mappings.
     *
     * @return
     */

    private Map<String, String> getMappings() {
        Map<String, String> ulbCityNamesMappings = new HashMap<String, String>();
        ObjectNode objectNode = configurationLoader.get(MDMS_CITY_NAME_CONFIG_FILE_NAME);
        if (objectNode == null) {
            logger.warn("{} not found in config — ulbCityNamesMappings will be empty", MDMS_CITY_NAME_CONFIG_FILE_NAME);
            return ulbCityNamesMappings;
        }
        ArrayNode objectArrayNode = (ArrayNode) objectNode.get("ulbCityNamesMappings");
        if (objectArrayNode == null) {
            logger.warn("'ulbCityNamesMappings' key missing in {} — returning empty map", MDMS_CITY_NAME_CONFIG_FILE_NAME);
            return ulbCityNamesMappings;
        }
        for (JsonNode node : objectArrayNode) {
            ulbCityNamesMappings.put(node.get("tenantCode").asString(), node.get("tenantValue").asString());
        }
        return ulbCityNamesMappings;
    }


    @PostConstruct
    public void loadMdmsService() throws Exception {

        String REQUEST_INFO_STR = MDMS_REQUESTINFO.replace(TENANTID_PLACEHOLDER,stateLevelTenantId);

        JsonNode requestInfo = mapper.readTree(REQUEST_INFO_STR);
        try {
            JsonNode response = restService.post(mdmsServiceHost + mdmsSearchEndpoint, "", requestInfo);
            ArrayNode tenants = (ArrayNode) response.findValues(Constants.MDMSKeys.TENANTS).get(0);
            Map<String, String> ulbCityNamesMappings = getMappings();
            logger.info("ulbCityNamesMappings :: "+ulbCityNamesMappings);


            for(JsonNode tenant : tenants) {
                JsonNode tenantId = tenant.findValue(Constants.MDMSKeys.CODE);
                JsonNode ddrCode = tenant.findValue(Constants.MDMSKeys.DISTRICT_CODE);
                JsonNode ddrName = tenant.findValue(Constants.MDMSKeys.DDR_NAME);

                if (ddrCode == null || ddrName == null) {
                    logger.warn("Skipping tenant {} - missing districtCode/ddrName in MDMS entry",
                            tenantId != null ? tenantId.asString() : "<no code>");
                    continue;
                }

                //JsonNode name = tenant.findValue(NAME);
                //if(!codeValues.containsKey(tenantId.asString())) codeValues.put(tenantId.asString(), name.asString());
                String cityName = ulbCityNamesMappings.get(tenantId.asString());
                if(cityName!=null){
                    if(!codeValues.containsKey(tenantId.asString())) codeValues.put(tenantId.asString(), cityName);
                }



                if(!tenantId.asString().equalsIgnoreCase(TESTING_ID)) {
                    if(!ddrTenantMapping1.containsKey(ddrName.asString())){
                        List<String> tenantList = new ArrayList<>();
                        tenantList.add(tenantId.asString());
                        ddrTenantMapping1.put(ddrName.asString(),tenantList);
                        List<String> values = new ArrayList<>();
                        //values.add(name.asString());
                        if(cityName!=null) values.add(cityName);
                        ddrValueMap.put(ddrName.asString(), values);

                    } else {
                        ddrTenantMapping1.get(ddrName.asString()).add(tenantId.asString());
                        //ddrValueMap.get(ddrName.asString()).add(name.asString());
                        if(cityName!=null) ddrValueMap.get(ddrName.asString()).add(cityName);

                    }

                    if (!ddrTenantMapping.containsKey(ddrCode.asString())){
                        ddrTenantMapping.put(ddrCode.asString(), ddrName.asString());
                    }
                }

            }
        } catch (Exception e){
            logger.error("Failed to fetch DDR's from mdms", e);
            throw new CustomException("MDMS_ERROR","Failed to fetch DDR's from mdms");
        }
        ddrValueMap.entrySet().removeIf(map -> map.getValue().size()==0);
        logger.info("ddrValueMap = "+ddrValueMap);
        logger.info("codeValues = "+codeValues);
        logger.info("ddrTenantMapping1 = "+ddrTenantMapping1);

    }

    public String getDDRNameByCode(String ddrCode){
        return ddrTenantMapping.getOrDefault(ddrCode, "");
    }

    public List<String> getTenantIds(String ddrCode){
        return ddrTenantMapping1.getOrDefault(ddrCode, new ArrayList<>());
    }

    public String getDDRName(String tenantId){

        for(Map.Entry entry : isTranslate ? ddrValueMap.entrySet() :ddrTenantMapping1.entrySet()){
            List<String> values = (List<String>) entry.getValue();
            if(values.contains(tenantId)) return entry.getKey().toString();

        }
        return null;

    }

    public Map<String, List<String>> getGroupedTenants(List<String> tenants){

        Map<String, List<String>> groupTenantIds = new HashMap<>();

        if(tenants!=null){
            for(String tenant : tenants) {

                String ddrName = getDDRName(tenant);
                if(ddrName!=null){
                    if (groupTenantIds.containsKey(ddrName)){
                        groupTenantIds.get(ddrName).add(tenant);

                    } else {
                        List<String> tenantList = new ArrayList<>();
                        tenantList.add(tenant);
                        groupTenantIds.put(ddrName,tenantList);
                    }
                }


            }
        }

        return groupTenantIds;
    }


    public Map<String, List<String>> getAll(){
        return isTranslate ? ddrValueMap : ddrTenantMapping1;
    }



}

