package ch.sbb.polarion.extension.excel_importer.service;

import ch.sbb.polarion.extension.excel_importer.service.parser.impl.XlsxParser;
import ch.sbb.polarion.extension.excel_importer.settings.ExcelSheetMappingSettings;
import ch.sbb.polarion.extension.excel_importer.settings.ExcelSheetMappingSettingsModel;
import ch.sbb.polarion.extension.excel_importer.utils.LinkInfo;
import ch.sbb.polarion.extension.excel_importer.utils.ParseXlsRunnable;
import ch.sbb.polarion.extension.generic.fields.FieldType;
import ch.sbb.polarion.extension.generic.fields.model.FieldMetadata;
import ch.sbb.polarion.extension.generic.fields.model.Option;
import ch.sbb.polarion.extension.generic.settings.SettingId;
import ch.sbb.polarion.extension.generic.util.BundleJarsPrioritizingRunnable;
import ch.sbb.polarion.extension.generic.util.OptionsMappingUtils;
import com.polarion.alm.projects.model.IUniqueObject;
import com.polarion.alm.shared.api.transaction.TransactionalExecutor;
import com.polarion.alm.tracker.model.IHyperlinkStruct;
import com.polarion.alm.tracker.model.IExternallyLinkedWorkItemStruct;
import com.polarion.platform.persistence.IEnumOption;
import com.polarion.alm.tracker.model.ILinkRoleOpt;
import com.polarion.alm.tracker.model.ILinkedWorkItemStruct;
import com.polarion.alm.tracker.model.ITestStep;
import com.polarion.alm.tracker.model.ITestSteps;
import com.polarion.alm.tracker.model.ITrackerProject;
import com.polarion.alm.tracker.model.ITypeOpt;
import com.polarion.alm.tracker.model.IWorkItem;
import com.polarion.core.util.StringUtils;
import com.polarion.core.util.types.Text;
import com.polarion.core.util.xml.HTMLHelper;
import com.polarion.platform.persistence.model.IStructure;
import com.polarion.subterra.base.data.model.IType;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static ch.sbb.polarion.extension.excel_importer.utils.ParseXlsRunnable.*;

public class ImportService {

    private final PolarionServiceExt polarionServiceExt;

    public ImportService() {
        polarionServiceExt = new PolarionServiceExt();
    }

    public ImportService(PolarionServiceExt polarionServiceExt) {
        this.polarionServiceExt = polarionServiceExt;
    }

    public ImportResult processFile(String projectId, String mappingName, byte[] fileContent) {
        return processFile(projectId, mappingName, fileContent, () -> false);
    }

    /**
     * Imports the rows of the file, as one write transaction: either all rows are imported, or none.
     *
     * @param abortRequested checked before the write transaction and before each row. Once it answers {@code true},
     *                       the import throws out of the transaction, which is rolled back, so nothing is imported
     */
    @SuppressWarnings("unchecked")
    public ImportResult processFile(String projectId, String mappingName, byte[] fileContent, @NotNull BooleanSupplier abortRequested) {
        ITrackerProject trackerProject = polarionServiceExt.findProject(projectId);
        ExcelSheetMappingSettingsModel settings = new ExcelSheetMappingSettings().load(projectId, SettingId.fromName(mappingName));
        ITypeOpt workItemType = settings.isSkipWorkItemsCreation() ? null : polarionServiceExt.findWorkItemTypeInProject(trackerProject, settings.getDefaultWorkItemType());
        ImportContext context = new ImportContext(trackerProject, workItemType, settings);

        List<Map<String, Object>> xlsxData = (List<Map<String, Object>>) BundleJarsPrioritizingRunnable.executeCached(
                ParseXlsRunnable.class, Map.of(
                        PARAM_FILE_CONTENT, fileContent,
                        PARAM_SETTINGS, settings
                ), true).get(PARAM_RESULT);
        context.log("Xlsx file parsed successfully, found %d rows".formatted(xlsxData.size()));
        String identifierFieldId = getLinkColumnFieldId(settings);
        if (settings.isLinkColumnUnique()) {
            validateLinkColumnUnique(xlsxData, settings.getLinkColumn());
        }
        if (context.filterQuery != null) {
            polarionServiceExt.validateWorkItemQuery(projectId, context.filterQuery);
            context.log("Filter query is set, only existing work items matching '%s' are updated".formatted(context.filterQuery));
        }
        if (settings.isSkipWorkItemsCreation()) {
            context.log("'Skip new workitems creation' is enabled, no new work items are created");
        }

        stopIfAbortRequested(abortRequested);
        TransactionalExecutor.executeInWriteTransaction(transaction -> processData(xlsxData, context, identifierFieldId, abortRequested));
        context.log("Transaction completed");
        return context.toResult();
    }

