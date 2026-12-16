package org.egov.facility.repository;

import org.egov.common.data.query.builder.GenericQueryBuilder;
import org.egov.common.data.query.builder.QueryFieldChecker;
import org.egov.common.data.query.builder.SelectQueryBuilder;
import org.egov.common.data.query.exception.QueryBuilderException;
import org.egov.common.data.repository.GenericRepository;
import org.egov.common.exception.InvalidTenantIdException;
import org.egov.common.models.core.SearchResponse;
import org.egov.common.models.facility.Facility;
import org.egov.common.models.facility.FacilitySearch;
import org.egov.common.producer.Producer;
import org.egov.facility.repository.rowmapper.FacilityRowMapper;
import org.egov.facility.service.OutsideHouseholdTypeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.egov.common.utils.CommonUtils.constructTotalCountCTEAndReturnResult;
import static org.egov.common.utils.CommonUtils.getIdMethod;
import static org.egov.common.utils.MultiStateInstanceUtil.SCHEMA_REPLACE_STRING;

@Repository
public class FacilityRepository extends GenericRepository<Facility> {

    private final OutsideHouseholdTypeService outsideHouseholdTypeService;

    @Autowired
    public FacilityRepository(Producer producer, NamedParameterJdbcTemplate namedParameterJdbcTemplate,
                              RedisTemplate<String, Object> redisTemplate,
                              SelectQueryBuilder selectQueryBuilder, FacilityRowMapper facilityRowMapper,
                              OutsideHouseholdTypeService outsideHouseholdTypeService) {
        super(producer, namedParameterJdbcTemplate, redisTemplate, selectQueryBuilder,
                facilityRowMapper, Optional.of("facility"));
        this.outsideHouseholdTypeService = outsideHouseholdTypeService;
    }

    /**
     * Finds and retrieves a list of Facility objects based on the provided identifiers and criteria.
     *
     * @param tenantId        the tenant identifier to scope the query
     * @param ids             the list of unique identifiers for fetching the Facility objects
     * @param columnName      the column name that specifies the identifier's attribute
     * @param includeDeleted  if true, includes deleted Facility objects in the response; otherwise, filters them out
     * @return a SearchResponse object containing the list of matched Facility objects
     * @throws InvalidTenantIdException if the provided tenantId is invalid
     */
    public SearchResponse<Facility> findById(String tenantId, List<String> ids, String columnName, Boolean includeDeleted) throws InvalidTenantIdException {
        List<Facility> objFound = findInCache(tenantId, ids);
        if (!includeDeleted) {
            objFound = objFound.stream()
                    .filter(entity -> entity.getIsDeleted().equals(false))
                    .collect(Collectors.toList());
        }
        if (!objFound.isEmpty()) {
            Method idMethod = getIdMethod(objFound, columnName);
            ids.removeAll(objFound.stream()
                    .map(obj -> (String) ReflectionUtils.invokeMethod(idMethod, obj))
                    .toList());
            if (ids.isEmpty()) {
                return SearchResponse.<Facility>builder().response(objFound).build();
            }
        }

        String query = String.format("SELECT *, a.id as aid,a.tenantid as atenantid, a.clientreferenceid as aclientreferenceid FROM %s.facility f LEFT JOIN %s.address a ON f.addressid = a.id WHERE f.%s IN (:ids) AND isDeleted = false", SCHEMA_REPLACE_STRING, SCHEMA_REPLACE_STRING, columnName);
        if (null != includeDeleted && includeDeleted) {
            query = String.format("SELECT *, a.id as aid,a.tenantid as atenantid, a.clientreferenceid as aclientreferenceid FROM %s.facility f LEFT JOIN %s.address a ON f.addressid = a.id  WHERE f.%s IN (:ids)", SCHEMA_REPLACE_STRING, SCHEMA_REPLACE_STRING, columnName);
        }
        Map<String, Object> paramMap = new HashMap();
        paramMap.put("ids", ids);

        // Replacing schema placeholder with the schema name for the tenant id
        query = multiStateInstanceUtil.replaceSchemaPlaceholder(query, tenantId);
        objFound.addAll(this.namedParameterJdbcTemplate.query(query, paramMap, this.rowMapper));
        putInCache(objFound);

        /*The totalCount is being set automatically through the builder method.*/
        return SearchResponse.<Facility>builder().response(objFound).build();
    }

