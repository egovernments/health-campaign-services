package com.tarento.analytics.org.service;

import static com.tarento.analytics.handler.IResponseHandler.IS_CAPPED_TILL_TODAY;
import com.tarento.analytics.constant.Constants.Interval;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.tarento.analytics.dto.*;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tarento.analytics.ConfigurationLoader;
import com.tarento.analytics.constant.Constants;
import com.tarento.analytics.enums.ChartType;
import com.tarento.analytics.exception.AINException;
import com.tarento.analytics.handler.IResponseHandler;
import com.tarento.analytics.handler.InsightsHandler;
import com.tarento.analytics.handler.InsightsHandlerFactory;
import com.tarento.analytics.handler.ResponseHandlerFactory;
import com.tarento.analytics.model.InsightsConfiguration;
import com.tarento.analytics.service.QueryService;
import com.tarento.analytics.service.impl.RestService;
import com.tarento.analytics.utils.RemovedStaffFilter;
import com.tarento.analytics.utils.ResponseRecorder;
import com.tarento.analytics.utils.StockFacilityPager;


@Component
public class TarentoServiceImpl implements ClientService {

	public static final Logger logger = LoggerFactory.getLogger(TarentoServiceImpl.class);

	ObjectMapper mapper = new ObjectMapper();
	private static final ObjectMapper QUERY_MAPPER = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
	char insightPrefix = 'i';


	@Autowired
	private QueryService queryService;

	@Autowired
	private RestService restService;

	@Autowired
	private ConfigurationLoader configurationLoader;

	@Autowired
	private ResponseHandlerFactory responseHandlerFactory;

	@Autowired
	private InsightsHandlerFactory insightsHandlerFactory;

	@Autowired
	private MdmsApiMappings mdmsApiMappings;

	@Autowired
	private StockFacilityPager stockFacilityPager;

	@Autowired
	private RemovedStaffFilter removedStaffFilter;


	@Override
	// Lists and totals must show a change at once, for example an accepted return.
	@Cacheable(value="versions", key="#request.hashKey", condition="!#request.usesRecordOptions()")
	public AggregateDto getAggregatedData(AggregateRequestDto request, List<RoleDto> roles) throws AINException, IOException {
		// Read visualization Code
		String internalChartId = request.getVisualizationCode();
		ObjectNode aggrObjectNode = JsonNodeFactory.instance.objectNode();
		ObjectNode insightAggrObjectNode = JsonNodeFactory.instance.objectNode();
		ObjectNode nodes = JsonNodeFactory.instance.objectNode();
		ObjectNode insightNodes = JsonNodeFactory.instance.objectNode();
		Boolean continueWithInsight = Boolean.FALSE;

		//TODO should be remove temporary fix for national dashboard
		Map<String, Object> filters = request.getFilters();
		if( filters != null && filters.get("ulb") != null) {
			filters.put("tenantId", filters.get("ulb"));
		}


		// Load Chart API configuration to Object Node for easy retrieval later
		ObjectNode node = configurationLoader.get(Constants.ConfigurationFiles.CHART_API_CONFIG);
		ObjectNode chartNode = (ObjectNode) node.get(internalChartId);
		InsightsConfiguration insightsConfig = null;
		if(chartNode.get(Constants.JsonPaths.INSIGHT) != null) {
			insightsConfig = mapper.treeToValue(chartNode.get(Constants.JsonPaths.INSIGHT), InsightsConfiguration.class);
		}
		ChartType chartType = ChartType.fromValue(chartNode.get(Constants.JsonPaths.CHART_TYPE).asText());

		boolean isDefaultPresent = chartType.equals(ChartType.LINE) && chartNode.get(Constants.JsonPaths.INTERVAL)!=null;
		boolean isRequestContainsInterval = null == request.getRequestDate() ? false : (request.getRequestDate().getInterval()!=null && !request.getRequestDate().getInterval().isEmpty()) ;
		String interval = isRequestContainsInterval? request.getRequestDate().getInterval(): (isDefaultPresent ? chartNode.get(Constants.JsonPaths.INTERVAL).asText():"");
		if(isFilterForCurrentDayEnabled(chartNode)){
			setDateRangeFilterForCurrentDay(request);
		}


		if (isCappedTillToday(chartNode)){
			long campaignStartDateInMillis = 0L; // Default value
			if (request.getFilters().containsKey("campaignStartDate")) {
				Object campaignStartDate = request.getFilters().get("campaignStartDate");
				if (campaignStartDate != null) {
					campaignStartDateInMillis = Long.parseLong(String.valueOf(campaignStartDate));
				}
			}
			long currentDateTimeInMillis = Calendar.getInstance().getTimeInMillis();
			request.getRequestDate().setStartDate(String.valueOf(campaignStartDateInMillis));
			request.getRequestDate().setEndDate(String.valueOf(currentDateTimeInMillis));
		}

		executeConfiguredQueries(chartNode, aggrObjectNode, nodes, request, interval);
		request.setChartNode(chartNode);
		ResponseRecorder responseRecorder = new ResponseRecorder();
		request.setResponseRecorder(responseRecorder);

		IResponseHandler responseHandler = responseHandlerFactory.getInstance(chartType);
		AggregateDto aggregateDto = new AggregateDto();
		if(aggrObjectNode.fields().hasNext()){
			aggregateDto = responseHandler.translate(request, aggrObjectNode);
		}

		if(insightsConfig != null && StringUtils.isNotBlank(insightsConfig.getInsightInterval())) {
			continueWithInsight = getInsightsDate(request, insightsConfig.getInsightInterval());
			if(continueWithInsight) {
				String insightVisualizationCode = insightPrefix  + request.getVisualizationCode();
				request.setVisualizationCode(insightVisualizationCode);
				/*
						Data is fetched with updated RequestDates (updated in getInsightsDate which subtracted one interval from the dates)
				*
				* */
				executeConfiguredQueries(chartNode, insightAggrObjectNode, insightNodes, request, interval);

				request.setChartNode(chartNode);
				responseHandler = responseHandlerFactory.getInstance(chartType);
				if(insightAggrObjectNode.fields().hasNext()){
					responseHandler.translate(request, insightAggrObjectNode);
				}
				InsightsHandler insightsHandler = insightsHandlerFactory.getInstance(chartType);
				aggregateDto = insightsHandler.getInsights(aggregateDto, request.getVisualizationCode(), request.getModuleLevel(), insightsConfig,request.getResponseRecorder());
			}
		}

		return aggregateDto;
	}


