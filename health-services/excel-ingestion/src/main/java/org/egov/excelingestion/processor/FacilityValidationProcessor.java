package org.egov.excelingestion.processor;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.egov.excelingestion.config.ExcelIngestionConfig;
import org.egov.excelingestion.config.ValidationConstants;
import org.egov.excelingestion.config.ProcessingConstants;
import org.egov.excelingestion.config.ErrorConstants;
import org.egov.excelingestion.service.ValidationService;
import org.egov.excelingestion.exception.CustomExceptionHandler;
import org.egov.excelingestion.web.models.*;
import org.egov.common.contract.request.RequestInfo;
import org.egov.excelingestion.util.LocalizationUtil;
import org.egov.excelingestion.util.EnrichmentUtil;
import org.egov.excelingestion.util.ExcelUtil;
import org.egov.excelingestion.service.CampaignService;
import org.egov.excelingestion.service.BoundaryService;
import org.egov.excelingestion.util.BoundaryUtil;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;

@Component
@Slf4j
public class FacilityValidationProcessor implements IWorkbookProcessor {

    /**
     * A Facility Name or Site Name may use any character except ! @ # $ % ^ * ; < > ? | \ ~ { } [ ] " = +, the curly
     * double quotes and control characters (line break, tab)
     */
    static final Pattern ALLOWED_NAME = Pattern.compile("[^!@#$%^*;<>?|\\\\~{}\\[\\]\"\u201C\u201D=+\\p{Cntrl}]+");

    private final ValidationService validationService;
    private final ExcelIngestionConfig config;
    private final EnrichmentUtil enrichmentUtil;
    private final CampaignService campaignService;
    private final BoundaryService boundaryService;
    private final BoundaryUtil boundaryUtil;
    private final ExcelUtil excelUtil;
    private final CustomExceptionHandler exceptionHandler;

    public FacilityValidationProcessor(ValidationService validationService, 
                                     ExcelIngestionConfig config,
                                     EnrichmentUtil enrichmentUtil,
                                     CampaignService campaignService,
                                     BoundaryService boundaryService,
                                     BoundaryUtil boundaryUtil,
                                     ExcelUtil excelUtil,
                                     CustomExceptionHandler exceptionHandler) {
        this.validationService = validationService;
        this.config = config;
        this.enrichmentUtil = enrichmentUtil;
        this.campaignService = campaignService;
        this.boundaryService = boundaryService;
        this.boundaryUtil = boundaryUtil;
        this.excelUtil = excelUtil;
        this.exceptionHandler = exceptionHandler;
    }

    @Override
    public Workbook processWorkbook(Workbook workbook, 
                                  String sheetName,
                                  ProcessResource resource,
                                  RequestInfo requestInfo,
                                  Map<String, String> localizationMap) {
        try {
            // Find the facility sheet
            Sheet sheet = workbook.getSheet(sheetName);
            if (sheet == null) {
                log.warn("Sheet {} not found in workbook", sheetName);
                return workbook;
            }

            log.info("Starting facility validation for sheet: {}", sheetName);

            // Convert sheet data to map list - CACHED VERSION
            List<Map<String, Object>> sheetData = excelUtil.convertSheetToMapListCached(
                    resource.getFileStoreId(), sheetName, sheet);

            List<ValidationError> errors = new ArrayList<>();

            // Validate that at least one active facility exists
            validateAtLeastOneActiveFacility(sheetData, errors, localizationMap);

            // Validate the editable active/inactive column against the allowed values (paste/drag-fill safe)
            validateUsageValues(sheetData, errors, localizationMap);

            // Validate the characters of the facility names the planner typed
            validateNameCharacters(sheetData, ProcessingConstants.FACILITY_NAME_COLUMN_KEY,
                    ProcessingConstants.FACILITY_CODE_COLUMN_KEY, errors, localizationMap);

            // A new Active facility may not take the name of a facility already listed
            validateNewFacilityNames(sheetData, errors, localizationMap);

            // Validate boundary keys for active facilities
            validateBoundaryKeys(sheetData, errors, localizationMap);

            // Validate that boundary selections resolved to a code (paste/drag-fill safe)
            validateBoundarySelections(sheetData, resource, errors, localizationMap);

            // Validate campaign boundaries
            validateCampaignBoundaries(sheetData, resource, requestInfo, errors, localizationMap);
            
            log.info("Facility validation completed with {} errors", errors.size());
            enrichmentUtil.logValidationErrors(resource.getReferenceId(), sheetName, errors);

            // Only add error columns if there are validation errors and enrich existing if present
            if (!errors.isEmpty()) {
                log.info("Found {} validation errors, adding/enriching error columns", errors.size());
                
                // Check if error columns already exist
                ValidationColumnInfo columnInfo = checkAndAddErrorColumns(sheet, localizationMap);
                
                // Process validation errors - enrich existing or add new error details
                processValidationErrors(sheet, errors, columnInfo, localizationMap);
            } else {
                log.info("No validation errors found, no error columns needed");
            }
            
            // Enrich resource additional details with error information
            enrichmentUtil.enrichErrorAndStatusInAdditionalDetails(resource, errors, ValidationConstants.SHEET_KIND_FACILITY);

            return workbook;

        } catch (Exception e) {
            log.error("Error processing facility validation sheet: {}", e.getMessage(), e);
            exceptionHandler.throwCustomException(ErrorConstants.FACILITY_VALIDATION_FAILED, 
                ErrorConstants.FACILITY_VALIDATION_FAILED_MESSAGE + ": " + e.getMessage(), e);
            return workbook; // never reached
        }
    }

