package ch.sbb.polarion.extension.excel_importer.settings;

import ch.sbb.polarion.extension.generic.context.CurrentContextConfig;
import ch.sbb.polarion.extension.generic.context.CurrentContextExtension;
import ch.sbb.polarion.extension.generic.exception.ObjectNotFoundException;
import ch.sbb.polarion.extension.generic.settings.GenericNamedSettings;
import ch.sbb.polarion.extension.generic.settings.SettingId;
import ch.sbb.polarion.extension.generic.settings.SettingsService;
import ch.sbb.polarion.extension.generic.util.ScopeUtils;
import com.polarion.subterra.base.location.ILocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith({MockitoExtension.class, CurrentContextExtension.class})
@CurrentContextConfig("excel-importer")
class ExcelSheetMappingSettingsTest {

    @Test
    void testSettingDoesNotExist() {
        try (MockedStatic<ScopeUtils> mockScopeUtils = mockStatic(ScopeUtils.class)) {
            SettingsService mockedSettingsService = mock(SettingsService.class);
            mockScopeUtils.when(() -> ScopeUtils.getFileContent(any())).thenCallRealMethod();

            ExcelSheetMappingSettings excelSheetMappingSettings = new ExcelSheetMappingSettings(mockedSettingsService);

            String projectName = "test_project";

            ILocation mockProjectLocation = mock(ILocation.class);
            when(mockProjectLocation.append(anyString())).thenReturn(mockProjectLocation);
            mockScopeUtils.when(() -> ScopeUtils.getContextLocationByProject(projectName)).thenReturn(mockProjectLocation);
            mockScopeUtils.when(() -> ScopeUtils.getScopeFromProject(projectName)).thenCallRealMethod();
            mockScopeUtils.when(() -> ScopeUtils.getContextLocation("project/test_project/")).thenReturn(mockProjectLocation);

            ILocation mockDefaultLocation = mock(ILocation.class);
            when(mockDefaultLocation.append(anyString())).thenReturn(mockDefaultLocation);
            mockScopeUtils.when(ScopeUtils::getDefaultLocation).thenReturn(mockDefaultLocation);
            mockScopeUtils.when(() -> ScopeUtils.getContextLocation("")).thenReturn(mockDefaultLocation);
            ExcelSheetMappingSettingsModel model = excelSheetMappingSettings.defaultValues();
            model.setBundleTimestamp("default");

            SettingId settingId = SettingId.fromName("Any setting name");
            assertThrows(ObjectNotFoundException.class, () -> {
                excelSheetMappingSettings.load(projectName, settingId);
            });
        }
    }