	private boolean isCappedTillToday(ObjectNode chartNode) {
		return chartNode.has(IS_CAPPED_TILL_TODAY)
				&& chartNode.get(IS_CAPPED_TILL_TODAY).asBoolean();
	}

	/**
	 * Executes queries and enriches the respons in aggrObjectNode
	 * @param chartNode The Chart Config defined in ChartApiConfig.json
	 * @param aggrObjectNode Object in which response is enriched
	 * @param nodes Don't know why passed as argument should have been defined in function itself
	 * @param request The API request
	 * @param interval Interval ( eg: Month) defines in RequestDate in AggregateRequestDto noot needed as seperate argument as it can
	 *                 be fetched from  AggregateRequestDto
	 */
	private void executeConfiguredQueries(ObjectNode chartNode, ObjectNode aggrObjectNode, ObjectNode nodes, AggregateRequestDto request, String interval) {
		preHandle(request, chartNode, mdmsApiMappings);

		ArrayNode queries = (ArrayNode) chartNode.get(Constants.JsonPaths.QUERIES);
		int randIndexCount = 1;
		boolean isRawResponse = "rawResponse".equalsIgnoreCase(chartNode.get(Constants.JsonPaths.CHART_TYPE).asText());
		for(JsonNode query : queries) {
			String module = query.get(Constants.JsonPaths.MODULE).asText();
			String aggregationFilterPath = query.has("aggregationFilterPath") ? query.get("aggregationFilterPath").asText() : null;
			if(request.getModuleLevel().equals(Constants.Modules.HOME_REVENUE) ||
					request.getModuleLevel().equals(Constants.Modules.HOME_SERVICES) ||
					module.equals(Constants.Modules.COMMON) ||
					request.getModuleLevel().equals(module)) {

				String indexName = query.get(Constants.JsonPaths.INDEX_NAME).asText();
				// Use an explicit dataset key when provided so multiple datasets can come from the same index.
				String datasetKey = query.hasNonNull("key")
						? query.get("key").asText()
						: (query.hasNonNull(Constants.JsonPaths.TRANSFORM_KEY)
							? query.get(Constants.JsonPaths.TRANSFORM_KEY).asText()
							: indexName);
				String transformData = query.hasNonNull(Constants.JsonPaths.TRANSFORM_DATA)
						? query.get(Constants.JsonPaths.TRANSFORM_DATA).asText()
						: "";
				// rawDocuments queries carry full ES body (size/_source/query) in aggrQuery,
				// so use the "raw" builder to preserve that and just merge filters.
				ObjectNode objectNode = !transformData.isEmpty()
						? queryService.getChartConfigurationQueryRaw(request, query, indexName, interval)
						: queryService.getChartConfigurationQuery(request, query, indexName, interval);
				try {
					removedStaffFilter.apply(request, queries, query, interval, objectNode);
					boolean paged = stockFacilityPager.appliesTo(request, query);
					JsonNode facilityPage = paged
							? stockFacilityPager.prepare(indexName, objectNode, request.getStockSummary()) : null;
					String queryStr = QUERY_MAPPER.writeValueAsString(objectNode);
					// A refused facility lookup is reported like any other refused query: no response.
					JsonNode aggrNode = paged && facilityPage == null ? null
							: restService.search(indexName, queryStr, aggregationFilterPath);
					if (isRawResponse && request.usesRecordOptions() && RestService.isPartial(aggrNode)) {
						// Totals of a part of the data look right and are wrong, so report the query as failed.
						logger.error("Partial answer from the search store for index {}: {}", indexName, aggrNode.path("_shards"));
						aggrNode = null;
					}
					stockFacilityPager.attach(aggrNode, facilityPage);
					String responseKey = datasetKey;
					if(nodes.has(responseKey)) {
						responseKey = responseKey + "_" + randIndexCount;
						randIndexCount += 1;
					}
					nodes.set(responseKey, isRawResponse ? aggrNode : aggrNode.get(Constants.JsonPaths.AGGREGATIONS));
				} catch (JsonProcessingException e) {
					logger.error("Failed to serialize ES query: {}", e.getMessage(), e);
					throw new RuntimeException(e);
				} catch (Exception e) {
					logger.error("Encountered an Exception while Executing the Query: {}", e.getMessage(), e);
					throw new RuntimeException(e);
				}
				aggrObjectNode.set(Constants.JsonPaths.AGGREGATIONS, nodes);

			}
		}
	}