    /**
     * Check if error columns exist and add them if needed
     */
    private ValidationColumnInfo checkAndAddErrorColumns(Sheet sheet, Map<String, String> localizationMap) {
        Row headerRow = sheet.getRow(0);
        if (headerRow == null) {
            return validationService.addValidationColumns(sheet, localizationMap);
        }
        
        // Check if error columns already exist
        boolean hasErrorColumn = false;
        boolean hasStatusColumn = false;
        int errorColumnIndex = -1;
        int statusColumnIndex = -1;
        
        for (Cell cell : headerRow) {
            String headerValue = ExcelUtil.getCellValueAsString(cell);
            if (ValidationConstants.ERROR_DETAILS_COLUMN_NAME.equals(headerValue)) {
                hasErrorColumn = true;
                errorColumnIndex = cell.getColumnIndex();
            } else if (ValidationConstants.STATUS_COLUMN_NAME.equals(headerValue)) {
                hasStatusColumn = true;
                statusColumnIndex = cell.getColumnIndex();
            }
        }
        
        // If both columns exist, return their positions
        if (hasErrorColumn && hasStatusColumn) {
            ValidationColumnInfo columnInfo = new ValidationColumnInfo();
            columnInfo.setErrorColumnIndex(errorColumnIndex);
            columnInfo.setStatusColumnIndex(statusColumnIndex);
            return columnInfo;
        }
        
        // If columns don't exist, add them
        return validationService.addValidationColumns(sheet, localizationMap);
    }
    
