package ch.sbb.polarion.extension.excel_importer.settings;

import ch.sbb.polarion.extension.excel_importer.service.parser.IParserSettings;
import ch.sbb.polarion.extension.generic.settings.SettingsModel;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString
@EqualsAndHashCode(callSuper = false)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ExcelSheetMappingSettingsModel extends SettingsModel implements IParserSettings {
    public static final String SHEET_NAME = "SHEET_NAME";
    public static final String START_FROM_ROW = "START_FROM_ROW";
    public static final String END_AT_ROW = "END_AT_ROW";
    public static final String OVERWRITE_WITH_EMPTY = "OVERWRITE_WITH_EMPTY";
    public static final String UNLINK_EXISTING = "UNLINK_EXISTING";
    public static final String IGNORE_UNKNOWN = "IGNORE_UNKNOWN";
    public static final String DISABLE_ENUM_DEPENDENCIES_VALIDATION = "DISABLE_ENUM_DEPENDENCIES_VALIDATION";
    public static final String SKIP_WORKFLOW_ON_STATUS_CHANGE = "SKIP_WORKFLOW_ON_STATUS_CHANGE";

    public static final String COLUMNS_MAPPING = "COLUMNS_MAPPING";
    public static final String ENUMS_MAPPING = "ENUMS_MAPPING";
    public static final String STEPS_MAPPING = "STEPS_MAPPING";
    public static final String DEFAULT_WI_TYPE = "DEFAULT_WI_TYPE";
    public static final String LINK_COLUMN = "LINK_COLUMN";
    public static final String LINK_COLUMN_UNIQUE = "LINK_COLUMN_UNIQUE";
    public static final String FILTER_QUERY = "FILTER_QUERY";
    public static final String SKIP_WORKITEMS_CREATION = "SKIP_WORKITEMS_CREATION";

    /**
     * Prefix for columns mapping keys which are used as fillers for test steps items.
     * The part after the prefix is considered as a name of the step field to fill:
     * e.g. "testSteps|stageStandTestSteps" means that the column is filler for "stageStandTestSteps" but even in this
     * case it's basically not needed because no business logic relays on this. The only reason for
     * filling this value is that 1) we must have unique keys in columns mapping and 2) we want to maintain items order.
     */
    public static final String TEST_STEPS_COLUMN_FILLER_PREFIX = "testSteps|";

    /**
     * Separates the field IDs of a column which fills several fields, e.g. {@code "A": "status;customStatus"}.
     * Polarion rejects {@code ;} in a custom field ID, but not {@code ,}: a comma can be part of an ID.
     */
    public static final String FIELD_IDS_SEPARATOR = ";";

    private String sheetName;
    private int startFromRow;
    private Integer endAtRow;
    private boolean overwriteWithEmpty;
    private boolean unlinkExisting;
    private boolean ignoreUnknown;
    private boolean disableEnumDependenciesValidation;
    private boolean skipWorkflowOnStatusChange;
    private Map<String, String> columnsMapping;
    private Map<String, Map<String, String>> enumsMapping;
    private Map<String, Map<String, String>> stepsMapping;
    private String defaultWorkItemType;
    private String linkColumn;
    private boolean linkColumnUnique;
    private String filterQuery;
    private boolean skipWorkItemsCreation;

    @Override
    protected String serializeModelData() {
        return serializeEntry(SHEET_NAME, sheetName) +
                serializeEntry(START_FROM_ROW, startFromRow) +
                serializeEntry(END_AT_ROW, endAtRow) +
                serializeEntry(OVERWRITE_WITH_EMPTY, overwriteWithEmpty) +
                serializeEntry(UNLINK_EXISTING, unlinkExisting) +
                serializeEntry(IGNORE_UNKNOWN, ignoreUnknown) +
                serializeEntry(DISABLE_ENUM_DEPENDENCIES_VALIDATION, disableEnumDependenciesValidation) +
                serializeEntry(SKIP_WORKFLOW_ON_STATUS_CHANGE, skipWorkflowOnStatusChange) +
                serializeEntry(COLUMNS_MAPPING, columnsMapping) +
                serializeEntry(ENUMS_MAPPING, enumsMapping) +
                serializeEntry(STEPS_MAPPING, stepsMapping) +
                serializeEntry(DEFAULT_WI_TYPE, defaultWorkItemType) +
                serializeEntry(LINK_COLUMN, linkColumn) +
                serializeEntry(LINK_COLUMN_UNIQUE, linkColumnUnique) +
                serializeEntry(FILTER_QUERY, filterQuery) +
                serializeEntry(SKIP_WORKITEMS_CREATION, skipWorkItemsCreation);
    }

    @Override
    @SuppressWarnings("unchecked")
    protected void deserializeModelData(String serializedString) {
        sheetName = deserializeEntry(SHEET_NAME, serializedString);
        Integer startFromRowValue = deserializeEntry(START_FROM_ROW, serializedString, Integer.class);
        startFromRow = startFromRowValue == null ? 1 : startFromRowValue;
        endAtRow = deserializeEntry(END_AT_ROW, serializedString, Integer.class);
        overwriteWithEmpty = !Objects.equals(Boolean.FALSE.toString(), deserializeEntry(OVERWRITE_WITH_EMPTY, serializedString));
        unlinkExisting = Objects.equals(Boolean.TRUE.toString(), deserializeEntry(UNLINK_EXISTING, serializedString));
        ignoreUnknown = Objects.equals(Boolean.TRUE.toString(), deserializeEntry(IGNORE_UNKNOWN, serializedString));
        disableEnumDependenciesValidation = Objects.equals(Boolean.TRUE.toString(), deserializeEntry(DISABLE_ENUM_DEPENDENCIES_VALIDATION, serializedString));
        skipWorkflowOnStatusChange = Objects.equals(Boolean.TRUE.toString(), deserializeEntry(SKIP_WORKFLOW_ON_STATUS_CHANGE, serializedString));
        columnsMapping = deserializeEntry(COLUMNS_MAPPING, serializedString, Map.class);
        enumsMapping = deserializeEntry(ENUMS_MAPPING, serializedString, Map.class);
        stepsMapping = Objects.requireNonNullElse(deserializeEntry(STEPS_MAPPING, serializedString, Map.class), Map.of());
        defaultWorkItemType = deserializeEntry(DEFAULT_WI_TYPE, serializedString);
        linkColumn = deserializeEntry(LINK_COLUMN, serializedString);
        linkColumnUnique = Objects.equals(Boolean.TRUE.toString(), deserializeEntry(LINK_COLUMN_UNIQUE, serializedString));
        filterQuery = deserializeEntry(FILTER_QUERY, serializedString);
        skipWorkItemsCreation = Objects.equals(Boolean.TRUE.toString(), deserializeEntry(SKIP_WORKITEMS_CREATION, serializedString));
    }

    /**
     * @return the IDs of the fields which the column fills, in their order in the mapping. Empty if the column is not mapped
     */
    @NotNull
    public List<String> getMappedFieldIds(String column) {
        Map<String, String> mapping = getColumnsMapping();
        return mapping == null ? List.of() : splitFieldIds(mapping.get(column));
    }

    @JsonIgnore
    @NotNull
    public Set<String> getAllMappedFieldIds() {
        Set<String> result = new LinkedHashSet<>();
        Map<String, String> mapping = getColumnsMapping();
        if (mapping != null) {
            mapping.values().forEach(fieldIds -> result.addAll(splitFieldIds(fieldIds)));
        }
        return result;
    }

    @NotNull
    private static List<String> splitFieldIds(String fieldIds) {
        return fieldIds == null ? List.of() : Arrays.stream(fieldIds.split(FIELD_IDS_SEPARATOR))
                .map(String::trim)
                .filter(fieldId -> !fieldId.isEmpty())
                .toList();
    }

    @JsonIgnore
    @Override
    public Set<String> getUsedColumnsLetters() {
        Set<String> result = new HashSet<>((columnsMapping != null) ? columnsMapping.keySet().stream()
                .filter(k -> !k.startsWith(TEST_STEPS_COLUMN_FILLER_PREFIX)).collect(Collectors.toSet()) : Set.of());
        if (stepsMapping != null) {
            stepsMapping.values().forEach(m -> result.addAll(m.values()));
        }
        return result;
    }

}
