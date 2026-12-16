package org.egov.excelingestion.config;

public class ValidationConstants {
    
    // Column names (4 underscores to avoid collision)
    public static final String STATUS_COLUMN_NAME = "HCM_ADMIN_CONSOLE____ROW_STATUS";
    public static final String ERROR_DETAILS_COLUMN_NAME = "HCM_ADMIN_CONSOLE____ERROR_DETAILS";
    
    // Status values
    public static final String STATUS_VALID = "valid";
    public static final String STATUS_INVALID = "invalid";
    public static final String STATUS_CREATED = "created";
    public static final String STATUS_ERROR = "error";
    
    // Multi-select validation constants
    public static final String MULTI_SELECT_SEPARATOR = ",";
    public static final String HCM_VALIDATION_DUPLICATE_SELECTIONS = "HCM_VALIDATION_DUPLICATE_SELECTIONS";
    public static final String HCM_VALIDATION_REQUIRED_MULTI_SELECT = "HCM_VALIDATION_REQUIRED_MULTI_SELECT";
    
    // Error message constants
    public static final String HCM_VALIDATION_FAILED_NO_DETAILS = "HCM_VALIDATION_FAILED_NO_DETAILS";

    // Warning surfaced when the server-authoritative immutable-join reverts a user's edit to a locked cell.
    public static final String HCM_IMMUTABLE_CELL_REVERTED = "HCM_IMMUTABLE_CELL_REVERTED";
    public static final String DEFAULT_IMMUTABLE_CELL_REVERTED =
            "This column is server-managed; your edit was reverted to the generated value.";

    // Allowed values for the editable active/inactive (usage) column, and the error when a value is not one
    // of them (Excel list-validation is bypassed on paste/drag-fill, so this is enforced server-side).
    public static final String USAGE_ACTIVE = "Active";
    public static final String USAGE_INACTIVE = "Inactive";
    public static final String HCM_VALIDATION_INVALID_USAGE = "HCM_VALIDATION_INVALID_USAGE";
    public static final String DEFAULT_INVALID_USAGE =
            "Usage must be either 'Active' or 'Inactive'.";
    // Facilities List - a new Active facility may not take the name of a facility already listed (it already exists)
    public static final String HCM_FACILITY_NAME_ALREADY_IN_SHEET = "HCM_FACILITY_NAME_ALREADY_IN_SHEET";
    public static final String DEFAULT_FACILITY_NAME_ALREADY_IN_SHEET =
            "A facility with this name is already in the sheet. Mark that row Active instead of adding a new one.";

    // Facility Name and Site Name may use any character except ! @ # $ % ^ * ; < > ? | \ ~ { } [ ] " = +, the curly
    // double quotes and control characters
    public static final String HCM_VALIDATION_NAME_INVALID_CHARACTERS = "HCM_VALIDATION_NAME_INVALID_CHARACTERS";
    public static final String DEFAULT_NAME_INVALID_CHARACTERS =
            "Name cannot have ! @ # $ % ^ * ; < > ? | \\ ~ { } [ ] \" \u201C \u201D = + or a line break or tab";

    // Error when a boundary selection did not resolve to a boundary code: cascading dropdowns are bypassed
    // by Excel on paste/drag-fill, so an out-of-list boundary name leaves the code formula blank.
    public static final String HCM_BOUNDARY_INVALID_SELECTION = "HCM_BOUNDARY_INVALID_SELECTION";
    public static final String DEFAULT_BOUNDARY_INVALID_SELECTION =
            "Selected boundary is not a valid boundary from the dropdown list.";

    // Campaign boundary errors (same keys the facility processor uses)
    public static final String HCM_BOUNDARY_CODE_NOT_IN_CAMPAIGN = "HCM_BOUNDARY_CODE_NOT_IN_CAMPAIGN";
    public static final String DEFAULT_BOUNDARY_CODE_NOT_IN_CAMPAIGN = "Boundary code is not part of campaign boundaries";
    public static final String HCM_BOUNDARY_VALIDATION_FAILED = "HCM_BOUNDARY_VALIDATION_FAILED";
    public static final String DEFAULT_BOUNDARY_VALIDATION_FAILED = "Boundary validation failed due to system error";