    /**
     * Process validation errors and enrich existing error data with semicolon separation
     */
    static void processValidationErrors(Sheet sheet, List<ValidationError> errors,
                                       ValidationColumnInfo columnInfo, Map<String, String> localizationMap) {
        // Create a map of row number to errors for quick lookup
        Map<Integer, List<ValidationError>> errorsByRow = new HashMap<>();
        for (ValidationError error : errors) {
            errorsByRow.computeIfAbsent(error.getRowNumber(), k -> new ArrayList<>()).add(error);
        }
        
        // Find the maximum error row number
        int maxErrorRowNumber = errors.stream()
            .mapToInt(ValidationError::getRowNumber)
            .max()
            .orElse(0);
        
        // Process each data row (skip header row) - loop up to max of actual data rows or max error row
        int maxRowToProcess = Math.max(ExcelUtil.findActualLastRowWithData(sheet), maxErrorRowNumber - 1);
        for (int i = 1; i <= maxRowToProcess; i++) {
            Row row = sheet.getRow(i);
            if (row == null) continue;
            
            int actualRowNumber = i + 1; // Convert to 1-based row number
            List<ValidationError> rowErrors = errorsByRow.get(actualRowNumber);
            
            if (rowErrors != null && !rowErrors.isEmpty()) {
                // Get existing error and status values
                Cell errorCell = row.getCell(columnInfo.getErrorColumnIndex());
                Cell statusCell = row.getCell(columnInfo.getStatusColumnIndex());
                
                String existingErrors = errorCell != null ? ExcelUtil.getCellValueAsString(errorCell) : "";
                String existingStatus = statusCell != null ? ExcelUtil.getCellValueAsString(statusCell) : "";
                
                // Build new error message
                StringBuilder errorMessages = new StringBuilder();
                if (existingErrors != null && !existingErrors.trim().isEmpty()) {
                    errorMessages.append(existingErrors);
                }
                
                String status = existingStatus != null && !existingStatus.isEmpty() ? 
                    existingStatus : ValidationConstants.STATUS_VALID;
                
                for (ValidationError error : rowErrors) {
                    if (errorMessages.length() > 0) {
                        errorMessages.append("; ");
                    }
                    errorMessages.append(error.getErrorDetails());
                    
                    // Set status to the most severe error
                    if (ValidationConstants.STATUS_ERROR.equals(error.getStatus())) {
                        status = ValidationConstants.STATUS_ERROR;
                    } else if (ValidationConstants.STATUS_INVALID.equals(error.getStatus()) && 
                              !ValidationConstants.STATUS_ERROR.equals(status)) {
                        status = ValidationConstants.STATUS_INVALID;
                    }
                }
                
                // Create cells if they don't exist
                if (errorCell == null) {
                    errorCell = row.createCell(columnInfo.getErrorColumnIndex());
                }
                if (statusCell == null) {
                    statusCell = row.createCell(columnInfo.getStatusColumnIndex());
                }
                
                // Set the enriched values
                errorCell.setCellValue(errorMessages.toString());
                statusCell.setCellValue(status);
            }
        }
    }
    
    /**
     * Rejects any facility row whose active/inactive (usage) value is not exactly one of the allowed
     * values {Active, Inactive}. Excel list-validation is bypassed on paste/drag-fill, so this server-side
     * check is the real gate against an out-of-list value in the sole editable column. Blank is left to the
     * existing "at least one active" / boundary checks. Exact match: every downstream check compares
     * "Active" case-sensitively, so accepting other casings would pass validation yet count as inactive.
     */
    private void validateUsageValues(List<Map<String, Object>> sheetData, List<ValidationError> errors,
                                     Map<String, String> localizationMap) {
        if (!config.isUsageValueValidationEnabled()) {
            return;
        }
        for (Map<String, Object> rowData : sheetData) {
            String usage = ExcelUtil.getValueAsString(rowData.get(ProcessingConstants.FACILITY_USAGE_COLUMN_KEY));
            if (usage == null || usage.trim().isEmpty()) {
                continue; // blank is handled by the active-count / boundary checks
            }
            String value = usage.trim();
            if (!value.equals(ValidationConstants.USAGE_ACTIVE)
                    && !value.equals(ValidationConstants.USAGE_INACTIVE)) {
                ValidationError error = new ValidationError();
                error.setRowNumber((Integer) rowData.get("__actualRowNumber__"));
                error.setColumnName(ProcessingConstants.FACILITY_USAGE_COLUMN_KEY);
                error.setStatus(ValidationConstants.STATUS_INVALID);
                error.setErrorDetails(LocalizationUtil.getLocalizedMessage(localizationMap,
                        ValidationConstants.HCM_VALIDATION_INVALID_USAGE,
                        ValidationConstants.DEFAULT_INVALID_USAGE));
                errors.add(error);
            }
        }
    }