    @Test
    @SuppressWarnings("unused")
    void testSaveGlobalSettingsRestricted() {

        try (MockedStatic<ScopeUtils> mockScopeUtils = mockStatic(ScopeUtils.class);
             MockedConstruction<SettingsService> settingsServiceMockedConstruction = mockConstruction(SettingsService.class)) {

            SettingId id = SettingId.fromId("any");
            ExcelSheetMappingSettingsModel model = mock(ExcelSheetMappingSettingsModel.class);

            ExcelSheetMappingSettings settings = new ExcelSheetMappingSettings();
            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> {
                settings.save("", id, model);
            });
            assertEquals("scope value is required", exception.getMessage());

            ILocation mockDefaultLocation = mock(ILocation.class);
            when(mockDefaultLocation.append(anyString())).thenReturn(mockDefaultLocation);
            mockScopeUtils.when(() -> ScopeUtils.getContextLocation("any")).thenReturn(mockDefaultLocation);

            assertDoesNotThrow(() -> {
                settings.save("any", id, model);
            });
        }
    }

    @Test
    void testLoadCustomWhenSettingExists() {
        try (MockedStatic<ScopeUtils> mockScopeUtils = mockStatic(ScopeUtils.class)) {
            SettingsService mockedSettingsService = mock(SettingsService.class);
            mockScopeUtils.when(() -> ScopeUtils.getFileContent(any())).thenCallRealMethod();

            GenericNamedSettings<ExcelSheetMappingSettingsModel> excelSheetMappingSettings = new ExcelSheetMappingSettings(mockedSettingsService);

            String projectName = "test_project";

            ILocation mockDefaultLocation = mock(ILocation.class);
            when(mockDefaultLocation.append(anyString())).thenReturn(mockDefaultLocation);
            mockScopeUtils.when(() -> ScopeUtils.getContextLocation("")).thenReturn(mockDefaultLocation);

            ILocation mockProjectLocation = mock(ILocation.class);
            when(mockProjectLocation.append(anyString())).thenReturn(mockProjectLocation);
            mockScopeUtils.when(() -> ScopeUtils.getContextLocationByProject(projectName)).thenReturn(mockProjectLocation);
            mockScopeUtils.when(() -> ScopeUtils.getScopeFromProject(projectName)).thenCallRealMethod();
            mockScopeUtils.when(() -> ScopeUtils.getContextLocation("project/test_project/")).thenReturn(mockProjectLocation);

            ExcelSheetMappingSettingsModel customSheetMappingSettingsModel = ExcelSheetMappingSettingsModel.builder()
                    .sheetName("customSheetName")
                    .defaultWorkItemType("defaultWorkItemType")
                    .enumsMapping(Map.of("mapping1", Map.of("mapping1", "mapping1")))
                    .columnsMapping(Map.of("mapping1", "mapping1"))
                    .startFromRow(1)
                    .build();
            customSheetMappingSettingsModel.setBundleTimestamp("custom");
            when(mockedSettingsService.read(eq(mockProjectLocation), any())).thenReturn(customSheetMappingSettingsModel.serialize());

            when(mockedSettingsService.getLastRevision(mockProjectLocation)).thenReturn("345");
            when(mockedSettingsService.getPersistedSettingFileNames(mockProjectLocation)).thenReturn(List.of("Any setting name"));

            ExcelSheetMappingSettingsModel loadedModel = excelSheetMappingSettings.load(projectName, SettingId.fromName("Any setting name"));
            assertEquals("customSheetName", loadedModel.getSheetName());
            assertEquals(Map.of("mapping1", Map.of("mapping1", "mapping1")), loadedModel.getEnumsMapping());
            assertEquals(Map.of("mapping1", "mapping1"), loadedModel.getColumnsMapping());
            assertEquals(1, loadedModel.getStartFromRow());
            assertEquals("custom", loadedModel.getBundleTimestamp());
        }
    }

    @Test
    void testNamedSettings() {
        try (MockedStatic<ScopeUtils> mockScopeUtils = mockStatic(ScopeUtils.class)) {
            SettingsService mockedSettingsService = mock(SettingsService.class);
            mockScopeUtils.when(() -> ScopeUtils.getFileContent(any())).thenCallRealMethod();

            GenericNamedSettings<ExcelSheetMappingSettingsModel> settings = new ExcelSheetMappingSettings(mockedSettingsService);

            String projectName = "test_project";
            String settingOne = "setting_one";
            String settingTwo = "setting_two";

            mockScopeUtils.when(() -> ScopeUtils.getScopeFromProject(projectName)).thenReturn("project/test_project/");

            ILocation mockDefaultLocation = mock(ILocation.class);
            when(mockDefaultLocation.append(anyString())).thenReturn(mockDefaultLocation);
            mockScopeUtils.when(() -> ScopeUtils.getContextLocation("")).thenReturn(mockDefaultLocation);
            when(mockedSettingsService.getLastRevision(mockDefaultLocation)).thenReturn("some_revision");

            ILocation mockProjectLocation = mock(ILocation.class);
            when(mockedSettingsService.getPersistedSettingFileNames(mockProjectLocation)).thenReturn(List.of(settingOne, settingTwo));
            mockScopeUtils.when(() -> ScopeUtils.getContextLocation("project/test_project/")).thenReturn(mockProjectLocation);
            when(mockProjectLocation.append(contains("mappings"))).thenReturn(mockProjectLocation);
            ILocation settingOneLocation = mock(ILocation.class);
            when(mockProjectLocation.append(contains(settingOne))).thenReturn(settingOneLocation);
            ILocation settingTwoLocation = mock(ILocation.class);
            when(mockProjectLocation.append(contains(settingTwo))).thenReturn(settingTwoLocation);
            mockScopeUtils.when(() -> ScopeUtils.getContextLocationByProject(projectName)).thenReturn(mockProjectLocation);
            when(mockedSettingsService.getLastRevision(mockProjectLocation)).thenReturn("some_revision");

            ExcelSheetMappingSettingsModel settingOneModel = ExcelSheetMappingSettingsModel.builder()
                    .sheetName("setting_oneCustomSheetName")
                    .defaultWorkItemType("setting_oneDefaultWorkItemType")
                    .enumsMapping(Map.of("setting_oneMapping1", Map.of("mapping1", "mapping1")))
                    .columnsMapping(Map.of("setting_oneMapping1", "mapping1"))
                    .startFromRow(1)
                    .build();
            settingOneModel.setBundleTimestamp("setting_one");
            when(mockedSettingsService.read(eq(settingOneLocation), any())).thenReturn(settingOneModel.serialize());

            ExcelSheetMappingSettingsModel settingTwoModel = ExcelSheetMappingSettingsModel.builder()
                    .sheetName("setting_twoCustomSheetName")
                    .defaultWorkItemType("setting_twoDefaultWorkItemType")
                    .enumsMapping(Map.of("setting_twoMapping1", Map.of("mapping1", "mapping1")))
                    .columnsMapping(Map.of("setting_twoMapping1", "mapping1"))
                    .startFromRow(1)
                    .build();
            settingTwoModel.setBundleTimestamp("setting_two");
            when(mockedSettingsService.read(eq(settingTwoLocation), any())).thenReturn(settingTwoModel.serialize());

            ExcelSheetMappingSettingsModel loadedOneModel = settings.load(projectName, SettingId.fromName(settingOne));
            assertEquals("setting_oneCustomSheetName", loadedOneModel.getSheetName());
            assertEquals("setting_oneDefaultWorkItemType", loadedOneModel.getDefaultWorkItemType());
            assertEquals(Map.of("setting_oneMapping1", Map.of("mapping1", "mapping1")), loadedOneModel.getEnumsMapping());
            assertEquals(Map.of("setting_oneMapping1", "mapping1"), loadedOneModel.getColumnsMapping());
            assertEquals(1, loadedOneModel.getStartFromRow());
            assertEquals("setting_one", loadedOneModel.getBundleTimestamp());

            ExcelSheetMappingSettingsModel loadedTwoModel = settings.load(projectName, SettingId.fromName(settingTwo));
            assertEquals("setting_twoCustomSheetName", loadedTwoModel.getSheetName());
            assertEquals("setting_twoDefaultWorkItemType", loadedTwoModel.getDefaultWorkItemType());
            assertEquals(Map.of("setting_twoMapping1", Map.of("mapping1", "mapping1")), loadedTwoModel.getEnumsMapping());
            assertEquals(Map.of("setting_twoMapping1", "mapping1"), loadedTwoModel.getColumnsMapping());
            assertEquals(1, loadedTwoModel.getStartFromRow());
            assertEquals("setting_two", loadedTwoModel.getBundleTimestamp());
        }
    }

    @Test
    void testStartFromRowDefaultsToFirstRow() {
        ExcelSheetMappingSettingsModel model = new ExcelSheetMappingSettingsModel();
        model.deserialize(String.format(ExcelSheetMappingSettingsModel.BEGIN_ENTRY, ExcelSheetMappingSettingsModel.SHEET_NAME) + System.lineSeparator() +
                "Sheet1" + System.lineSeparator() +
                String.format(ExcelSheetMappingSettingsModel.END_ENTRY, ExcelSheetMappingSettingsModel.SHEET_NAME) + System.lineSeparator());
        assertEquals("Sheet1", model.getSheetName());
        assertEquals(1, model.getStartFromRow());
        assertNull(model.getEndAtRow());
        assertFalse(model.isDisableEnumDependenciesValidation());
        assertFalse(model.isSkipWorkflowOnStatusChange());
        assertFalse(model.isLinkColumnUnique());
    }

    @Test
    void testLinkColumnUniqueSurvivesSerialization() {
        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .sheetName("Sheet1")
                .linkColumn("A")
                .linkColumnUnique(true)
                .build();

        ExcelSheetMappingSettingsModel restored = new ExcelSheetMappingSettingsModel();
        restored.deserialize(model.serialize());
        assertTrue(restored.isLinkColumnUnique());

        model.setLinkColumnUnique(false);
        restored.deserialize(model.serialize());
        assertFalse(restored.isLinkColumnUnique());
    }

    @Test
    void testSkipFlagsSurviveSerialization() {
        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .sheetName("Sheet1")
                .disableEnumDependenciesValidation(true)
                .skipWorkflowOnStatusChange(true)
                .build();

        ExcelSheetMappingSettingsModel restored = new ExcelSheetMappingSettingsModel();
        restored.deserialize(model.serialize());

        assertTrue(restored.isDisableEnumDependenciesValidation());
        assertTrue(restored.isSkipWorkflowOnStatusChange());
    }

    @Test
    void testEndAtRowSurvivesSerialization() {
        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .sheetName("Sheet1")
                .startFromRow(2)
                .endAtRow(10)
                .build();

        ExcelSheetMappingSettingsModel restored = new ExcelSheetMappingSettingsModel();
        restored.deserialize(model.serialize());

        assertEquals(2, restored.getStartFromRow());
        assertEquals(10, restored.getEndAtRow());

        model.setEndAtRow(null);
        restored.deserialize(model.serialize());
        assertNull(restored.getEndAtRow());
    }

    @Test
    void testFilterQuerySurvivesSerialization() {
        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .sheetName("Sheet1")
                .filterQuery("status:draft AND type:requirement")
                .build();

        ExcelSheetMappingSettingsModel restored = new ExcelSheetMappingSettingsModel();
        restored.deserialize(model.serialize());
        assertEquals("status:draft AND type:requirement", restored.getFilterQuery());

        model.setFilterQuery(null);
        restored.deserialize(model.serialize());
        assertNull(restored.getFilterQuery());
    }

    @Test
    void testSkipWorkItemsCreationSurvivesSerialization() {
        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .sheetName("Sheet1")
                .skipWorkItemsCreation(true)
                .build();

        ExcelSheetMappingSettingsModel restored = new ExcelSheetMappingSettingsModel();
        restored.deserialize(model.serialize());
        assertTrue(restored.isSkipWorkItemsCreation());

        model.setSkipWorkItemsCreation(false);
        restored.deserialize(model.serialize());
        assertFalse(restored.isSkipWorkItemsCreation());
    }

    @Test
    void testGetUsedColumnsLetters() {
        // Regular columns + prefix keys filtered out + stepsMapping values included
        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "title", "B", "priority", "testSteps|testSteps", "testSteps"))
                .stepsMapping(Map.of("testSteps", Map.of("step", "C", "expectedResult", "D")))
                .build();
        assertEquals(Set.of("A", "B", "C", "D"), model.getUsedColumnsLetters());

        // Null columnsMapping, empty stepsMapping
        ExcelSheetMappingSettingsModel nullModel = ExcelSheetMappingSettingsModel.builder()
                .stepsMapping(Map.of())
                .build();
        assertEquals(Set.of(), nullModel.getUsedColumnsLetters());

        // Only columnsMapping, empty stepsMapping
        ExcelSheetMappingSettingsModel noStepsModel = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "title"))
                .stepsMapping(Map.of())
                .build();
        assertEquals(Set.of("A"), noStepsModel.getUsedColumnsLetters());
    }

    @Test
    void testMappedFieldIds() {
        Map<String, String> columnsMapping = new LinkedHashMap<>();
        columnsMapping.put("A", "externalId");
        columnsMapping.put("B", " status ; fleetStatus;; ");
        columnsMapping.put("C", "fleetStatus;comment");
        columnsMapping.put("D", "custom,field;comment");
        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder().columnsMapping(columnsMapping).build();

        assertEquals(List.of("externalId"), model.getMappedFieldIds("A"));
        assertEquals(List.of("status", "fleetStatus"), model.getMappedFieldIds("B"));
        assertEquals(List.of("custom,field", "comment"), model.getMappedFieldIds("D"));
        assertEquals(List.of(), model.getMappedFieldIds("E"));
        assertEquals(List.of("externalId", "status", "fleetStatus", "comment", "custom,field"), List.copyOf(model.getAllMappedFieldIds()));

        ExcelSheetMappingSettingsModel nullModel = ExcelSheetMappingSettingsModel.builder().build();
        assertEquals(List.of(), nullModel.getMappedFieldIds("A"));
        assertEquals(Set.of(), nullModel.getAllMappedFieldIds());
    }
}