    /**
     * Finds facilities by clientReferenceId straight from the database, deleted ones included, without reading the
     * cache. clientReferenceId is unique in the table, so this is the record a repeated create can never replace; the
     * cache may still hold a record from such a failed attempt, and is refreshed here with the saved one.
     *
     * @param tenantId           the tenant identifier to scope the query
     * @param clientReferenceIds the clientReferenceIds to look up
     * @return the saved facilities with these clientReferenceIds
     * @throws InvalidTenantIdException if the provided tenantId is invalid
     */
    public List<Facility> findByClientReferenceIdFromDb(String tenantId, List<String> clientReferenceIds) throws InvalidTenantIdException {
        String query = String.format("SELECT *, a.id as aid,a.tenantid as atenantid, a.clientreferenceid as aclientreferenceid FROM %s.facility f LEFT JOIN %s.address a ON f.addressid = a.id WHERE f.clientReferenceId IN (:ids)", SCHEMA_REPLACE_STRING, SCHEMA_REPLACE_STRING);
        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("ids", clientReferenceIds);
        query = multiStateInstanceUtil.replaceSchemaPlaceholder(query, tenantId);
        List<Facility> objFound = this.namedParameterJdbcTemplate.query(query, paramMap, this.rowMapper);
        putInCache(objFound);
        return objFound;
    }

    /**
     * Finds the undeleted facilities, sites left out, whose name (spaces around it ignored) is one of the given names.
     *
     * @param tenantId  the tenant identifier to scope the query
     * @param names     the names to look up, already trimmed
     * @param siteTypes upper-case site types (MDMS HCM.OUTSIDE_HOUSEHOLD_TYPES); facilities with such a usage are left out
     * @return the matching facilities
     * @throws InvalidTenantIdException if the provided tenantId is invalid
     */
    public List<Facility> findUndeletedByNames(String tenantId, List<String> names, List<String> siteTypes) throws InvalidTenantIdException {
        String query = String.format("SELECT *, a.id as aid,a.tenantid as atenantid, a.clientreferenceid as aclientreferenceid FROM %s.facility f LEFT JOIN %s.address a ON f.addressid = a.id WHERE f.tenantId = :tenantId AND f.isDeleted = false AND TRIM(f.name) IN (:names)", SCHEMA_REPLACE_STRING, SCHEMA_REPLACE_STRING);
        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("tenantId", tenantId);
        paramMap.put("names", names);
        if (!CollectionUtils.isEmpty(siteTypes)) {
            query = query + " AND (f.usage IS NULL OR UPPER(f.usage) NOT IN (:siteTypes))";
            paramMap.put("siteTypes", siteTypes);
        }
        query = multiStateInstanceUtil.replaceSchemaPlaceholder(query, tenantId);
        return this.namedParameterJdbcTemplate.query(query, paramMap, this.rowMapper);
    }

    /**
     * Finds and retrieves a list of Facility objects based on the given search criteria and pagination details.
     *
     * @param searchObject    the search object containing query criteria for filtering Facility records
     * @param limit           the maximum number of records to return
     * @param offset          the starting offset for paginated results
     * @param tenantId        the tenant identifier to scope the query
     * @param lastChangedSince timestamp to filter records modified since the given time; can be null
     * @param includeDeleted  if true, includes deleted Facility objects in the response; otherwise, filters them out
     * @return a SearchResponse object containing the list of matched Facility objects and the total count of matched records
     * @throws QueryBuilderException      if query construction fails for any reason
     * @throws InvalidTenantIdException   if the provided tenantId is invalid
     */
    public SearchResponse<Facility> find(FacilitySearch searchObject, Integer limit, Integer offset, String tenantId, Long lastChangedSince, Boolean includeDeleted) throws QueryBuilderException, InvalidTenantIdException {
        return find(searchObject, limit, offset, tenantId, lastChangedSince, includeDeleted, null);
    }

