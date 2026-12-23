package org.egov.referralmanagement.repository;

import org.egov.common.ds.Tuple;
import org.egov.common.exception.InvalidTenantIdException;
import org.egov.common.models.household.Household;
import org.egov.common.utils.MultiStateInstanceUtil;
import org.egov.referralmanagement.repository.rowmapper.HouseholdRowMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.egov.common.utils.MultiStateInstanceUtil.SCHEMA_REPLACE_STRING;

@Repository
public class HouseholdRepository {

	@Autowired
	private NamedParameterJdbcTemplate namedParameterJdbcTemplate;
	
	@Autowired
	private HouseholdRowMapper householdRowMapper;

    @Autowired
    private MultiStateInstanceUtil multiStateInstanceUtil;
	
	 public Tuple<Long, List<Household>> findByView (String localityCode, Integer limit, Integer offset, String tenantId) throws InvalidTenantIdException {
	    	
	    	String totalCountQuery = multiStateInstanceUtil.replaceSchemaPlaceholder("select max(rank) from  " + SCHEMA_REPLACE_STRING + ".household_address_mv where localitycode=:localitycode", tenantId);
	    	String query = multiStateInstanceUtil.replaceSchemaPlaceholder("select * from " + SCHEMA_REPLACE_STRING + ".household_address_mv where localitycode=:localitycode and rank between :start and :end ", tenantId);

	        Map<String, Object> paramsMap = new HashMap<>();
	        paramsMap.put("start", offset);
	        paramsMap.put("end", offset+limit);
	        paramsMap.put("localitycode", localityCode);

	        Map<String, Object> paramsMapCount = new HashMap<>();
	        paramsMapCount.put("localitycode", localityCode);
	        Integer maxRank = namedParameterJdbcTemplate.queryForObject(totalCountQuery, paramsMapCount, Integer.class);
	        Long totalCount = maxRank == null ? 0L : Long.valueOf(maxRank);
	        return new Tuple<>(totalCount, this.namedParameterJdbcTemplate.query(query, paramsMap, householdRowMapper));
	    }

    /**
     * Households of a locality where the household or any record of its family changed since a time.
     * The order is stable, so the caller can read page by page.
     */
    public Tuple<Long, List<Household>> findWithChangedFamily(String tenantId, String projectId, String localityCode, Long changedSince,
                                                              boolean includeDeleted, Integer limit, Integer offset) throws InvalidTenantIdException {
        String from = " FROM {schema}.household h JOIN {schema}.address a ON h.addressid = a.id"
                + " WHERE a.localitycode = :localityCode AND h.tenantid = :tenantId"
                + (includeDeleted ? "" : " AND h.isdeleted = false")
                + " AND (h.lastmodifiedtime >= :since"
                + " OR EXISTS (SELECT 1 FROM {schema}.household_member m"
                + "   LEFT JOIN {schema}.individual i ON i.clientreferenceid = m.individualclientreferenceid"
                + "   WHERE m.householdclientreferenceid = h.clientreferenceid"
                + "   AND (m.lastmodifiedtime >= :since OR i.lastmodifiedtime >= :since))"
                + " OR EXISTS (SELECT 1 FROM {schema}.project_beneficiary b"
                + "   WHERE b.projectid = :projectId"
                // A beneficiary is a household or a person of the household, as the project type tells.
                + "   AND b.beneficiaryclientreferenceid IN (SELECT h.clientreferenceid UNION ALL"
                + "     SELECT m.individualclientreferenceid FROM {schema}.household_member m WHERE m.householdclientreferenceid = h.clientreferenceid)"
                + "   AND (b.lastmodifiedtime >= :since"
                + "     OR EXISTS (SELECT 1 FROM {schema}.project_task t WHERE t.projectbeneficiaryclientreferenceid = b.clientreferenceid"
                + "       AND (t.lastmodifiedtime >= :since OR EXISTS (SELECT 1 FROM {schema}.side_effect s"
                + "         WHERE s.taskclientreferenceid = t.clientreferenceid AND s.lastmodifiedtime >= :since)))"
                + "     OR EXISTS (SELECT 1 FROM {schema}.referral r WHERE r.projectbeneficiaryclientreferenceid = b.clientreferenceid"
                + "       AND r.lastmodifiedtime >= :since))))";
        from = multiStateInstanceUtil.replaceSchemaPlaceholder(from.replace("{schema}", SCHEMA_REPLACE_STRING), tenantId);

        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        params.put("projectId", projectId);
        params.put("localityCode", localityCode);
        params.put("since", changedSince);
        params.put("limit", limit);
        params.put("offset", offset);

        Long totalCount = namedParameterJdbcTemplate.queryForObject("SELECT count(*)" + from, params, Long.class);
        List<Household> households = namedParameterJdbcTemplate.query("SELECT h.*, a.*, h.id AS id, h.tenantid AS tenantid,"
                + " h.clientreferenceid AS clientreferenceid, a.id AS aid, a.tenantid AS atenantid, a.clientreferenceid AS aclientreferenceid"
                + from + " ORDER BY h.createdtime, h.id LIMIT :limit OFFSET :offset", params, householdRowMapper);
        return new Tuple<>(totalCount, households);
    }
}