    /**
     * Rejects any facility row whose boundary selection did not resolve to a boundary code. The cascading
     * boundary dropdowns are bypassed by Excel on paste/drag-fill, and an out-of-list name makes the
     * VLOOKUP boundary-code formula evaluate to blank - which the campaign-boundary check silently skips.
     * A row with any non-blank hierarchy-level value but a blank code is therefore not a selection from
     * the dropdown list. Rows with no boundary selection at all are left to the active-usage checks.
     */
    private void validateBoundarySelections(List<Map<String, Object>> sheetData, ProcessResource resource,
                                            List<ValidationError> errors, Map<String, String> localizationMap) {
        if (!config.isBoundarySelectionValidationEnabled()) {
            return;
        }
        if (resource.getHierarchyType() == null || resource.getHierarchyType().isEmpty()) {
            return;
        }
        String hierarchyPrefix = resource.getHierarchyType().toUpperCase() + "_";
        for (Map<String, Object> rowData : sheetData) {
            String boundaryCode = ExcelUtil.getValueAsString(rowData.get(ProcessingConstants.BOUNDARY_CODE_COLUMN_KEY));
            if (boundaryCode != null && !boundaryCode.trim().isEmpty()) {
                continue; // selection resolved; campaign membership is validated separately
            }
            if (hasBoundarySelection(rowData, hierarchyPrefix)) {
                ValidationError error = new ValidationError();
                error.setRowNumber((Integer) rowData.get("__actualRowNumber__"));
                error.setStatus(ValidationConstants.STATUS_INVALID);
                error.setErrorDetails(LocalizationUtil.getLocalizedMessage(localizationMap,
                        ValidationConstants.HCM_BOUNDARY_INVALID_SELECTION,
                        ValidationConstants.DEFAULT_BOUNDARY_INVALID_SELECTION));
                errors.add(error);
            }
        }
    }

    /**
     * The name of a row may not use ! @ # $ % ^ * ; < > ? | \ ~ { } [ ] " = or a control character, nor start with +. Shared by the
     * Facilities List and the Outside Household sheet. Pre-filled rows (a hidden row id, or the id of an existing
     * facility or site) are skipped: their name is locked and comes from the facility registry, so a name saved
     * before this rule must not block the upload. A blank name is left to the schema checks; the length limits stay
     * in the schema.
     */
    static void validateNameCharacters(List<Map<String, Object>> sheetData, String nameColumn, String existingIdColumn,
                                       List<ValidationError> errors, Map<String, String> localizationMap) {
        for (Map<String, Object> rowData : sheetData) {
            String name = ExcelUtil.getValueAsString(rowData.get(nameColumn));
            if (name == null || name.trim().isEmpty() || hasValue(rowData, ProcessingConstants.ROW_ID_COLUMN_NAME)
                    || hasValue(rowData, existingIdColumn) || hasAllowedNameCharacters(name)) {
                continue;
            }
            ValidationError error = new ValidationError();
            error.setRowNumber((Integer) rowData.get(ProcessingConstants.ACTUAL_ROW_NUMBER_KEY));
            error.setColumnName(nameColumn);
            error.setStatus(ValidationConstants.STATUS_INVALID);
            error.setErrorDetails(LocalizationUtil.getLocalizedMessage(localizationMap,
                    ValidationConstants.HCM_VALIDATION_NAME_INVALID_CHARACTERS,
                    ValidationConstants.DEFAULT_NAME_INVALID_CHARACTERS));
            errors.add(error);
        }
    }

    /**
     * A new Active facility (no facility code yet) may not take the name of a facility already listed in the sheet:
     * that facility is in the registry, so the facility service refuses to create a second one with its name. The
     * planner marks the listed row Active instead. When another Active row has the name, the unique-name check of
     * the schema reports it, so it is not reported twice.
     */
    static void validateNewFacilityNames(List<Map<String, Object>> sheetData, List<ValidationError> errors,
                                         Map<String, String> localizationMap) {
        Set<String> listedNames = new HashSet<>();
        Map<String, Integer> activeRowsByName = new HashMap<>();
        for (Map<String, Object> rowData : sheetData) {
            String name = trimmedFacilityName(rowData);
            if (name == null) {
                continue;
            }
            if (hasValue(rowData, ProcessingConstants.FACILITY_CODE_COLUMN_KEY)) {
                listedNames.add(name);
            }
            if (isActiveFacility(rowData)) {
                activeRowsByName.merge(name, 1, Integer::sum);
            }
        }
        for (Map<String, Object> rowData : sheetData) {
            String name = trimmedFacilityName(rowData);
            if (name == null || !isActiveFacility(rowData) || hasValue(rowData, ProcessingConstants.FACILITY_CODE_COLUMN_KEY)
                    || !listedNames.contains(name) || activeRowsByName.get(name) > 1) {
                continue;
            }
            ValidationError error = new ValidationError();
            error.setRowNumber((Integer) rowData.get("__actualRowNumber__"));
            error.setColumnName(ProcessingConstants.FACILITY_NAME_COLUMN_KEY);
            error.setStatus(ValidationConstants.STATUS_INVALID);
            error.setErrorDetails(LocalizationUtil.getLocalizedMessage(localizationMap,
                    ValidationConstants.HCM_FACILITY_NAME_ALREADY_IN_SHEET,
                    ValidationConstants.DEFAULT_FACILITY_NAME_ALREADY_IN_SHEET));
            errors.add(error);
        }
    }