    // Outside Household sheet - a site must sit on a boundary of the lowest or second lowest hierarchy level
    public static final String HCM_OUTSIDE_HOUSEHOLD_BOUNDARY_REQUIRED = "HCM_OUTSIDE_HOUSEHOLD_BOUNDARY_REQUIRED";
    public static final String DEFAULT_OUTSIDE_HOUSEHOLD_BOUNDARY_REQUIRED = "Boundary selection is required for a site";
    public static final String HCM_OUTSIDE_HOUSEHOLD_BOUNDARY_INVALID_LEVEL = "HCM_OUTSIDE_HOUSEHOLD_BOUNDARY_INVALID_LEVEL";
    public static final String DEFAULT_OUTSIDE_HOUSEHOLD_BOUNDARY_INVALID_LEVEL =
            "A site must be at the lowest or second lowest boundary level";
    // Outside Household sheet - the category must be one of the categories of the row's site type (site-types master)
    public static final String HCM_OUTSIDE_HOUSEHOLD_CATEGORY_NOT_FOR_TYPE = "HCM_OUTSIDE_HOUSEHOLD_CATEGORY_NOT_FOR_TYPE";
    public static final String DEFAULT_OUTSIDE_HOUSEHOLD_CATEGORY_NOT_FOR_TYPE = "This category is not allowed for the selected type";
    // Outside Household sheet - a site (same type, category, boundary and name) must appear only once in the sheet
    public static final String HCM_OUTSIDE_HOUSEHOLD_DUPLICATE_SITE = "HCM_OUTSIDE_HOUSEHOLD_DUPLICATE_SITE";
    public static final String DEFAULT_OUTSIDE_HOUSEHOLD_DUPLICATE_SITE =
            "This site is already in the sheet (same site type, category, boundary and name)";

    // Search validation constants
    public static final String INGEST_INVALID_LIMIT = "INGEST_INVALID_LIMIT";
    public static final String INGEST_INVALID_OFFSET = "INGEST_INVALID_OFFSET";
    
    // User sheet — Worker ID validation
    public static final String LOC_USER_INVALID_WORKER_ID = "HCM_USER_WORKER_ID_NOT_FOUND";
    public static final String DEFAULT_USER_INVALID_WORKER_ID = "User ID does not exist in the worker registry";

    // User sheet — Beneficiary Code whitespace validation
    public static final String LOC_BENEFICIARY_CODE_WHITESPACE = "HCM_USER_BENEFICIARY_CODE_WHITESPACE";
    public static final String DEFAULT_BENEFICIARY_CODE_WHITESPACE = "Beneficiary Code must not contain whitespace";

    // User sheet — Bank Account whitespace validation
    public static final String LOC_BANK_ACCOUNT_WHITESPACE = "HCM_USER_BANK_ACCOUNT_WHITESPACE";
    public static final String DEFAULT_BANK_ACCOUNT_WHITESPACE = "Bank Account must not contain whitespace";

    // User sheet — Bank Code whitespace validation
    public static final String LOC_BANK_CODE_WHITESPACE = "HCM_USER_BANK_CODE_WHITESPACE";
    public static final String DEFAULT_BANK_CODE_WHITESPACE = "Bank Code must not contain whitespace";

    // Attendance Register Attendee — Localization Keys
    public static final String LOC_ATTENDANCE_INVALID_DATE = "HCM_ATTENDANCE_ATTENDEE_INVALID_DATE_FORMAT";
    public static final String LOC_ATTENDANCE_DATE_OUT_OF_RANGE = "HCM_ATTENDANCE_ATTENDEE_DATE_OUT_OF_RANGE";
    public static final String LOC_ATTENDANCE_DEENROLL_WITHOUT_ENROLL = "HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_WITHOUT_ENROLLMENT";
    public static final String LOC_ATTENDANCE_DEENROLL_BEFORE_ENROLL = "HCM_ATTENDANCE_ATTENDEE_DEENROLLMENT_BEFORE_ENROLLMENT";
    public static final String LOC_ATTENDANCE_REGISTER_ID_EMPTY = "HCM_ATTENDANCE_ATTENDEE_REGISTER_ID_EMPTY";
    public static final String LOC_ATTENDANCE_REGISTER_ID_MISMATCH = "HCM_ATTENDANCE_ATTENDEE_REGISTER_ID_MISMATCH";
    public static final String LOC_ATTENDANCE_REGISTER_WRONG_CAMPAIGN = "HCM_ATTENDANCE_ATTENDEE_REGISTER_BELONGS_TO_DIFFERENT_CAMPAIGN";

    // Attendance Register — System-level duplicate validation
    public static final String LOC_ATTENDANCE_REGISTER_ID_ALREADY_EXISTS = "HCM_ATTENDANCE_REGISTER_VALIDATION_ID_ALREADY_EXISTS";
    public static final String DEFAULT_ATTENDANCE_REGISTER_ID_ALREADY_EXISTS = "Register ID already exists in the system";

    // First data row in a template (1=hidden key row, 2=visible header, 3=first data row)
    public static final int FIRST_DATA_ROW_NUMBER = 3;