	private boolean isFilterForCurrentDayEnabled(ObjectNode chartNode) {
		return chartNode.has(Constants.JsonPaths.FILTER_FOR_CURRENT_DAY)
				&& chartNode.get(Constants.JsonPaths.FILTER_FOR_CURRENT_DAY).asBoolean();
	}

	// The function sets the date range filter for filtering data only for the current day
	// Used for avoiding hard coding date range filters in the aggregation query
	private void setDateRangeFilterForCurrentDay(AggregateRequestDto request) {
		Calendar calendar = Calendar.getInstance();
		calendar.set(Calendar.HOUR_OF_DAY, 0);
		calendar.set(Calendar.MINUTE, 0);
		calendar.set(Calendar.SECOND, 0);
		calendar.set(Calendar.MILLISECOND, 0);
		long timeInMillis = calendar.getTimeInMillis();
		RequestDate requestDate = new RequestDate();
		requestDate.setStartDate(Long.toString(timeInMillis));
		timeInMillis += (24 * 60 * 60 * 1000) - 60000;

		requestDate.setEndDate(Long.toString(timeInMillis));
		request.setRequestDate(requestDate);
	}

	/**
	 * Updates the RequestDate for insight data
	 * @param request
	 * @param insightInterval
	 * @return
	 */
	private Boolean getInsightsDate(AggregateRequestDto request, String insightInterval) {
		Long daysBetween = daysBetween(Long.parseLong(request.getRequestDate().getStartDate()),
				Long.parseLong(request.getRequestDate().getEndDate()));
		if(insightInterval.equals(Constants.Interval.day.toString()) && daysBetween > 0) {
			return Boolean.FALSE;
		}
		if(insightInterval.equals(Constants.Interval.month.toString()) && daysBetween > 32) {
			return Boolean.FALSE;
		}
		if(insightInterval.equals(Constants.Interval.week.toString()) && daysBetween > 8) {
			return Boolean.FALSE;
		}
		if(insightInterval.equals(Constants.Interval.year.toString()) && daysBetween > 366) {
			return Boolean.FALSE;
		}
		if(insightInterval.equals(Interval.dateRange.toString()) && daysBetween < 2){
			return Boolean.FALSE;
		}
		Calendar startCal = Calendar.getInstance();
		Calendar endCal = Calendar.getInstance();
		startCal.setTime(new Date(Long.parseLong(request.getRequestDate().getStartDate())));
		endCal.setTime(new Date(Long.parseLong(request.getRequestDate().getEndDate())));
		if(insightInterval.equals(Constants.Interval.day.toString())) {
			startCal.add(Calendar.DAY_OF_YEAR, -1);
			endCal.add(Calendar.DAY_OF_YEAR, -1);
		} else if(insightInterval.equals(Constants.Interval.month.toString())) {
			startCal.add(Calendar.MONTH, -1);
			endCal.add(Calendar.MONTH, -1);
		} else if(insightInterval.equals(Constants.Interval.week.toString())) {
			startCal.add(Calendar.WEEK_OF_YEAR, -1);
			endCal.add(Calendar.WEEK_OF_YEAR, -1);
		}
		else if (insightInterval.equals(Interval.dateRange.toString())) {
			endCal.set(endCal.get(Calendar.YEAR),endCal.get(Calendar.MONTH),endCal.get(Calendar.DATE),23,59,59);
			endCal.add(Calendar.DAY_OF_YEAR,-1);
		}
		else if(StringUtils.isBlank(insightInterval) || insightInterval.equals(Constants.Interval.year.toString())) {
			startCal.add(Calendar.YEAR, -1);
			endCal.add(Calendar.YEAR, -1);
		}
		request.getRequestDate().setStartDate(String.valueOf(startCal.getTimeInMillis()));
		request.getRequestDate().setEndDate(String.valueOf(endCal.getTimeInMillis()));
		return Boolean.TRUE;
	}

	public long daysBetween(Long start, Long end) {
	    return TimeUnit.MILLISECONDS.toDays(Math.abs(end - start));
	}



	@Override
	public List<DashboardHeaderDto> getHeaderData(CummulativeDataRequestDto requestDto, List<RoleDto> roles) throws AINException {
		// TODO Auto-generated method stub
		return null;
	}



}