    private static String trimmedFacilityName(Map<String, Object> rowData) {
        String name = ExcelUtil.getValueAsString(rowData.get(ProcessingConstants.FACILITY_NAME_COLUMN_KEY));
        return name == null || name.trim().isEmpty() ? null : name.trim();
    }

    private static boolean isActiveFacility(Map<String, Object> rowData) {
        return ValidationConstants.USAGE_ACTIVE.equals(
                ExcelUtil.getValueAsString(rowData.get(ProcessingConstants.FACILITY_USAGE_COLUMN_KEY)));
    }

    /** True when the name (spaces around it ignored) uses only the allowed characters. */
    static boolean hasAllowedNameCharacters(String name) {
        return ALLOWED_NAME.matcher(name.trim()).matches();
    }

    private static boolean hasValue(Map<String, Object> rowData, String column) {
        String value = ExcelUtil.getValueAsString(rowData.get(column));
        return value != null && !value.trim().isEmpty();
    }

    /** True when any visible hierarchy-level column of the row has a value. */
    static boolean hasBoundarySelection(Map<String, Object> rowData, String hierarchyPrefix) {
        for (Map.Entry<String, Object> entry : rowData.entrySet()) {
            String key = entry.getKey();
            if (!key.toUpperCase().startsWith(hierarchyPrefix)
                    || key.endsWith(ProcessingConstants.HELPER_COLUMN_SUFFIX)) {
                continue;
            }
            String value = ExcelUtil.getValueAsString(entry.getValue());
            if (value != null && !value.trim().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Validate boundary keys for active facilities
     */
    private void validateBoundaryKeys(List<Map<String, Object>> sheetData, List<ValidationError> errors,
                                    Map<String, String> localizationMap) {
        log.info("Validating boundary keys for {} records", sheetData.size());
        
        for (Map<String, Object> rowData : sheetData) {
            String usage = ExcelUtil.getValueAsString(rowData.get("HCM_ADMIN_CONSOLE_FACILITY_USAGE"));
            String boundaryCode = ExcelUtil.getValueAsString(rowData.get("HCM_ADMIN_CONSOLE_BOUNDARY_CODE"));
            Integer rowNumber = (Integer) rowData.get("__actualRowNumber__");
            
            // Only validate boundary key if usage is "active" 
            if ("Active".equals(usage)) {
                if (boundaryCode == null || boundaryCode.trim().isEmpty()) {
                    ValidationError error = new ValidationError();
                    error.setRowNumber(rowNumber);
                    error.setErrorDetails(LocalizationUtil.getLocalizedMessage(localizationMap, 
                        "HCM_FACILITY_BOUNDARY_CODE_REQUIRED_FOR_ACTIVE_USAGE", 
                        "Boundary selection is required if usage is active"));
                    error.setStatus(ValidationConstants.STATUS_INVALID);
                    errors.add(error);
                }
            }
        }
        
        log.info("Boundary key validation completed");
    }
    
    /**
     * Validate that boundary codes exist within campaign boundaries
     */
    private void validateCampaignBoundaries(List<Map<String, Object>> sheetData, ProcessResource resource,
                                          RequestInfo requestInfo, List<ValidationError> errors,
                                          Map<String, String> localizationMap) {
        log.info("Validating campaign boundaries for {} records", sheetData.size());
        
        try {
            // Get campaign boundaries from campaign service
            List<CampaignSearchResponse.BoundaryDetail> campaignBoundaries = 
                campaignService.getBoundariesFromCampaign(resource.getReferenceId(), resource.getTenantId(), requestInfo);
            
            if (campaignBoundaries == null || campaignBoundaries.isEmpty()) {
                log.warn("No campaign boundaries found for campaign: {}", resource.getReferenceId());
                return;
            }
            
            // Get enriched boundary codes using BoundaryUtil with caching
            Set<String> validBoundaryCodes = boundaryUtil.getEnrichedBoundaryCodesFromCampaign(
                resource.getId(), resource.getReferenceId(), resource.getTenantId(), resource.getHierarchyType(), requestInfo);
            
            log.info("Found {} valid boundary codes from campaign boundaries", validBoundaryCodes.size());
            
            // Validate each row's boundary code
            for (Map<String, Object> rowData : sheetData) {
                String boundaryCode = ExcelUtil.getValueAsString(rowData.get("HCM_ADMIN_CONSOLE_BOUNDARY_CODE"));
                Integer rowNumber = (Integer) rowData.get("__actualRowNumber__");
                
                // Skip validation if boundary code is null or empty
                if (boundaryCode == null || boundaryCode.trim().isEmpty()) {
                    continue;
                }
                
                // Check if boundary code exists in valid campaign boundaries
                if (!validBoundaryCodes.contains(boundaryCode.trim())) {
                    ValidationError error = new ValidationError();
                    error.setRowNumber(rowNumber);
                    error.setErrorDetails(LocalizationUtil.getLocalizedMessage(localizationMap, 
                        "HCM_BOUNDARY_CODE_NOT_IN_CAMPAIGN", 
                        "Boundary code is not part of campaign boundaries"));
                    error.setStatus(ValidationConstants.STATUS_INVALID);
                    errors.add(error);
                }
            }
            
            log.info("Campaign boundary validation completed");
            
        } catch (Exception e) {
            log.error("Error during campaign boundary validation: {}", e.getMessage(), e);
            // Add a general error for all rows if boundary validation fails
            for (Map<String, Object> rowData : sheetData) {
                Integer rowNumber = (Integer) rowData.get("__actualRowNumber__");
                ValidationError error = new ValidationError();
                error.setRowNumber(rowNumber);
                error.setErrorDetails(LocalizationUtil.getLocalizedMessage(localizationMap, 
                    "HCM_BOUNDARY_VALIDATION_FAILED", 
                    "Boundary validation failed due to system error"));
                error.setStatus(ValidationConstants.STATUS_ERROR);
                errors.add(error);
            }
        }
    }

    /**
     * Validate that at least one active facility exists in the sheet
     */
    private void validateAtLeastOneActiveFacility(List<Map<String, Object>> sheetData, 
                                                List<ValidationError> errors, 
                                                Map<String, String> localizationMap) {
        try {
            // Count active facilities
            long activeFacilityCount = sheetData.stream()
                .filter(rowData -> {
                    String usage = ExcelUtil.getValueAsString(rowData.get("HCM_ADMIN_CONSOLE_FACILITY_USAGE"));
                    return "Active".equals(usage);
                })
                .count();
            
            if (activeFacilityCount == 0) {
                String errorMessage = localizationMap.getOrDefault(
                    "HCM_FACILITY_ATLEAST_ONE_ACTIVE_REQUIRED", 
                    "At least one active facility is required in the sheet.");
                
                ValidationError error = new ValidationError();
                error.setRowNumber(3); // First data row after headers (1-indexed: 1=hidden, 2=visible header, 3=first data)
                error.setColumnName("HCM_ADMIN_CONSOLE_FACILITY_USAGE");
                error.setStatus(ValidationConstants.STATUS_INVALID);
                error.setErrorDetails(errorMessage);
                errors.add(error);
                
                log.info("No active facilities found in sheet, added validation error");
            } else {
                log.info("Found {} active facilities in sheet", activeFacilityCount);
            }
            
        } catch (Exception e) {
            log.error("Error validating active facility count: {}", e.getMessage(), e);
            // Don't add errors for technical failures - just log and continue
        }
    }
}