    @SuppressWarnings("java:S3776") // ignore cognitive complexity complaint
    private Void processData(@NotNull List<Map<String, Object>> xlsxData, ImportContext context, String identifierFieldId, @NotNull BooleanSupplier abortRequested) {
        List<List<Map<String, Object>>> xlsxDataChunked = ListUtils.partition(xlsxData.stream().toList(), 100);
        for (List<Map<String, Object>> chunk : xlsxDataChunked) {
            stopIfAbortRequested(abortRequested);
            Set<String> workItemIds = chunk.stream()
                    .map(dataRow -> getIdentifierValue(dataRow, context.settings.getLinkColumn(), identifierFieldId))
                    .collect(Collectors.toSet());
            if (workItemIds.isEmpty()) {
                throw new IllegalArgumentException(String.format("File must contain data in the '%s' column as it will be used for linking with the WorkItem.", context.settings.getLinkColumn()));
            }

            List<IWorkItem> foundWorkItems = polarionServiceExt.findWorkItemsById(context.project.getId(), identifierFieldId, workItemIds);
            // Queried apart from the unfiltered lookup: a work item outside the filter must be skipped, not treated as missing and created again.
            Set<String> filteredWorkItemIds = context.filterQuery == null ? Set.of() : polarionServiceExt.findWorkItemsById(context.project.getId(), identifierFieldId, workItemIds, context.filterQuery)
                    .stream().map(IWorkItem::getId).collect(Collectors.toSet());
            for (Map<String, Object> columnMappingRecord : chunk) {
                stopIfAbortRequested(abortRequested);
                Object idValue = columnMappingRecord.get(context.settings.getLinkColumn());
                String idString = String.valueOf(idValue);
                String rowLabel = isEmpty(idValue) ? "row %s".formatted(columnMappingRecord.get(XlsxParser.ROW_NUMBER_KEY)) : idString;
                List<String> logEntries = new ArrayList<>();
                List<IWorkItem> workItems = isEmpty(idValue) ? List.of() : foundWorkItems.stream().filter(findWorkItemByFieldValue(identifierFieldId, idValue)).toList();
                if (workItems.isEmpty()) { //WorkItem not found - create a new one
                    if (IUniqueObject.KEY_ID.equals(identifierFieldId) && !isEmpty(idValue)) {
                        context.skippedIds.add(idString);
                        logEntries.add("no work item found by ID '%s'. Since the 'id' is used as the 'Link Column', new work item creation is impossible".formatted(idString));
                    } else if (context.settings.isSkipWorkItemsCreation()) {
                        context.skippedIds.add(rowLabel);
                        logEntries.add("no work item found, new work item was not created because 'Skip new workitems creation' is enabled");
                    } else {
                        IWorkItem createdWorkItem = polarionServiceExt.createWorkItem(context.project, context.workItemType);
                        fillWorkItemFields(createdWorkItem, columnMappingRecord, context, identifierFieldId);
                        String dependencyError = validateEnumDependencies(createdWorkItem, context);
                        if (dependencyError != null) {
                            context.skippedIds.add(rowLabel);
                            logEntries.add("new work item was not created: %s".formatted(dependencyError));
                        } else {
                            createdWorkItem.save();
                            logEntries.add("new work item '%s' is being created".formatted(createdWorkItem.getId()));
                            context.createdIds.add(createdWorkItem.getId());
                        }
                    }
                } else {
                    if (workItems.size() > 1) {
                        context.log("ATTENTION! Found multiple work items for '%s' with value '%s'. Will update all of them.".formatted(idString, idValue));
                    }
                    for (IWorkItem workItem : workItems) {
                        if (context.filterQuery != null && !filteredWorkItemIds.contains(workItem.getId())) {
                            logEntries.add("'%s' does not match the filter query, skipped".formatted(workItem.getId()));
                            context.skippedIds.add(workItem.getId());
                            continue;
                        }
                        fillWorkItemFields(workItem, columnMappingRecord, context, identifierFieldId);
                        if (!workItem.isModified()) {
                            logEntries.add("no changes were made to '%s'".formatted(workItem.getId()));
                            context.unchangedIds.add(workItem.getId());
                            workItem.save();
                        } else {
                            String errorMessage = validateResultingObjectAndRunWorkflow(workItem, context);
                            if (errorMessage != null) {
                                workItem.forget();
                                logEntries.add("the data was not updated for '%s': %s".formatted(workItem.getId(), errorMessage));
                                context.skippedIds.add(workItem.getId());
                            } else {
                                logEntries.add("the data was updated for '%s'".formatted(workItem.getId()));
                                context.updatedIds.add(workItem.getId());
                                workItem.save();
                            }
                        }
                    }
                }
                context.log(rowLabel + ": " + String.join(", ", logEntries));
            }
        }
        context.log("Work items processing completed");
        return null;
    }