    // Attendance Register / Attendee — Sheet-level "at least one row" validation
    public static final String LOC_ATTENDANCE_REGISTER_ATLEAST_ONE_REQUIRED = "HCM_ATTENDANCE_REGISTER_ATLEAST_ONE_REQUIRED";
    public static final String DEFAULT_ATTENDANCE_REGISTER_ATLEAST_ONE_REQUIRED = "At least one attendance register is required in the sheet.";
    // Marker so the workbook-wide "no attendees" error is raised once, not once per attendee sheet.
    // Accumulated in additionalDetails across sheet invocations, same as the per-sheet status keys.
    public static final String ADDITIONAL_DETAILS_ATTENDEE_EMPTY_REPORTED = "attendeeEmptyWorkbookReported";
    // Raised when the workbook names nobody at all — a different problem from people lacking a date.
    public static final String LOC_ATTENDANCE_ATTENDEE_NO_USERS = "HCM_ATTENDANCE_ATTENDEE_NO_USERS";
    public static final String DEFAULT_ATTENDANCE_ATTENDEE_NO_USERS = "No users found in the sheets. Add at least one user with an enrollment date across the worker, marker and approver sheets.";
    public static final String LOC_ATTENDANCE_ATTENDEE_ATLEAST_ONE_REQUIRED = "HCM_ATTENDANCE_ATTENDEE_ATLEAST_ONE_REQUIRED";
    public static final String DEFAULT_ATTENDANCE_ATTENDEE_ATLEAST_ONE_REQUIRED = "At least one user must have an enrollment date across the worker, marker and approver sheets.";

    // Attendance Register Attendee — Truth-table business validation Localization Keys
    public static final String LOC_ATTENDANCE_ENROLLMENT_DATE_REQUIRED = "HCM_ATTENDANCE_ENROLLMENT_DATE_REQUIRED";
    public static final String LOC_ATTENDANCE_CANNOT_CHANGE_ENROLLMENT_DATE = "HCM_ATTENDANCE_CANNOT_CHANGE_ENROLLMENT_DATE";
    public static final String LOC_ATTENDANCE_CANNOT_CHANGE_DEENROLLMENT_DATE = "HCM_ATTENDANCE_CANNOT_CHANGE_DEENROLLMENT_DATE";
    public static final String LOC_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER = "HCM_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER";

    // Attendance Register Attendee — Truth-table business validation Default Messages
    public static final String DEFAULT_ATTENDANCE_ENROLLMENT_DATE_REQUIRED = "Enrollment date is required to enroll a new attendee/staff";
    public static final String DEFAULT_ATTENDANCE_CANNOT_CHANGE_ENROLLMENT_DATE = "Cannot change enrollment date for this register";
    public static final String DEFAULT_ATTENDANCE_CANNOT_CHANGE_DEENROLLMENT_DATE = "Cannot change de-enrollment date for this register";
    public static final String DEFAULT_ATTENDANCE_ALREADY_ENROLLED_IN_ANOTHER_REGISTER = "Individual is already actively enrolled in another attendance register";

    // Attendance Register Attendee — Default Error Messages
    public static final String DEFAULT_ATTENDANCE_INVALID_DATE = "Invalid date format. Use dd-MM-yyyy or dd/MM/yyyy";
    public static final String DEFAULT_ATTENDANCE_DATE_OUT_OF_RANGE = "Date must be between register start and end dates";
    public static final String DEFAULT_ATTENDANCE_DEENROLL_WITHOUT_ENROLL = "De-enrollment date requires enrollment date";
    public static final String DEFAULT_ATTENDANCE_DEENROLL_BEFORE_ENROLL = "De-enrollment date cannot be before enrollment date";
    public static final String DEFAULT_ATTENDANCE_REGISTER_ID_EMPTY = "Register ID is required";
    public static final String DEFAULT_ATTENDANCE_REGISTER_ID_MISMATCH = "Register ID does not match expected register";
    public static final String DEFAULT_ATTENDANCE_REGISTER_WRONG_CAMPAIGN = "Register already exists in a different campaign";

    // Per-sheet status keys for additionalDetails
    public static final String ADDITIONAL_DETAILS_USER_SHEET_STATUS     = "userSheetStatus";
    public static final String ADDITIONAL_DETAILS_BOUNDARY_SHEET_STATUS = "boundarySheetStatus";
    public static final String ADDITIONAL_DETAILS_FACILITY_SHEET_STATUS = "facilitySheetStatus";
    public static final String ADDITIONAL_DETAILS_OUTSIDE_HOUSEHOLD_SHEET_STATUS     = "outsideHouseholdSheetStatus";

    // Sheet kind identifiers
    public static final String SHEET_KIND_USER     = "user";
    public static final String SHEET_KIND_BOUNDARY = "boundary";
    public static final String SHEET_KIND_FACILITY = "facility";
    public static final String SHEET_KIND_OUTSIDE_HOUSEHOLD     = "outsideHousehold";

    // Per-row JSON keys for downstream consumers (e.g. project-factory).
    // Stored on each persisted rowJson so consumers can tell invalid rows
    // apart without re-running validation.
    public static final String ROW_JSON_STATUS_KEY = "#status#";
    public static final String ROW_JSON_ERROR_DETAILS_KEY = "#errorDetails#";

    // Row-level status values written into ROW_JSON_STATUS_KEY.
    // Match project-factory's sheetDataRowStatuses values (uppercase).
    public static final String ROW_STATUS_INVALID = "INVALID";
    public static final String ROW_STATUS_VALID = "VALID";

    private ValidationConstants() {
        // Private constructor to prevent instantiation
    }
}