    /**
     * As {@link #find(FacilitySearch, Integer, Integer, String, Long, Boolean)}; when localityCodes is not empty the
     * facility's boundary must be one of them instead of equal to the search object's boundaryCode (a search with
     * includeDescendants=true passes the boundary and every boundary below it).
     */
    public SearchResponse<Facility> find(FacilitySearch searchObject, Integer limit, Integer offset, String tenantId, Long lastChangedSince, Boolean includeDeleted, List<String> localityCodes) throws QueryBuilderException, InvalidTenantIdException {
        String query = String.format("SELECT *, a.id as aid,a.tenantid as atenantid, a.clientreferenceid as aclientreferenceid FROM %s.facility f LEFT JOIN %s.address a ON f.addressid = a.id", SCHEMA_REPLACE_STRING, SCHEMA_REPLACE_STRING);
        Map<String, Object> paramsMap = new HashMap<>();
        boolean byLocalityCodes = !CollectionUtils.isEmpty(localityCodes);
        String requestedLocalityCode = searchObject.getLocalityCode();
        List<String> whereFields;
        if (byLocalityCodes) {
            searchObject.setLocalityCode(null); // matched by the IN clause below instead
        }
        try {
            whereFields = GenericQueryBuilder.getFieldsWithCondition(searchObject, QueryFieldChecker.isNotNull, paramsMap);
        } finally {
            searchObject.setLocalityCode(requestedLocalityCode);
        }
        query = GenericQueryBuilder.generateQuery(query, whereFields).toString();
        query = query.replace("id IN (:id)", "f.id IN (:id)");
        // clientReferenceId exists on both facility and address; qualify it so it is unambiguous.
        query = query.replace("clientReferenceId IN (:clientReferenceId)", "f.clientReferenceId IN (:clientReferenceId)");

        if(CollectionUtils.isEmpty(whereFields)) {
            query = query + " where f.tenantId=:tenantId ";
        } else {
            query = query + " and f.tenantId=:tenantId ";
        }
        if (Boolean.FALSE.equals(includeDeleted)) {
            query = query + "and isDeleted=:isDeleted ";
        }

        if (lastChangedSince != null) {
            query = query + "and lastModifiedTime>=:lastModifiedTime ";
        }

        if (byLocalityCodes) {
            // One array parameter, not one per boundary: a large area (e.g. a whole country) can have more boundaries
            // than the 65,535 parameters Postgres allows in one query
            query = query + "and a.localityCode = ANY(:localityCodes) ";
            paramsMap.put("localityCodes", localityCodes.toArray(new String[0]));
        }

        // A site (a facility whose usage is an outside household type, MDMS HCM.OUTSIDE_HOUSEHOLD_TYPES) is left
        // out of a broad search, unless the caller asked for it specifically by usage, id or clientReferenceId.
        boolean callerAskedForSpecificFacility = searchObject.getUsage() != null
                || !CollectionUtils.isEmpty(searchObject.getId())
                || !CollectionUtils.isEmpty(searchObject.getClientReferenceId());
        if (!callerAskedForSpecificFacility) {
            List<String> siteTypes = outsideHouseholdTypeService.getTypes(tenantId);
            if (!siteTypes.isEmpty()) {
                query = query + "and (f.usage IS NULL OR UPPER(f.usage) NOT IN (:outsideHouseholdTypes)) ";
                paramsMap.put("outsideHouseholdTypes", siteTypes);
            }
        }

        paramsMap.put("tenantId", tenantId);
        paramsMap.put("isDeleted", includeDeleted);
        paramsMap.put("lastModifiedTime", lastChangedSince);

        // Replacing schema placeholder with the schema name for the tenant id
        query = multiStateInstanceUtil.replaceSchemaPlaceholder(query, tenantId);

        Long totalCount = constructTotalCountCTEAndReturnResult(query, paramsMap, this.namedParameterJdbcTemplate);

        // A fixed order, so that paging with LIMIT/OFFSET neither repeats nor skips facilities between pages
        query = query + " ORDER BY f.id ASC LIMIT :limit OFFSET :offset";
        paramsMap.put("limit", limit);
        paramsMap.put("offset", offset);
        List<Facility> facilities =  this.namedParameterJdbcTemplate.query(query, paramsMap, this.rowMapper);

        return SearchResponse.<Facility>builder().response(facilities).totalCount(totalCount).build();
    }
}