    /**
     * The field of the link column finds the work item of a row, so the link column cannot fill several fields.
     */
    @VisibleForTesting
    static String getLinkColumnFieldId(@NotNull ExcelSheetMappingSettingsModel settings) {
        List<String> fieldIds = settings.getMappedFieldIds(settings.getLinkColumn());
        if (fieldIds.size() > 1) {
            throw new IllegalArgumentException("Link column '%s' must be mapped to one field, but it is mapped to: %s".formatted(settings.getLinkColumn(), String.join(", ", fieldIds)));
        }
        return fieldIds.isEmpty() ? null : fieldIds.getFirst();
    }

    /**
     * Rejects the file when a non-empty value repeats in the link column. Runs before the write transaction, so nothing is imported.
     */
    @VisibleForTesting
    void validateLinkColumnUnique(@NotNull List<Map<String, Object>> xlsxData, String linkColumn) {
        Map<String, List<Object>> rowsByValue = new LinkedHashMap<>();
        for (Map<String, Object> dataRow : xlsxData) {
            Object value = dataRow.get(linkColumn);
            if (!isEmpty(value)) {
                rowsByValue.computeIfAbsent(String.valueOf(value), k -> new ArrayList<>()).add(dataRow.get(XlsxParser.ROW_NUMBER_KEY));
            }
        }
        String duplicates = rowsByValue.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> "'%s' (rows %s)".formatted(entry.getKey(), entry.getValue().stream().map(String::valueOf).collect(Collectors.joining(", "))))
                .collect(Collectors.joining(", "));
        if (!duplicates.isEmpty()) {
            throw new IllegalArgumentException("Link column '%s' must contain unique values, nothing was imported. Duplicates: %s".formatted(linkColumn, duplicates));
        }
    }

    private String validateResultingObjectAndRunWorkflow(IWorkItem workItem, ImportContext context) {
        return ObjectUtils.getFirstNonNull(
                () -> validateEnumDependencies(workItem, context),
                () -> context.settings.isSkipWorkflowOnStatusChange() ? null : polarionServiceExt.runWorkflowIfNeeded(workItem)
        );
    }

    private String validateEnumDependencies(IWorkItem workItem, ImportContext context) {
        return context.settings.isDisableEnumDependenciesValidation() ? null : polarionServiceExt.validateEnumDependencies(workItem, context.settings.getAllMappedFieldIds());
    }

    /**
     * Stops an import that ran out of time or was cancelled. Thrown inside the write transaction, it rolls back what
     * the import wrote so far.
     */
    private static void stopIfAbortRequested(@NotNull BooleanSupplier abortRequested) {
        if (abortRequested.getAsBoolean()) {
            throw new CancellationException("Import was asked to stop before it imported all rows, nothing was imported");
        }
    }

    // temporary solution: should be clarified how to compare values of fields depending on field types
    @NotNull
    @VisibleForTesting
    static Predicate<IWorkItem> findWorkItemByFieldValue(String fieldId, Object value) {
        return workItem -> {
            Object workItemFieldValue = workItem.getValue(fieldId);
            if (workItemFieldValue instanceof Text text) {
                workItemFieldValue = text.getContent();
            }
            return Objects.equals(workItemFieldValue, value)
                    || (workItemFieldValue != null && value != null && (!(workItemFieldValue instanceof String) || !(value instanceof String))
                    && workItemFieldValue.toString().equals(value.toString()));
        };
    }

    private String getIdentifierValue(Map<String, Object> recordMap, String columnLetter, String identifierFieldId) {
        Object idValue = recordMap.get(columnLetter);
        if (IUniqueObject.KEY_ID.equals(identifierFieldId) && isEmpty(idValue)) {
            return null; // in case of 'id' column we allow empty values, so that a new work items can be created using standard way
        } else if (!(idValue instanceof String stringIdValue) || StringUtils.isEmptyTrimmed(stringIdValue)) {
            throw new IllegalArgumentException(String.format("Column '%s' contains empty or unsupported non-string type value", columnLetter));
        }
        return (String) idValue;
    }

    @VisibleForTesting
    void fillWorkItemFields(@NotNull IWorkItem workItem, Map<String, Object> mappingRecord, ImportContext context, @NotNull String linkColumnId) {
        Set<FieldMetadata> fieldMetadataSet = polarionServiceExt.getWorkItemsFields(workItem.getProjectId(), workItem.getType() == null ? "" : workItem.getType().getId());
        // Work on a copy to avoid mutating the original map (which may be reused for other work items)
        Map<String, Object> dataMap = new HashMap<>(mappingRecord);
        constructTestStepsFields(dataMap, context.settings, workItem, fieldMetadataSet);
        dataMap.forEach((columnId, value) -> {
            List<String> fieldIds = context.settings.getMappedFieldIds(columnId);
            if (fieldIds.isEmpty() && columnId.startsWith(ExcelSheetMappingSettingsModel.TEST_STEPS_COLUMN_FILLER_PREFIX)) {
                fieldIds = List.of(columnId.substring(ExcelSheetMappingSettingsModel.TEST_STEPS_COLUMN_FILLER_PREFIX.length()));
            }
            for (String fieldId : fieldIds) {
                // we need to know possible mapped value asap because some types (at least boolean) need it to check value for modification
                String mappedOption = OptionsMappingUtils.getMappedOptionKey(fieldId, value, context.settings.getEnumsMapping());
                setFieldValue(mappedOption != null ? mappedOption : value, getFieldMetadataForField(fieldMetadataSet, fieldId), workItem, context, linkColumnId);
            }
        });
    }

    /**
     * Data for TestSteps table scattered over several columns so we have to collect them into the proper structure
     */
    private void constructTestStepsFields(Map<String, Object> dataMap, ExcelSheetMappingSettingsModel model, @NotNull IWorkItem workItem, Set<FieldMetadata> fieldMetadataSet) {
        model.getStepsMapping().forEach((mappingKey, mappingValue) ->
                processStepMapping(mappingKey, mappingValue, dataMap, workItem, fieldMetadataSet));
    }

    @SuppressWarnings("rawtypes")
    private void processStepMapping(String mappingKey, Map<String, String> mappingValue,
            Map<String, Object> dataMap, IWorkItem workItem, Set<FieldMetadata> fieldMetadataSet) {
        Map<String, Object> structureMap = new HashMap<>();

        FieldMetadata fieldMetadata = fieldMetadataSet.stream().filter(f -> f.getId().equals(mappingKey)).findFirst().orElse(null);
        if (fieldMetadata == null || !mappingValue.keySet().equals(fieldMetadata.getOptions().stream().map(Option::getKey).collect(Collectors.toSet()))) {
            throw new IllegalArgumentException("Test steps keys mismatch for the field '%s'. Check fields mapping.".formatted(mappingKey));
        }
        // Use options order from fieldMetadata to preserve the correct column order
        List<String> keys = fieldMetadata.getOptions().stream().map(Option::getKey).toList();
        structureMap.put(ITestSteps.KEY_KEYS, keys);

        List<Map<String, List<Text>>> steps = new ArrayList<>();
        // we take the number of rows in the table from the first column, assuming that all columns have the same number of rows as they are part of the same table
        Object firstKeyValue = dataMap.get(mappingValue.get(keys.getFirst()));
        // if the value is not a list, it means that the table has only one row
        int tableLength = firstKeyValue instanceof List list ? list.size() : 1;
        for (int i = 0; i < tableLength; i++) {
            final int index = i;
            List<Text> values = keys.stream().map(mappingValue::get).map(dataMap::get)
                    .map(columnValue -> columnValue instanceof List list ? list.get(index) : columnValue)
                    .map(nextRowValue -> Text.html(nextRowValue == null ? "" : String.valueOf(nextRowValue))).toList();
            steps.add(Map.of(ITestStep.KEY_VALUES, values));
        }
        structureMap.put(ITestSteps.KEY_STEPS, steps);

        // remove separate step items from mapping, from now we need only the structure we build
        keys.forEach(key -> dataMap.remove(mappingValue.get(key)));

        IStructure testSteps = polarionServiceExt.getTrackerService().getDataService().createStructureForTypeId(workItem, ITestSteps.STRUCTURE_ID, structureMap);
        dataMap.put(ExcelSheetMappingSettingsModel.TEST_STEPS_COLUMN_FILLER_PREFIX + mappingKey, testSteps);
    }

    private void setFieldValue(Object value, @NotNull FieldMetadata fieldMetadata, IWorkItem workItem, ImportContext context, @NotNull String linkColumnId) {
        // The linkColumn field's value can't change, therefore it doesn't need to be overwritten.
        // However, it must be saved to the newly created work item otherwise sequential imports will produce several objects.
        String fieldId = fieldMetadata.getId();
        // The value is prepared upfront because the value which gets written must also be the one compared with the
        // existing value. Otherwise text fields always look different - a String never equals the stored Text - and
        // every import rewrites them, incrementing the work item revision.
        Object preparedValue = prepareValue(value, fieldMetadata);
        if (!IUniqueObject.KEY_ID.equals(fieldId) && (!linkColumnId.equals(fieldId) || !workItem.isPersisted()) &&
                (context.settings.isOverwriteWithEmpty() || !isEmpty(value)) &&
                ensureValidValue(value, fieldMetadata) &&
                existingValueDiffers(workItem, fieldId, preparedValue, fieldMetadata, context.settings.isUnlinkExisting())) {
            if (IWorkItem.KEY_LINKED_WORK_ITEMS.equals(fieldId)) {
                setLinkedWorkItems(workItem, value, context);
            } else if (IWorkItem.KEY_HYPERLINKS.equals(fieldId)) {
                workItem.getHyperlinks().clear();
                addHyperlinks(workItem, preparedValue);
            } else {
                polarionServiceExt.setFieldValue(workItem, fieldId, preparedValue, context.settings.getEnumsMapping());
            }
        } else if (IUniqueObject.KEY_ID.equals(fieldId) && !linkColumnId.equals(fieldId)) {
            // If the work item id is imported, it must be the Link Column. Its value also can't be set by imported data unlike other possible Link Column fields.
            throw new IllegalArgumentException("WorkItem id can only be imported if it is used as Link Column.");
        }
    }

    @VisibleForTesting
    @SuppressWarnings("java:S3776") // ignore cognitive complexity complaint
    void setLinkedWorkItems(IWorkItem workItem, Object value, ImportContext context) {
        List<LinkInfo> links = value == null ? List.of() : LinkInfo.fromString((String) value, workItem);
        List<LinkInfo> newLinks = links.stream().filter(link -> !link.containedIn(workItem)).toList();
        for (LinkInfo newLink : newLinks) {
            ILinkRoleOpt roleEnum = workItem.getProject().getWorkItemLinkRoleEnum().wrapOption(newLink.getRoleId(), workItem.getType());
            if (newLink.isExternal()) {
                workItem.addExternallyLinkedItem(URI.create(newLink.getWorkItemId()), roleEnum);
            } else {
                try {
                    IWorkItem linkedWorkItem = polarionServiceExt.getWorkItem(newLink.getProjectId(), newLink.getWorkItemId());
                    workItem.addLinkedItem(linkedWorkItem, roleEnum, null, false);
                } catch (RuntimeException e) {
                    if (context.settings.isIgnoreUnknown()) {
                        context.log("Failed to link work item '%s' with '%s' by '%s' role. Cause: %s. Skipping this link.".formatted(workItem.getId(), newLink.getWorkItemId(), roleEnum != null ? roleEnum.getId() : "null", e.getMessage()));
                    } else {
                        throw e;
                    }
                }
            }
        }

        if (context.settings.isUnlinkExisting()) {
            unlinkExistingExtraItems(workItem, links);
        }
    }

    @VisibleForTesting
    void addHyperlinks(IWorkItem workItem, Object value) {
        if (value == null) {
            return;
        }
        String stringValue = String.valueOf(value);
        if (StringUtils.isEmpty(stringValue)) {
            return;
        }
        for (String entry : stringValue.split("\\n")) {
            entry = entry.trim();
            if (StringUtils.isEmpty(entry)) {
                continue;
            }
            String[] parts = entry.split(";", 3);
            if (parts.length < 3) {
                throw new IllegalArgumentException("Invalid hyperlink format: '" + entry + "'. Expected format: 'name;role;uri'");
            }
            String name = parts[0].trim();
            String roleId = parts[1].trim();
            String uri = parts[2].trim();
            IEnumOption roleEnum = null;
            if (!StringUtils.isEmpty(roleId)) {
                roleEnum = workItem.getProject().getHyperlinkRoleEnum().wrapOption(roleId);
            }
            workItem.addHyperlink(uri, roleEnum, StringUtils.isEmpty(name) ? null : name);
        }
    }

    private boolean hasExistingExtraItems(IWorkItem workItem, List<LinkInfo> linkInfos) {
        return workItem.getExternallyLinkedWorkItemsStructs().stream()
                .anyMatch(s -> linkInfos.stream().noneMatch(li -> LinkInfo.MATCHES_EXTERNAL_STRUCT.test(li, s))) ||
                workItem.getLinkedWorkItemsStructsDirect().stream()
                        .anyMatch(s -> linkInfos.stream().noneMatch(li -> LinkInfo.MATCHES_DIRECT_STRUCT.test(li, s)));
    }

    private void unlinkExistingExtraItems(IWorkItem workItem, List<LinkInfo> keepLinks) {
        List<IExternallyLinkedWorkItemStruct> externalToRemove = workItem.getExternallyLinkedWorkItemsStructs().stream()
                .filter(s -> keepLinks.stream().noneMatch(li -> LinkInfo.MATCHES_EXTERNAL_STRUCT.test(li, s))).toList();
        externalToRemove.forEach(s -> workItem.removeExternallyLinkedItem(s.getLinkedWorkItemURI().getURI(), s.getLinkRole()));

        List<ILinkedWorkItemStruct> structsToRemove = workItem.getLinkedWorkItemsStructsDirect().stream()
                .filter(s -> keepLinks.stream().noneMatch(li -> LinkInfo.MATCHES_DIRECT_STRUCT.test(li, s))).toList();
        structsToRemove.forEach(s -> workItem.removeLinkedItem(s.getLinkedItem(), s.getLinkRole()));
    }

    @VisibleForTesting
    Object prepareValue(Object value, @NotNull FieldMetadata fieldMetadata) {
        if (value instanceof String stringValue && fieldMetadata.isTextType()) {
            // Text fields are set as Text instances rather than as strings: this is what Polarion stores, it fixes the
            // text type of the stored value, and it lets existingValueDiffers() compare like with like.
            // Imported cells always hold plain text, hence rich text fields require conversion of their content to HTML.
            return fieldMetadata.isRichText() ? Text.html(HTMLHelper.convertPlainToHTML(stringValue)) : Text.plain(stringValue);
        }
        return value;
    }

    @VisibleForTesting
    boolean ensureValidValue(Object value, FieldMetadata fieldMetadata) {
        if (FieldType.BOOLEAN.getType().equals(fieldMetadata.getType()) &&
                (!(value instanceof String stringValue) || !("true".equalsIgnoreCase(stringValue) || "false".equalsIgnoreCase(stringValue)))) {
            throw new IllegalArgumentException(String.format("'%s' isn't a valid boolean value", value == null ? "" : value));
        }
        return true;
    }

    /**
     * Here wy try to make a preliminary check whether the value differs with the existing one.
     * This can be useful coz Polarion sometimes makes update in case when it isn't needed (e.g. if you try to
     * set false to the boolean field which already has this value Polarion will rewrite the value and increment revision).
     */
    @SuppressWarnings("java:S1125") //will be improved later
    @VisibleForTesting
    boolean existingValueDiffers(IWorkItem workItem, String fieldId, Object newValue, FieldMetadata fieldMetadata, boolean unlinkExisting) {
        Object existingValue = polarionServiceExt.getFieldValue(workItem, fieldId);
        if (existingValue == null && newValue == null) {
            return false;
        }

        IType fieldType = fieldMetadata.getType();
        if (FieldType.BOOLEAN.getType().equals(fieldType)) {
            newValue = Boolean.valueOf((String) newValue); // validator that had been running before must ensure that the new value is a proper string
            return !Objects.equals(existingValue == null ? false : existingValue, newValue);
        } else if (FieldType.FLOAT.getType().equals(fieldType)) {
            //WORKAROUND: converting to string helps to find same values even between different types (Float, Double etc.)
            return !Objects.equals(String.valueOf(newValue), String.valueOf(existingValue));
        } else if (IWorkItem.KEY_LINKED_WORK_ITEMS.equals(fieldId)) {
            return linkedWorkItemsDiffer(workItem, newValue, unlinkExisting);
        } else if (IWorkItem.KEY_HYPERLINKS.equals(fieldId)) {
            return hyperlinksDiffer(workItem, newValue);
        } else {
            return !Objects.equals(newValue, existingValue);
        }
    }

    private boolean linkedWorkItemsDiffer(IWorkItem workItem, Object newValue, boolean unlinkExisting) {
        if (newValue instanceof String || newValue == null) {
            List<LinkInfo> linksToInsert = newValue == null ? List.of() : LinkInfo.fromString((String) newValue, workItem);
            return linksToInsert.stream().anyMatch(linkInfo -> !linkInfo.containedIn(workItem)) ||
                    unlinkExisting && hasExistingExtraItems(workItem, linksToInsert);
        } else {
            throw new IllegalArgumentException(IWorkItem.KEY_LINKED_WORK_ITEMS + " can be set using string value only");
        }
    }

    @SuppressWarnings({"unchecked"})
    private boolean hyperlinksDiffer(IWorkItem workItem, Object newValue) {
        String stringValue = newValue == null ? "" : String.valueOf(newValue);
        List<String> newEntries = parseHyperlinkEntries(stringValue);
        Collection<IHyperlinkStruct> existing = workItem.getHyperlinks();
        if (existing.isEmpty() && newEntries.isEmpty()) {
            return false;
        }
        if (existing.isEmpty() || newEntries.isEmpty()) {
            return true;
        }
        if (newEntries.size() != existing.size()) {
            return true;
        }
        List<IHyperlinkStruct> remainingExisting = new ArrayList<>(existing);
        for (String entry : newEntries) {
            String[] parts = entry.split(";", 3);
            if (parts.length < 3 || !removeMatchingHyperlink(remainingExisting, parts)) {
                return true;
            }
        }
        return false;
    }

    private List<String> parseHyperlinkEntries(String value) {
        List<String> entries = new ArrayList<>();
        for (String entry : value.split("\\n")) {
            entry = entry.trim();
            if (!StringUtils.isEmpty(entry)) {
                entries.add(entry);
            }
        }
        return entries;
    }

    private boolean removeMatchingHyperlink(List<IHyperlinkStruct> existing, String[] parts) {
        String name = parts[0].trim();
        String roleId = parts[1].trim();
        String uri = parts[2].trim();
        String expectedName = StringUtils.isEmpty(name) ? null : name;
        String expectedRoleId = StringUtils.isEmpty(roleId) ? null : roleId;
        for (int i = 0; i < existing.size(); i++) {
            if (hyperlinkMatches(existing.get(i), uri, expectedName, expectedRoleId)) {
                existing.remove(i);
                return true;
            }
        }
        return false;
    }

    private boolean hyperlinkMatches(IHyperlinkStruct hyperlink, String uri, String name, String roleId) {
        String existingRoleId = hyperlink.getRole() != null ? hyperlink.getRole().getId() : null;
        return Objects.equals(uri, hyperlink.getUri())
                && Objects.equals(name, hyperlink.getTitle())
                && Objects.equals(roleId, existingRoleId);
    }

    @NotNull
    @VisibleForTesting
    FieldMetadata getFieldMetadataForField(Set<FieldMetadata> fieldMetadataSet, String fieldId) {
        return fieldMetadataSet.stream()
                .filter(m -> m.getId().equals(fieldId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The field with ID '%s' was not found in the current WorkItem configuration. Please check your configuration to ensure the field exists and verify that your import data matches the correct WorkItem type.".formatted(fieldId)));
    }

    private boolean isEmpty(Object value) {
        return value == null || (value instanceof String stringValue && StringUtils.isEmptyTrimmed(stringValue));
    }

    static class ImportContext {
        ITrackerProject project;
        /**
         * Null when 'Skip new workitems creation' is enabled: no work item is created, so the type is not resolved.
         */
        ITypeOpt workItemType;
        ExcelSheetMappingSettingsModel settings;
        /**
         * Limits the existing work items that can be updated. A blank value from a REST client counts as no filter.
         */
        String filterQuery;
        List<String> logs = new ArrayList<>();
        List<String> updatedIds = new ArrayList<>();
        List<String> createdIds = new ArrayList<>();
        List<String> unchangedIds = new ArrayList<>();
        List<String> skippedIds = new ArrayList<>();
        StopWatch stopWatch = StopWatch.createStarted();

        public ImportContext(ITrackerProject project, ITypeOpt workItemType, ExcelSheetMappingSettingsModel settings) {
            this.project = project;
            this.workItemType = workItemType;
            this.settings = settings;
            this.filterQuery = StringUtils.isEmptyTrimmed(settings.getFilterQuery()) ? null : settings.getFilterQuery().trim();
        }

        void log(String message) {
            logs.add(stopWatch.formatTime() + " " + message);
        }

        ImportResult toResult() {
            return ImportResult.builder()
                    .updatedIds(updatedIds)
                    .createdIds(createdIds)
                    .unchangedIds(unchangedIds)
                    .skippedIds(skippedIds)
                    .log(logs.stream().collect(Collectors.joining(System.lineSeparator())))
                    .build();
        }
    }
}
