package ch.sbb.polarion.extension.excel_importer.service;

import ch.sbb.polarion.extension.excel_importer.service.parser.IParserSettings;
import ch.sbb.polarion.extension.excel_importer.service.parser.impl.XlsxParser;
import ch.sbb.polarion.extension.excel_importer.settings.ExcelSheetMappingSettings;
import ch.sbb.polarion.extension.excel_importer.settings.ExcelSheetMappingSettingsModel;
import ch.sbb.polarion.extension.excel_importer.utils.LinkInfo;
import ch.sbb.polarion.extension.generic.fields.FieldType;
import ch.sbb.polarion.extension.generic.fields.model.FieldMetadata;
import ch.sbb.polarion.extension.generic.fields.model.Option;
import ch.sbb.polarion.extension.generic.test_extensions.BundleJarsPrioritizingRunnableMockExtension;
import ch.sbb.polarion.extension.generic.test_extensions.PlatformContextMockExtension;
import com.polarion.alm.projects.IProjectService;
import com.polarion.alm.shared.api.transaction.RunnableInWriteTransaction;
import com.polarion.alm.shared.api.transaction.TransactionalExecutor;
import com.polarion.alm.shared.api.transaction.WriteTransaction;
import com.polarion.alm.tracker.ITrackerService;
import com.polarion.alm.tracker.internal.model.TestSteps;
import com.polarion.alm.tracker.model.ITrackerProject;
import com.polarion.alm.tracker.model.ITypeOpt;
import com.polarion.alm.tracker.model.IExternallyLinkedWorkItemStruct;
import com.polarion.alm.tracker.model.ILinkedWorkItemStruct;
import com.polarion.alm.tracker.model.IHyperlinkStruct;
import com.polarion.alm.tracker.model.IHyperlinkRoleOpt;
import com.polarion.alm.tracker.model.IWorkItem;
import com.polarion.core.util.types.Text;
import com.polarion.platform.persistence.model.IStructure;
import com.polarion.platform.IPlatformService;
import com.polarion.platform.persistence.ICustomFieldsService;
import com.polarion.platform.persistence.IDataService;
import com.polarion.platform.persistence.IEnumeration;
import com.polarion.platform.persistence.model.IPObjectList;
import com.polarion.platform.persistence.model.IPrototype;
import com.polarion.platform.security.ISecurityService;
import com.polarion.platform.service.repository.IRepositoryService;
import com.polarion.subterra.base.data.model.ICustomField;
import lombok.SneakyThrows;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@SuppressWarnings("squid:S5778") //ignore assertThrows single invocation requirement
@ExtendWith({MockitoExtension.class, PlatformContextMockExtension.class, BundleJarsPrioritizingRunnableMockExtension.class})
class ImportServiceTest {

    private static final String TEST_PROJECT_ID = "test";

    private MockedConstruction<ExcelSheetMappingSettings> settingsMockedConstruction;
    private MockedConstruction<XlsxParser> xlsxParserMockedConstruction;
    private ExcelSheetMappingSettingsModel mockedSettings;
    private List<Map<String, Object>> parsedData;

    @BeforeEach
    void setUp() {
        mockedSettings = mock(ExcelSheetMappingSettingsModel.class);
        lenient().when(mockedSettings.getMappedFieldIds(any())).thenCallRealMethod();
        lenient().when(mockedSettings.getAllMappedFieldIds()).thenCallRealMethod();
        settingsMockedConstruction = mockConstruction(ExcelSheetMappingSettings.class,
                (mock, context) -> when(mock.load(nullable(String.class), any())).thenReturn(mockedSettings)
        );
        xlsxParserMockedConstruction = mockConstruction(XlsxParser.class,
                (mock, context) -> when(mock.parseFileStream(any(), any())).thenReturn(parsedData)
        );
        parsedData = new ArrayList<>();
    }

    @AfterEach
    void cleanup() {
        settingsMockedConstruction.close();
        xlsxParserMockedConstruction.close();
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void testUnknownType() {
        ITrackerService trackerService = mock(ITrackerService.class);
        PolarionServiceExt polarionServiceExt = new PolarionServiceExt(trackerService, mock(IProjectService.class), mock(ISecurityService.class), mock(IPlatformService.class), mock(IRepositoryService.class));
        ITrackerProject project = mock(ITrackerProject.class);
        lenient().when(trackerService.getTrackerProject(anyString())).thenReturn(project);
        lenient().when(project.isUnresolvable()).thenReturn(false);

        IEnumeration typesEnumeration = mock(IEnumeration.class);
        lenient().when(project.getId()).thenReturn(TEST_PROJECT_ID);
        when(project.getWorkItemTypeEnum()).thenReturn(typesEnumeration);

        ITypeOpt typeOption = mock(ITypeOpt.class);
        lenient().when(typeOption.getId()).thenReturn("otherType");
        when(typesEnumeration.wrapOption(anyString())).thenReturn(typeOption);
        when(typeOption.isPhantom()).thenReturn(true);

        when(mockedSettings.getDefaultWorkItemType()).thenReturn("requirement");
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]),
                "Expected IllegalArgumentException thrown, but it didn't");
        assertEquals(String.format("Cannot find WorkItem type '%s' in scope of the project '%s'", "requirement", TEST_PROJECT_ID), exception.getMessage());
    }

    /**
     * An import asked to stop before its write transaction does not start one.
     */
    @Test
    void testImportAskedToStopBeforeWritingStartsNoTransaction() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            ImportService importService = new ImportService(polarionServiceExt);
            assertThrows(CancellationException.class,
                    () -> importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0], () -> true));

            executor.verifyNoInteractions();
        }
    }

    /**
     * An import asked to stop while it writes throws out of its write transaction, which rolls back what it wrote.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testImportAskedToStopWhileWritingThrowsOutOfTransaction() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        // not yet when the transaction is about to start, then at the first rows
        Iterator<Boolean> answers = List.of(false, true).iterator();

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = new ImportService(polarionServiceExt);

            assertThrows(CancellationException.class,
                    () -> importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0], answers::next));

            verify(polarionServiceExt, never()).findWorkItemsById(any(), any(), any());
        }
    }

    @Test
    void testImportWithDuplicateLinkValuesStartsNoTransaction() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1", XlsxParser.ROW_NUMBER_KEY, 2)));
        parsedData.add(new HashMap<>(Map.of("A", "a2", XlsxParser.ROW_NUMBER_KEY, 3)));
        parsedData.add(new HashMap<>(Map.of("A", "a1", XlsxParser.ROW_NUMBER_KEY, 4)));
        when(mockedSettings.isLinkColumnUnique()).thenReturn(true);
        when(mockedSettings.getLinkColumn()).thenReturn("A");

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            ImportService importService = new ImportService(polarionServiceExt);
            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                    () -> importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]));

            assertEquals("Link column 'A' must contain unique values, nothing was imported. Duplicates: 'a1' (rows 2, 4)", exception.getMessage());
            executor.verifyNoInteractions();
        }
    }

    @Test
    void testImportWithUniqueLinkValuesStartsTransaction() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1", XlsxParser.ROW_NUMBER_KEY, 2)));
        parsedData.add(new HashMap<>(Map.of("A", "a2", XlsxParser.ROW_NUMBER_KEY, 3)));
        when(mockedSettings.isLinkColumnUnique()).thenReturn(true);
        when(mockedSettings.getLinkColumn()).thenReturn("A");

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            ImportService importService = new ImportService(polarionServiceExt);
            importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            executor.verify(() -> TransactionalExecutor.executeInWriteTransaction(any()));
        }
    }

    @Test
    void testImportWithDuplicateLinkValuesNotCheckedWhenOptionOff() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1", XlsxParser.ROW_NUMBER_KEY, 2)));
        parsedData.add(new HashMap<>(Map.of("A", "a1", XlsxParser.ROW_NUMBER_KEY, 3)));
        when(mockedSettings.isLinkColumnUnique()).thenReturn(false);

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            ImportService importService = new ImportService(polarionServiceExt);
            importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            executor.verify(() -> TransactionalExecutor.executeInWriteTransaction(any()));
        }
    }

    @Test
    void testValidateLinkColumnUnique() {
        ImportService importService = new ImportService(mock(PolarionServiceExt.class));

        List<Map<String, Object>> unique = new ArrayList<>();
        unique.add(new HashMap<>(Map.of("A", "a1", XlsxParser.ROW_NUMBER_KEY, 1)));
        unique.add(new HashMap<>(Map.of("A", "a2", XlsxParser.ROW_NUMBER_KEY, 2)));
        // empty values may repeat: with the 'id' link column each of them creates a new work item
        unique.add(new HashMap<>(Map.of("A", " ", XlsxParser.ROW_NUMBER_KEY, 3)));
        unique.add(new HashMap<>(Map.of("A", " ", XlsxParser.ROW_NUMBER_KEY, 4)));
        unique.add(new HashMap<>(Map.of("B", "b5", XlsxParser.ROW_NUMBER_KEY, 5)));
        unique.add(new HashMap<>(Map.of("B", "b6", XlsxParser.ROW_NUMBER_KEY, 6)));
        assertDoesNotThrow(() -> importService.validateLinkColumnUnique(unique, "A"));

        List<Map<String, Object>> duplicates = new ArrayList<>();
        duplicates.add(new HashMap<>(Map.of("A", "b", XlsxParser.ROW_NUMBER_KEY, 1)));
        duplicates.add(new HashMap<>(Map.of("A", "a", XlsxParser.ROW_NUMBER_KEY, 2)));
        duplicates.add(new HashMap<>(Map.of("A", "b", XlsxParser.ROW_NUMBER_KEY, 3)));
        duplicates.add(new HashMap<>(Map.of("A", "a", XlsxParser.ROW_NUMBER_KEY, 4)));
        duplicates.add(new HashMap<>(Map.of("A", "b", XlsxParser.ROW_NUMBER_KEY, 5)));
        duplicates.add(new HashMap<>(Map.of("A", "c", XlsxParser.ROW_NUMBER_KEY, 6)));
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> importService.validateLinkColumnUnique(duplicates, "A"));
        assertEquals("Link column 'A' must contain unique values, nothing was imported. Duplicates: 'b' (rows 1, 3, 5), 'a' (rows 2, 4)", exception.getMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testImportSkipsUpdateBreakingEnumDependency() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getId()).thenReturn("EL-1");
        when(workItem.getValue("excelId")).thenReturn("a1");
        when(workItem.isModified()).thenReturn(true);
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of(workItem));
        when(polarionServiceExt.validateEnumDependencies(eq(workItem), argThat(fieldIds -> fieldIds.contains("excelId")))).thenReturn("Can not set 'Cough syrup' into 'Product' field when 'Shop' is 'Grocery store'");

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("EL-1"), result.getSkippedIds());
            assertTrue(result.getUpdatedIds().isEmpty());
            assertTrue(result.getLog().contains("a1: the data was not updated for 'EL-1': Can not set 'Cough syrup' into 'Product' field when 'Shop' is 'Grocery store'"));
            verify(workItem).forget();
            verify(workItem, never()).save();
        }
    }

    /**
     * A work item that matches the link value but not the filter query is skipped, not created again.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testFilterQueryUpdatesOnlyMatchingWorkItems() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        parsedData.add(new HashMap<>(Map.of("A", "a2")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));
        when(mockedSettings.getFilterQuery()).thenReturn(" status:draft ");

        IWorkItem matching = mock(IWorkItem.class);
        when(matching.getId()).thenReturn("EL-1");
        when(matching.getValue("excelId")).thenReturn("a1");
        when(matching.isModified()).thenReturn(true);
        IWorkItem outsideFilter = mock(IWorkItem.class);
        when(outsideFilter.getId()).thenReturn("EL-2");
        when(outsideFilter.getValue("excelId")).thenReturn("a2");
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of(matching, outsideFilter));
        when(polarionServiceExt.findWorkItemsById(any(), any(), any(), eq("status:draft"))).thenReturn(List.of(matching));

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            verify(polarionServiceExt).validateWorkItemQuery(TEST_PROJECT_ID, "status:draft");
            assertEquals(List.of("EL-1"), result.getUpdatedIds());
            assertEquals(List.of("EL-2"), result.getSkippedIds());
            assertTrue(result.getLog().contains("a2: 'EL-2' does not match the filter query, skipped"));
            verify(matching).save();
            verify(importService, never()).fillWorkItemFields(eq(outsideFilter), any(), any(), any());
            verify(outsideFilter, never()).save();
            verify(polarionServiceExt, never()).createWorkItem(any(), any());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFilterQueryKeepsCreation() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));
        when(mockedSettings.getFilterQuery()).thenReturn("status:draft");
        IWorkItem createdWorkItem = mock(IWorkItem.class);
        when(createdWorkItem.getId()).thenReturn("EL-3");
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of());
        when(polarionServiceExt.findWorkItemsById(any(), any(), any(), any())).thenReturn(List.of());
        when(polarionServiceExt.createWorkItem(any(), any())).thenReturn(createdWorkItem);

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("EL-3"), result.getCreatedIds());
            verify(createdWorkItem).save();
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "status:draft")
    @SuppressWarnings("unchecked")
    void testSkipWorkItemsCreation(String filterQuery) {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));
        when(mockedSettings.getFilterQuery()).thenReturn(filterQuery);
        when(mockedSettings.isSkipWorkItemsCreation()).thenReturn(true);
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of());
        lenient().when(polarionServiceExt.findWorkItemsById(any(), any(), any(), any())).thenReturn(List.of());

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });

            ImportResult result = new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("a1"), result.getSkippedIds());
            assertTrue(result.getCreatedIds().isEmpty());
            assertTrue(result.getLog().contains("a1: no work item found, new work item was not created because 'Skip new workitems creation' is enabled"));
            verify(polarionServiceExt, never()).createWorkItem(any(), any());
            verify(polarionServiceExt, never()).findWorkItemTypeInProject(any(), any());
        }
    }

    @Test
    void testInvalidFilterQueryStartsNoTransaction() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getFilterQuery()).thenReturn("status:(draft");
        doThrow(new IllegalArgumentException("Filter query 'status:(draft' is invalid, nothing was imported. Cause: Cannot parse query"))
                .when(polarionServiceExt).validateWorkItemQuery(TEST_PROJECT_ID, "status:(draft");

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            ImportService importService = new ImportService(polarionServiceExt);
            assertThrows(IllegalArgumentException.class, () -> importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]));

            executor.verifyNoInteractions();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBlankFilterQueryKeepsCreation() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));
        when(mockedSettings.getFilterQuery()).thenReturn("   ");
        IWorkItem createdWorkItem = mock(IWorkItem.class);
        when(createdWorkItem.getId()).thenReturn("EL-3");
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of());
        when(polarionServiceExt.createWorkItem(any(), any())).thenReturn(createdWorkItem);

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("EL-3"), result.getCreatedIds());
            verify(polarionServiceExt, never()).validateWorkItemQuery(any(), any());
            verify(polarionServiceExt, never()).findWorkItemsById(any(), any(), any(), any());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testImportSkipsCreationBreakingEnumDependency() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));

        IWorkItem createdWorkItem = mock(IWorkItem.class);
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of());
        when(polarionServiceExt.createWorkItem(any(), any())).thenReturn(createdWorkItem);
        when(polarionServiceExt.validateEnumDependencies(eq(createdWorkItem), argThat(fieldIds -> fieldIds.contains("excelId")))).thenReturn("Can not set 'Cough syrup' into 'Product' field when 'Shop' is 'Grocery store'");

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("a1"), result.getSkippedIds());
            assertTrue(result.getCreatedIds().isEmpty());
            assertTrue(result.getLog().contains("a1: new work item was not created: Can not set 'Cough syrup' into 'Product' field when 'Shop' is 'Grocery store'"));
            verify(createdWorkItem, never()).save();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testImportSkipsCreationWithEmptyIdentifierByRowNumber() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("B", "b1", XlsxParser.ROW_NUMBER_KEY, 7)));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "id", "B", "title"));

        IWorkItem createdWorkItem = mock(IWorkItem.class);
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of());
        when(polarionServiceExt.createWorkItem(any(), any())).thenReturn(createdWorkItem);
        when(polarionServiceExt.validateEnumDependencies(eq(createdWorkItem), any())).thenReturn("Can not set 'Cough syrup' into 'Product' field when 'Shop' is 'Grocery store'");

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("row 7"), result.getSkippedIds());
            assertTrue(result.getCreatedIds().isEmpty());
            assertTrue(result.getLog().contains("row 7: new work item was not created: Can not set 'Cough syrup' into 'Product' field when 'Shop' is 'Grocery store'"));
            verify(createdWorkItem, never()).save();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testImportLogsRowNumberForCreationWithEmptyIdentifier() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("B", "b1", XlsxParser.ROW_NUMBER_KEY, 7)));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "id", "B", "title"));

        IWorkItem createdWorkItem = mock(IWorkItem.class);
        when(createdWorkItem.getId()).thenReturn("EL-3");
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of());
        when(polarionServiceExt.createWorkItem(any(), any())).thenReturn(createdWorkItem);

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("EL-3"), result.getCreatedIds());
            assertTrue(result.getLog().contains("row 7: new work item 'EL-3' is being created"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testImportCreatesWorkItemWhenEnumDependenciesValidationDisabled() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));
        when(mockedSettings.isDisableEnumDependenciesValidation()).thenReturn(true);

        IWorkItem createdWorkItem = mock(IWorkItem.class);
        when(createdWorkItem.getId()).thenReturn("EL-2");
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of());
        when(polarionServiceExt.createWorkItem(any(), any())).thenReturn(createdWorkItem);

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("EL-2"), result.getCreatedIds());
            verify(polarionServiceExt, never()).validateEnumDependencies(any(), any());
            verify(polarionServiceExt, never()).runWorkflowIfNeeded(any());
            verify(createdWorkItem).save();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testImportSkipsUpdateFailingWorkflow() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getId()).thenReturn("EL-1");
        when(workItem.getValue("excelId")).thenReturn("a1");
        when(workItem.isModified()).thenReturn(true);
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of(workItem));
        when(polarionServiceExt.runWorkflowIfNeeded(workItem)).thenReturn("Workflow function failed");

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("EL-1"), result.getSkippedIds());
            assertTrue(result.getUpdatedIds().isEmpty());
            assertTrue(result.getLog().contains("a1: the data was not updated for 'EL-1': Workflow function failed"));
            verify(workItem).forget();
            verify(workItem, never()).save();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testImportUpdatesWorkItemWhenBothChecksSkipped() {
        PolarionServiceExt polarionServiceExt = polarionServiceWithProject();
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId"));
        when(mockedSettings.isDisableEnumDependenciesValidation()).thenReturn(true);
        when(mockedSettings.isSkipWorkflowOnStatusChange()).thenReturn(true);

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getId()).thenReturn("EL-1");
        when(workItem.getValue("excelId")).thenReturn("a1");
        when(workItem.isModified()).thenReturn(true);
        when(polarionServiceExt.findWorkItemsById(any(), any(), any())).thenReturn(List.of(workItem));

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction<Object> runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });
            ImportService importService = spy(new ImportService(polarionServiceExt));
            doNothing().when(importService).fillWorkItemFields(any(), any(), any(), any());

            ImportResult result = importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);

            assertEquals(List.of("EL-1"), result.getUpdatedIds());
            verify(polarionServiceExt, never()).validateEnumDependencies(any(), any());
            verify(polarionServiceExt, never()).runWorkflowIfNeeded(any());
            verify(workItem).save();
        }
    }

    @SuppressWarnings("rawtypes")
    private PolarionServiceExt polarionServiceWithProject() {
        PolarionServiceExt polarionServiceExt = mock(PolarionServiceExt.class);
        ITrackerProject project = mock(ITrackerProject.class);
        when(polarionServiceExt.findProject(TEST_PROJECT_ID)).thenReturn(project);
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        lenient().when(polarionServiceExt.findWorkItemTypeInProject(any(), any())).thenReturn(typeOpt);
        return polarionServiceExt;
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked", "java:S6068"})
    void testSuccessfulImport() {
        ITrackerService trackerService = mock(ITrackerService.class);
        PolarionServiceExt polarionServiceExt = new PolarionServiceExt(trackerService, mock(IProjectService.class), mock(ISecurityService.class), mock(IPlatformService.class), mock(IRepositoryService.class));
        ITrackerProject project = mock(ITrackerProject.class);
        lenient().when(trackerService.getTrackerProject(anyString())).thenReturn(project);
        lenient().when(project.isUnresolvable()).thenReturn(false);

        IDataService dataService = mock(IDataService.class);
        when(trackerService.getDataService()).thenReturn(dataService);
        ICustomFieldsService customFieldsService = mock(ICustomFieldsService.class);
        when(dataService.getCustomFieldsService()).thenReturn(customFieldsService);

        ICustomField excelIdField = mock(ICustomField.class);
        when(excelIdField.getId()).thenReturn("excelId");
        when(excelIdField.getType()).thenReturn(FieldType.STRING.getType());
        ICustomField excelDataField = mock(ICustomField.class);
        when(excelDataField.getId()).thenReturn("excelData");
        when(excelDataField.getType()).thenReturn(FieldType.BOOLEAN.getType());
        ICustomField nullPossibleField = mock(ICustomField.class);
        when(nullPossibleField.getId()).thenReturn("nullPossible");
        when(nullPossibleField.getType()).thenReturn(FieldType.FLOAT.getType());

        when(customFieldsService.getCustomFields(anyString(), any(), anyString())).thenReturn(Arrays.asList(excelIdField, excelDataField, nullPossibleField));
        when(customFieldsService.getCustomFields(anyString(), any(), eq(null))).thenReturn(Collections.EMPTY_LIST);

        IEnumeration typesEnumeration = mock(IEnumeration.class);
        lenient().when(project.getId()).thenReturn(TEST_PROJECT_ID);
        when(project.getWorkItemTypeEnum()).thenReturn(typesEnumeration);

        ITypeOpt typeOption = mock(ITypeOpt.class);
        lenient().when(typeOption.getId()).thenReturn("requirement");
        when(typesEnumeration.wrapOption(anyString())).thenReturn(typeOption);
        when(typeOption.isPhantom()).thenReturn(false);

        try (final MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });

            IPObjectList queryResult = mock(IPObjectList.class);
            when(queryResult.stream()).thenAnswer(invocationOnMock -> Stream.of());
            when(trackerService.queryWorkItems(anyString(), anyString())).thenReturn(queryResult);

            IWorkItem workItem = mock(IWorkItem.class);
            when(workItem.getId()).thenReturn("testId");
            IPrototype prototype = mock(IPrototype.class);
            when(prototype.isKeyDefined(any())).thenReturn(false);
            when(workItem.getPrototype()).thenReturn(prototype);
            ICustomField customField = mock(ICustomField.class);
            when(workItem.getCustomFieldPrototype(any())).thenReturn(customField);
            when(trackerService.createWorkItem(any())).thenReturn(workItem);
            when(workItem.getProjectId()).thenReturn("testId");

            lenient().when(workItem.getCustomField(eq("excelId"))).thenReturn("1");
            lenient().when(workItem.getCustomField(eq("excelData"))).thenReturn("someData");
            lenient().when(workItem.getCustomField(eq("nullPossible"))).thenReturn(null);

            lenient().when(dataService.getPrototype(anyString())).thenReturn(prototype);

            Map<String, Object> map = new HashMap<>();
            map.put("A", "a1");
            map.put("B", "b1");
            map.put("C", "false");
            map.put("D", null);
            parsedData.add(map);

            //test using disabled 'overwriteWithEmpty'
            mockSettings(false);
            ImportResult result = new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            assertTrue(result.getUpdatedIds().isEmpty());
            assertEquals(List.of("testId"), result.getCreatedIds());
            assertTrue(result.getUnchangedIds().isEmpty());
            assertTrue(result.getSkippedIds().isEmpty());
            assertTrue(result.getLog().contains("b1: new work item 'testId' is being created"));
            verify(workItem, times(0)).setCustomField(eq("nullPossible"), eq(null));

            //'overwriteWithEmpty' enabled but existing value is null therefore is no update expected
            mockSettings(true);
            new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            verify(workItem, times(0)).setCustomField(eq("nullPossible"), eq(null));

            //'overwriteWithEmpty' enabled and existing value differs
            when(workItem.getCustomField(eq("nullPossible"))).thenReturn("someExistingValue");
            new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            verify(workItem, times(1)).setCustomField(eq("nullPossible"), eq(null));
        }
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void testImportViaId() {
        ITrackerService trackerService = mock(ITrackerService.class);
        PolarionServiceExt polarionServiceExt = new PolarionServiceExt(trackerService, mock(IProjectService.class), mock(ISecurityService.class), mock(IPlatformService.class), mock(IRepositoryService.class));
        ITrackerProject project = mock(ITrackerProject.class);
        lenient().when(trackerService.getTrackerProject(anyString())).thenReturn(project);
        lenient().when(project.isUnresolvable()).thenReturn(false);

        IDataService dataService = mock(IDataService.class);
        when(trackerService.getDataService()).thenReturn(dataService);
        ICustomFieldsService customFieldsService = mock(ICustomFieldsService.class);
        when(dataService.getCustomFieldsService()).thenReturn(customFieldsService);

        ICustomField excelIdField = mock(ICustomField.class);
        when(excelIdField.getId()).thenReturn("id");
        when(excelIdField.getType()).thenReturn(FieldType.STRING.getType());
        ICustomField excelTitleField = mock(ICustomField.class);
        when(excelTitleField.getId()).thenReturn("title");
        when(excelTitleField.getType()).thenReturn(FieldType.STRING.getType());

        when(customFieldsService.getCustomFields(anyString(), any(), anyString())).thenReturn(Arrays.asList(excelIdField, excelTitleField));
        when(customFieldsService.getCustomFields(anyString(), any(), eq(null))).thenReturn(Collections.EMPTY_LIST);

        IEnumeration typesEnumeration = mock(IEnumeration.class);
        lenient().when(project.getId()).thenReturn(TEST_PROJECT_ID);
        when(project.getWorkItemTypeEnum()).thenReturn(typesEnumeration);

        ITypeOpt typeOption = mock(ITypeOpt.class);
        lenient().when(typeOption.getId()).thenReturn("requirement");
        when(typesEnumeration.wrapOption(anyString())).thenReturn(typeOption);
        when(typeOption.isPhantom()).thenReturn(false);

        try (final MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            executor.when(() -> TransactionalExecutor.executeInWriteTransaction(any())).thenAnswer(invocation -> {
                RunnableInWriteTransaction runnable = invocation.getArgument(0);
                return runnable.run(mock(WriteTransaction.class));
            });

            IWorkItem workItem = mock(IWorkItem.class);
            when(workItem.getId()).thenReturn("testId");
            when(workItem.getValue("id")).thenReturn("testId");
            when(workItem.getValue("title")).thenReturn("b1");
            when(workItem.getProjectId()).thenReturn("testId");

            IPObjectList queryResult = mock(IPObjectList.class);
            when(queryResult.stream()).thenAnswer(invocationOnMock -> Stream.of(workItem));
            when(trackerService.queryWorkItems(anyString(), anyString())).thenReturn(queryResult);

            IPrototype prototype = mock(IPrototype.class);
            when(prototype.isKeyDefined(any())).thenReturn(true);
            when(workItem.getPrototype()).thenReturn(prototype);

            lenient().when(dataService.getPrototype(anyString())).thenReturn(prototype);

            Map<String, Object> mapOne = new HashMap<>(); // imported id cell has wrong value
            mapOne.put("A", "a1");
            mapOne.put("B", "b1");
            parsedData.add(mapOne);

            IWorkItem createdWorkItem = mock(IWorkItem.class);
            when(createdWorkItem.getProjectId()).thenReturn("test");
            when(trackerService.createWorkItem(any())).thenReturn(createdWorkItem);

            when(createdWorkItem.getId()).thenReturn("testId");
            when(createdWorkItem.getPrototype()).thenReturn(prototype);
            ICustomField customField = mock(ICustomField.class);
            lenient().when(createdWorkItem.getCustomFieldPrototype(any())).thenReturn(customField);

            // test importing wi with id but not using id as link column
            mockSettingsForIdImport(false);
            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                    () -> new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]),
                    "Expected IllegalArgumentException thrown, but it didn't");
            assertEquals("WorkItem id can only be imported if it is used as Link Column.", exception.getMessage());

            mockSettingsForIdImport(true);
            ImportResult result = new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            assertTrue(result.getUpdatedIds().isEmpty());
            assertTrue(result.getCreatedIds().isEmpty());
            assertTrue(result.getUnchangedIds().isEmpty());
            assertEquals(List.of("a1"), result.getSkippedIds());
            assertTrue(result.getLog().contains("a1: no work item found by ID 'a1'. Since the 'id' is used as the 'Link Column', new work item creation is impossible"));

            Map<String, Object> mapTwo = new HashMap<>(); // imported id cell is empty
            mapTwo.put("A", "");
            mapTwo.put("B", "b1");
            parsedData.clear();
            parsedData.add(mapTwo);

            // test importing wi with id as link column but imported wi has empty id field
            result = new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            assertTrue(result.getUpdatedIds().isEmpty());
            assertTrue(result.getSkippedIds().isEmpty());
            assertTrue(result.getUnchangedIds().isEmpty());
            assertEquals(List.of("testId"), result.getCreatedIds());
            assertTrue(result.getLog().contains("new work item 'testId' is being created"));

            // same using null
            mapTwo.put("A", null);
            result = new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            assertTrue(result.getLog().contains("new work item 'testId' is being created"));

            // or empty trimmed string
            mapTwo.put("A", "     ");
            result = new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            assertTrue(result.getLog().contains("new work item 'testId' is being created"));

            Map<String, Object> mapThree = new HashMap<>(); // imported id cell has valid value (and title cell has new value)
            mapThree.put("A", "testId");
            mapThree.put("B", "newTitle");
            parsedData.clear();
            parsedData.add(mapThree);

            // test importing wi with id as link column and imported wi has same id as existing wi
            result = new ImportService(polarionServiceExt).processFile(TEST_PROJECT_ID, "testMapping", new byte[0]);
            assertTrue(result.getUpdatedIds().isEmpty());
            assertTrue(result.getCreatedIds().isEmpty());
            assertEquals(List.of("testId"), result.getUnchangedIds());
            assertTrue(result.getSkippedIds().isEmpty());
            assertTrue(result.getLog().contains("testId: no changes were made to 'testId'"));
        }
    }

    @Test
    void testPrepareValue() {
        ImportService service = new ImportService(mock(PolarionServiceExt.class));

        FieldMetadata stringMetadata = FieldMetadata.builder().id("fieldId").type(FieldType.STRING.getType()).build();
        assertEquals("aaa\nbbb", service.prepareValue("aaa\nbbb", stringMetadata));

        // in case of rich text some characters must be converted to their HTML equivalents
        FieldMetadata richMetadata = FieldMetadata.builder().id("fieldId").type(FieldType.RICH.getType()).custom(true).build();
        assertEquals(Text.html("aaa<br/>bbb"), service.prepareValue("aaa\nbbb", richMetadata));
        assertEquals(Text.html("aaa&nbsp;&nbsp;&nbsp;&nbsp;bbb"), service.prepareValue("aaa\tbbb", richMetadata));
        assertEquals(Text.html("&lt;tag&gt;&amp;"), service.prepareValue("<tag>&", richMetadata));

        // a built-in Text field like 'description' declares no 'html' subtype, but Polarion still treats it as rich text
        FieldMetadata descriptionMetadata = FieldMetadata.builder().id("description").type(FieldType.TEXT.getType()).custom(false).build();
        assertEquals(Text.html("aaa<br/>bbb"), service.prepareValue("aaa\nbbb", descriptionMetadata));

        // a custom Text field without the 'html' subtype stays plain text
        FieldMetadata customTextMetadata = FieldMetadata.builder().id("fieldId").type(FieldType.TEXT.getType()).custom(true).build();
        assertEquals(Text.plain("aaa\nbbb"), service.prepareValue("aaa\nbbb", customTextMetadata));

        // non-string values are left to the converters of the generic extension
        assertEquals(42d, service.prepareValue(42d, descriptionMetadata));
        assertNull(service.prepareValue(null, descriptionMetadata));
    }

    @Test
    void testEnsureValidValue() {
        ImportService service = new ImportService(mock(PolarionServiceExt.class));

        FieldMetadata metadata = mock(FieldMetadata.class);
        when(metadata.getType()).thenReturn(FieldType.BOOLEAN.getType());

        assertTrue(service.ensureValidValue("true", metadata));
        assertTrue(service.ensureValidValue("True", metadata));
        assertTrue(service.ensureValidValue("FALSE", metadata));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> service.ensureValidValue("FALSE ", metadata));
        assertEquals("'FALSE ' isn't a valid boolean value", exception.getMessage());

        exception = assertThrows(IllegalArgumentException.class, () -> service.ensureValidValue(42, metadata));
        assertEquals("'42' isn't a valid boolean value", exception.getMessage());

        exception = assertThrows(IllegalArgumentException.class, () -> service.ensureValidValue(null, metadata));
        assertEquals("'' isn't a valid boolean value", exception.getMessage());
    }

    @Test
    void testGetFieldMetadataForField() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> service.getFieldMetadataForField(Set.of(), "unknownFieldId"));
        assertEquals("The field with ID 'unknownFieldId' was not found in the current WorkItem configuration." +
                " Please check your configuration to ensure the field exists and verify that your import data matches the correct WorkItem type.", exception.getMessage());
    }

    @Test
    void testFillWorkItemFields() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        FieldMetadata titleField = FieldMetadata.builder().id("title").type(FieldType.STRING.getType()).build();
        FieldMetadata priorityField = FieldMetadata.builder().id("priority").type(FieldType.STRING.getType()).build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(titleField, priorityField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("requirement");
        when(workItem.getType()).thenReturn(typeOpt);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "title", "B", "priority"))
                .stepsMapping(Map.of())
                .enumsMapping(Map.of("priority", Map.of("high", "High")))
                .overwriteWithEmpty(true)
                .build();

        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "Test Title");
        mappingRecord.put("B", "High");
        mappingRecord.put("C", "unmapped");

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        // title: normal mapping, no option mapping → value unchanged
        verify(polarionService).setFieldValue(eq(workItem), eq("title"), eq("Test Title"), any());
        // priority: option mapped from "High" to "high"
        verify(polarionService).setFieldValue(eq(workItem), eq("priority"), eq("high"), any());
        // column C has no mapping and no prefix → skipped, so exactly 2 calls total
        verify(polarionService, times(2)).setFieldValue(any(IWorkItem.class), anyString(), any(), any());
    }

    @Test
    void testFillWorkItemFieldsWritesOneColumnIntoSeveralFields() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        FieldMetadata statusField = FieldMetadata.builder().id("status").type(FieldType.STRING.getType()).build();
        FieldMetadata fleetStatusField = FieldMetadata.builder().id("fleetStatus").type(FieldType.STRING.getType()).build();
        FieldMetadata commentField = FieldMetadata.builder().id("comment").type(FieldType.STRING.getType()).build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(statusField, fleetStatusField, commentField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("requirement");
        when(workItem.getType()).thenReturn(typeOpt);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "status, fleetStatus", "B", "comment"))
                .stepsMapping(Map.of())
                .enumsMapping(Map.of("status", Map.of("open", "Open")))
                .overwriteWithEmpty(true)
                .build();

        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "Open");
        mappingRecord.put("B", "Some comment");

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        // each field of the column applies its own options mapping
        verify(polarionService).setFieldValue(eq(workItem), eq("status"), eq("open"), any());
        verify(polarionService).setFieldValue(eq(workItem), eq("fleetStatus"), eq("Open"), any());
        verify(polarionService).setFieldValue(eq(workItem), eq("comment"), eq("Some comment"), any());
        verify(polarionService, times(3)).setFieldValue(any(IWorkItem.class), anyString(), any(), any());
    }

    @Test
    void testGetLinkColumnFieldId() {
        ExcelSheetMappingSettingsModel single = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "externalId", "B", "status,fleetStatus"))
                .linkColumn("A")
                .build();
        assertEquals("externalId", ImportService.getLinkColumnFieldId(single));

        ExcelSheetMappingSettingsModel unmapped = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "externalId"))
                .linkColumn("C")
                .build();
        assertNull(ImportService.getLinkColumnFieldId(unmapped));

        ExcelSheetMappingSettingsModel several = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "externalId", "B", "status,fleetStatus"))
                .linkColumn("B")
                .build();
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> ImportService.getLinkColumnFieldId(several));
        assertEquals("Link column 'B' must be mapped to one field, but it is mapped to: status, fleetStatus", exception.getMessage());
    }

    @Test
    void testImportFailsWhenLinkColumnIsMappedToSeveralFields() {
        parsedData.add(new HashMap<>(Map.of("A", "a1")));
        when(mockedSettings.getLinkColumn()).thenReturn("A");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "excelId,title"));

        try (MockedStatic<TransactionalExecutor> executor = mockStatic(TransactionalExecutor.class)) {
            ImportService importService = new ImportService(polarionServiceWithProject());
            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> importService.processFile(TEST_PROJECT_ID, "testMapping", new byte[0]));
            assertEquals("Link column 'A' must be mapped to one field, but it is mapped to: excelId, title", exception.getMessage());
            executor.verifyNoInteractions();
        }
    }

    @Test
    void testFillWorkItemFieldsWritesDescriptionAsHtml() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        // 'description' is a built-in Text field: its type carries no 'html' subtype, yet Polarion stores it as HTML
        FieldMetadata descriptionField = FieldMetadata.builder().id("description").type(FieldType.TEXT.getType()).custom(false).build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(descriptionField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("requirement");
        when(workItem.getType()).thenReturn(typeOpt);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "description"))
                .stepsMapping(Map.of())
                .overwriteWithEmpty(true)
                .build();

        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "line1\nline2");

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        verify(polarionService).setFieldValue(eq(workItem), eq("description"), eq(Text.html("line1<br/>line2")), any());

        // the same value again must not be written a second time, it would only increment the work item revision
        clearInvocations(polarionService);
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(descriptionField));
        when(polarionService.getFieldValue(workItem, "description")).thenReturn(Text.html("line1<br/>line2"));

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        verify(polarionService, never()).setFieldValue(any(IWorkItem.class), anyString(), any(), any());
    }

    @Test
    void testFillWorkItemFieldsWithLinkedWorkItems() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        FieldMetadata linkedField = FieldMetadata.builder().id("linkedWorkItems").type(FieldType.LIST.getType()).build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(linkedField));

        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("requirement");
        when(workItem.getType()).thenReturn(typeOpt);

        LinkInfo newLink = new LinkInfo("relates_to", "elibrary", "EL-123", false);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("relates_to:elibrary/EL-123"), any(IWorkItem.class))).thenReturn(List.of(newLink));

            when(polarionService.getFieldValue(workItem, "linkedWorkItems")).thenReturn("existingLinks");
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(Collections.emptyList());
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(Collections.emptyList());

            ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                    .columnsMapping(Map.of("A", "linkedWorkItems"))
                    .stepsMapping(Map.of())
                    .overwriteWithEmpty(true)
                    .build();

            Map<String, Object> mappingRecord = new HashMap<>();
            mappingRecord.put("A", "relates_to:elibrary/EL-123");

            service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

            // linkedWorkItems should go through setLinkedWorkItems, not setFieldValue
            verify(polarionService, never()).setFieldValue(any(IWorkItem.class), anyString(), any(), any());
            verify(workItem, times(1)).addLinkedItem(any(), any(), isNull(), anyBoolean());
        }
    }

    @Test
    @SuppressWarnings("rawtypes")
    void testFillWorkItemFieldsWithHyperlinks() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        FieldMetadata hyperlinksField = FieldMetadata.builder().id("hyperlinks").type(FieldType.LIST.getType()).build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(hyperlinksField));

        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("requirement");
        when(workItem.getType()).thenReturn(typeOpt);

        // an outdated hyperlink is present, it must be dropped before the imported one is added
        IHyperlinkStruct outdatedHyperlink = mock(IHyperlinkStruct.class);
        when(outdatedHyperlink.getUri()).thenReturn("https://outdated.com");
        java.util.Collection existingHyperlinks = new ArrayList<>(List.of(outdatedHyperlink));
        when(workItem.getHyperlinks()).thenReturn(existingHyperlinks);

        IHyperlinkRoleOpt roleEnum = mock(IHyperlinkRoleOpt.class);
        when(workItem.getProject().getHyperlinkRoleEnum().wrapOption("ref_ext")).thenReturn(roleEnum);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "hyperlinks"))
                .stepsMapping(Map.of())
                .overwriteWithEmpty(true)
                .build();

        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "My Link;ref_ext;https://example.com");

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        // hyperlinks go through addHyperlinks, not setFieldValue
        verify(polarionService, never()).setFieldValue(any(IWorkItem.class), anyString(), any(), any());
        verify(workItem).addHyperlink("https://example.com", roleEnum, "My Link");
        assertTrue(existingHyperlinks.isEmpty());
    }

    @Test
    void testFillWorkItemFieldsNullTypeAndTestStepsPrefix() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        FieldMetadata stepsField = FieldMetadata.builder().id("mySteps").type(FieldType.STRING.getType()).build();
        when(polarionService.getWorkItemsFields("projectId", "")).thenReturn(Set.of(stepsField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        // workItem.getType() returns null by default → getWorkItemsFields called with ""

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of())
                .stepsMapping(Map.of())
                .overwriteWithEmpty(true)
                .build();

        // Key with testSteps| prefix, not present in columnsMapping → fieldId extracted from prefix
        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("testSteps|mySteps", "stepsData");

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        verify(polarionService).getWorkItemsFields("projectId", "");
        verify(polarionService).setFieldValue(eq(workItem), eq("mySteps"), eq("stepsData"), any());
    }

    @Test
    void testFillWorkItemFieldsWithConstructTestSteps() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ITrackerService trackerService = mock(ITrackerService.class, RETURNS_DEEP_STUBS);
        when(polarionService.getTrackerService()).thenReturn(trackerService);
        ImportService service = new ImportService(polarionService);

        FieldMetadata titleField = FieldMetadata.builder().id("title").type(FieldType.STRING.getType()).build();
        // stepsField must have options matching the mapping keys so validation passes
        FieldMetadata stepsField = FieldMetadata.builder().id("testSteps").type(FieldType.STRING.getType())
                .options(new LinkedHashSet<>(List.of(new Option("step", "Step", null), new Option("expectedResult", "Expected Result", null))))
                .build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(titleField, stepsField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("requirement");
        when(workItem.getType()).thenReturn(typeOpt);

        IStructure mockStructure = mock(IStructure.class);
        when(trackerService.getDataService().createStructureForTypeId(any(), eq(TestSteps.STRUCTURE_ID), any())).thenReturn(mockStructure);

        Map<String, Map<String, String>> stepsMapping = new HashMap<>();
        Map<String, String> stepFields = new HashMap<>();
        stepFields.put("step", "B");
        stepFields.put("expectedResult", "C");
        stepsMapping.put("testSteps", stepFields);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "title"))
                .stepsMapping(stepsMapping)
                .overwriteWithEmpty(true)
                .build();

        // dataMap: columns B and C contain lists of step data
        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "Test Title");
        mappingRecord.put("B", List.of("step1", "step2"));
        mappingRecord.put("C", List.of("result1", "result2"));

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        // constructTestStepsFields should have called createStructureForTypeId
        verify(trackerService.getDataService()).createStructureForTypeId(eq(workItem), eq(TestSteps.STRUCTURE_ID), any());
        // title field should still be set via normal mapping
        verify(polarionService).setFieldValue(eq(workItem), eq("title"), eq("Test Title"), any());
        // The constructed structure is placed with key "testSteps|testSteps" which gets resolved to fieldId "testSteps"
        verify(polarionService).setFieldValue(eq(workItem), eq("testSteps"), eq(mockStructure), any());
    }

    @Test
    void testFillWorkItemFieldsWithConstructTestStepsSingleRow() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ITrackerService trackerService = mock(ITrackerService.class, RETURNS_DEEP_STUBS);
        when(polarionService.getTrackerService()).thenReturn(trackerService);
        ImportService service = new ImportService(polarionService);

        FieldMetadata titleField = FieldMetadata.builder().id("title").type(FieldType.STRING.getType()).build();
        FieldMetadata stepsField = FieldMetadata.builder().id("testSteps").type(FieldType.STRING.getType())
                .options(new LinkedHashSet<>(List.of(new Option("step", "Step", null), new Option("expectedResult", "Expected Result", null))))
                .build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(titleField, stepsField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("requirement");
        when(workItem.getType()).thenReturn(typeOpt);

        IStructure mockStructure = mock(IStructure.class);
        when(trackerService.getDataService().createStructureForTypeId(any(), eq(TestSteps.STRUCTURE_ID), any())).thenReturn(mockStructure);

        Map<String, Map<String, String>> stepsMapping = new HashMap<>();
        Map<String, String> stepFields = new HashMap<>();
        stepFields.put("step", "B");
        stepFields.put("expectedResult", "C");
        stepsMapping.put("testSteps", stepFields);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "title"))
                .stepsMapping(stepsMapping)
                .overwriteWithEmpty(true)
                .build();

        // Single-row table: values are plain strings, not lists
        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "Test Title");
        mappingRecord.put("B", "singleStep");
        mappingRecord.put("C", "singleResult");

        service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField");

        verify(trackerService.getDataService()).createStructureForTypeId(eq(workItem), eq(TestSteps.STRUCTURE_ID), any());
        verify(polarionService).setFieldValue(eq(workItem), eq("testSteps"), eq(mockStructure), any());
    }

    @Test
    void testFillWorkItemFieldsDoesNotMutateMappingRecord() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ITrackerService trackerService = mock(ITrackerService.class, RETURNS_DEEP_STUBS);
        when(polarionService.getTrackerService()).thenReturn(trackerService);
        ImportService service = new ImportService(polarionService);

        FieldMetadata titleField = FieldMetadata.builder().id("title").type(FieldType.STRING.getType()).build();
        FieldMetadata stepsField = FieldMetadata.builder().id("testSteps").type(FieldType.STRING.getType())
                .options(new LinkedHashSet<>(List.of(new Option("step", "Step", null), new Option("expectedResult", "Expected Result", null))))
                .build();
        when(polarionService.getWorkItemsFields("projectId", "requirement")).thenReturn(Set.of(titleField, stepsField));

        IStructure mockStructure = mock(IStructure.class);
        when(trackerService.getDataService().createStructureForTypeId(any(), eq(TestSteps.STRUCTURE_ID), any())).thenReturn(mockStructure);

        Map<String, Map<String, String>> stepsMapping = new HashMap<>();
        Map<String, String> stepFields = new HashMap<>();
        stepFields.put("step", "B");
        stepFields.put("expectedResult", "C");
        stepsMapping.put("testSteps", stepFields);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "title"))
                .stepsMapping(stepsMapping)
                .overwriteWithEmpty(true)
                .build();

        // Shared mappingRecord simulating multiple work items matching the same row
        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "Test Title");
        mappingRecord.put("B", List.of("step1", "step2"));
        mappingRecord.put("C", List.of("result1", "result2"));

        // First work item
        IWorkItem workItem1 = mock(IWorkItem.class);
        when(workItem1.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt1 = mock(ITypeOpt.class);
        when(typeOpt1.getId()).thenReturn("requirement");
        when(workItem1.getType()).thenReturn(typeOpt1);

        // Second work item
        IWorkItem workItem2 = mock(IWorkItem.class);
        when(workItem2.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt2 = mock(ITypeOpt.class);
        when(typeOpt2.getId()).thenReturn("requirement");
        when(workItem2.getType()).thenReturn(typeOpt2);

        // Call with same mappingRecord for both work items
        service.fillWorkItemFields(workItem1, mappingRecord, contextFor(model), "linkField");
        service.fillWorkItemFields(workItem2, mappingRecord, contextFor(model), "linkField");

        // Both work items should get the test steps structure
        verify(trackerService.getDataService()).createStructureForTypeId(eq(workItem1), eq(TestSteps.STRUCTURE_ID), any());
        verify(trackerService.getDataService()).createStructureForTypeId(eq(workItem2), eq(TestSteps.STRUCTURE_ID), any());
        verify(polarionService).setFieldValue(eq(workItem1), eq("testSteps"), eq(mockStructure), any());
        verify(polarionService).setFieldValue(eq(workItem2), eq("testSteps"), eq(mockStructure), any());
    }

    @Test
    void testConstructTestStepsFieldsThrowsOnUnknownField() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        FieldMetadata titleField = FieldMetadata.builder().id("title").type(FieldType.STRING.getType()).build();
        // No "testSteps" field in metadata → constructTestStepsFields should throw
        when(polarionService.getWorkItemsFields("projectId", "req")).thenReturn(Set.of(titleField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("req");
        when(workItem.getType()).thenReturn(typeOpt);

        Map<String, Map<String, String>> stepsMapping = new HashMap<>();
        stepsMapping.put("testSteps", Map.of("step", "B"));

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of("A", "title"))
                .stepsMapping(stepsMapping)
                .overwriteWithEmpty(true)
                .build();

        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("A", "Test Title");
        mappingRecord.put("B", List.of("step1"));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField"));
        assertTrue(exception.getMessage().contains("Test steps keys mismatch"));
    }

    @Test
    void testConstructTestStepsFieldsKeysMismatchFewerKeys() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        // Field options require "step" and "expectedResult", but mapping only provides "step"
        FieldMetadata stepsField = FieldMetadata.builder().id("testSteps").type(FieldType.STRING.getType())
                .options(new LinkedHashSet<>(List.of(new Option("step", "Step", null), new Option("expectedResult", "Expected Result", null))))
                .build();
        when(polarionService.getWorkItemsFields("projectId", "req")).thenReturn(Set.of(stepsField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("req");
        when(workItem.getType()).thenReturn(typeOpt);

        Map<String, Map<String, String>> stepsMapping = new HashMap<>();
        stepsMapping.put("testSteps", Map.of("step", "B"));

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of())
                .stepsMapping(stepsMapping)
                .overwriteWithEmpty(true)
                .build();

        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("B", List.of("step1"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField"));
        assertTrue(ex.getMessage().contains("testSteps"));
    }

    @Test
    void testConstructTestStepsFieldsKeysMismatchExtraKeys() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        // Field options only have "step", but mapping provides "step" and "extra"
        FieldMetadata stepsField = FieldMetadata.builder().id("testSteps").type(FieldType.STRING.getType())
                .options(new LinkedHashSet<>(List.of(new Option("step", "Step", null))))
                .build();
        when(polarionService.getWorkItemsFields("projectId", "req")).thenReturn(Set.of(stepsField));

        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getProjectId()).thenReturn("projectId");
        ITypeOpt typeOpt = mock(ITypeOpt.class);
        when(typeOpt.getId()).thenReturn("req");
        when(workItem.getType()).thenReturn(typeOpt);

        Map<String, Map<String, String>> stepsMapping = new HashMap<>();
        Map<String, String> stepFields = new HashMap<>();
        stepFields.put("step", "B");
        stepFields.put("extra", "C");
        stepsMapping.put("testSteps", stepFields);

        ExcelSheetMappingSettingsModel model = ExcelSheetMappingSettingsModel.builder()
                .columnsMapping(Map.of())
                .stepsMapping(stepsMapping)
                .overwriteWithEmpty(true)
                .build();

        Map<String, Object> mappingRecord = new HashMap<>();
        mappingRecord.put("B", List.of("step1"));
        mappingRecord.put("C", List.of("extra1"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.fillWorkItemFields(workItem, mappingRecord, contextFor(model), "linkField"));
        assertTrue(ex.getMessage().contains("testSteps"));
    }

    @Test
    void testSetLinkedWorkItemsNullValueWithUnlink() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        // set up an extra direct link that should be removed when unlinking
        ILinkedWorkItemStruct extraStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
        when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(List.of(extraStruct));
        when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(Collections.emptyList());

        // null value with unlinkExisting=true should remove all existing links without NPE
        service.setLinkedWorkItems(workItem, null, unlinkContext(true));

        verify(workItem, never()).addLinkedItem(any(), any(), isNull(), anyBoolean());
        verify(workItem, times(1)).removeLinkedItem(extraStruct.getLinkedItem(), extraStruct.getLinkRole());
    }

    @Test
    void testSetLinkedWorkItems() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        LinkInfo regularLink = new LinkInfo("relates_to", "elibrary", "EL-123", false);
        LinkInfo externalLink = new LinkInfo("relates_to", null, "someExternalUrl", true);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("expectedItems"), any(IWorkItem.class))).thenReturn(List.of(regularLink, externalLink));

            IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
            service.setLinkedWorkItems(workItem, "expectedItems", unlinkContext(false));

            verify(workItem, times(1)).addExternallyLinkedItem(any(), any());
            verify(workItem, times(1)).addLinkedItem(any(), any(), isNull(), anyBoolean());
            verify(workItem, never()).removeLinkedItem(any(), any());
            verify(workItem, never()).removeExternallyLinkedItem(any(), any());
        }
    }

    @Test
    void testSetLinkedWorkItemsWithUnlinkExistingDirect() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        LinkInfo regularLink = new LinkInfo("relates_to", "elibrary", "EL-123", false);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("expectedItems"), any(IWorkItem.class))).thenReturn(List.of(regularLink));

            IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

            // direct struct matching the kept link (regularLink) → should NOT be removed
            // also makes containedIn return true, so regularLink won't be added as new
            ILinkedWorkItemStruct keptStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(keptStruct.getLinkRole().getId()).thenReturn("relates_to");
            when(keptStruct.getLinkedItem().getProjectId()).thenReturn("elibrary");
            when(keptStruct.getLinkedItem().getId()).thenReturn("EL-123");

            // extra direct struct NOT matching any kept link (same role+project, different id) → should be removed
            ILinkedWorkItemStruct extraStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(extraStruct.getLinkRole().getId()).thenReturn("relates_to");
            when(extraStruct.getLinkedItem().getProjectId()).thenReturn("elibrary");
            when(extraStruct.getLinkedItem().getId()).thenReturn("EL-999");

            // extra direct struct with different roleId → covers roleId-mismatch branch
            ILinkedWorkItemStruct diffRoleStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(diffRoleStruct.getLinkRole().getId()).thenReturn("different_role");
            lenient().when(diffRoleStruct.getLinkedItem().getProjectId()).thenReturn("elibrary");
            lenient().when(diffRoleStruct.getLinkedItem().getId()).thenReturn("EL-123");

            // extra direct struct with matching roleId but different projectId → covers projectId-mismatch branch
            ILinkedWorkItemStruct diffProjectStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(diffProjectStruct.getLinkRole().getId()).thenReturn("relates_to");
            when(diffProjectStruct.getLinkedItem().getProjectId()).thenReturn("other_project");
            lenient().when(diffProjectStruct.getLinkedItem().getId()).thenReturn("EL-123");

            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(List.of(keptStruct, extraStruct, diffRoleStruct, diffProjectStruct));
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(Collections.emptyList());

            service.setLinkedWorkItems(workItem, "expectedItems", unlinkContext(true));

            // regularLink is already contained (matches keptStruct) so no addLinkedItem
            verify(workItem, never()).addLinkedItem(any(), any(), isNull(), anyBoolean());
            // extra structs should be removed, kept one should not
            verify(workItem, times(1)).removeLinkedItem(extraStruct.getLinkedItem(), extraStruct.getLinkRole());
            verify(workItem, times(1)).removeLinkedItem(diffRoleStruct.getLinkedItem(), diffRoleStruct.getLinkRole());
            verify(workItem, times(1)).removeLinkedItem(diffProjectStruct.getLinkedItem(), diffProjectStruct.getLinkRole());
            verify(workItem, never()).removeLinkedItem(keptStruct.getLinkedItem(), keptStruct.getLinkRole());
        }
    }

    @Test
    void testSetLinkedWorkItemsWithUnlinkExistingExternal() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        // include an external link to keep and a regular link
        LinkInfo keptExternalLink = new LinkInfo("ext_role", null, "http://external/kept", true);
        LinkInfo regularLink = new LinkInfo("relates_to", "elibrary", "EL-123", false);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("expectedItems"), any(IWorkItem.class))).thenReturn(List.of(keptExternalLink, regularLink));

            IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

            // no extra direct links
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(Collections.emptyList());

            // external struct matching the kept link → should NOT be removed
            // also makes keptExternalLink.containedIn return true
            IExternallyLinkedWorkItemStruct keptStruct = mock(IExternallyLinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(keptStruct.getLinkRole().getId()).thenReturn("ext_role");
            when(keptStruct.getLinkedWorkItemURI().getURI().toString()).thenReturn("http://external/kept");

            // extra external struct: same role but different URI → should be removed
            IExternallyLinkedWorkItemStruct extraStruct = mock(IExternallyLinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(extraStruct.getLinkRole().getId()).thenReturn("ext_role");
            when(extraStruct.getLinkedWorkItemURI().getURI().toString()).thenReturn("http://external/extra");

            // extra external struct with different roleId → covers roleId-mismatch branch
            IExternallyLinkedWorkItemStruct diffRoleExtStruct = mock(IExternallyLinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(diffRoleExtStruct.getLinkRole().getId()).thenReturn("different_role");
            lenient().when(diffRoleExtStruct.getLinkedWorkItemURI().getURI().toString()).thenReturn("http://external/other");

            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(List.of(keptStruct, extraStruct, diffRoleExtStruct));

            service.setLinkedWorkItems(workItem, "expectedItems", unlinkContext(true));

            // keptExternalLink is already contained (matches keptStruct), regularLink is new
            verify(workItem, never()).addExternallyLinkedItem(any(), any());
            verify(workItem, times(1)).addLinkedItem(any(), any(), isNull(), anyBoolean());
            // extra structs should be removed, kept one should not
            verify(workItem, times(1)).removeExternallyLinkedItem(extraStruct.getLinkedWorkItemURI().getURI(), extraStruct.getLinkRole());
            verify(workItem, times(1)).removeExternallyLinkedItem(diffRoleExtStruct.getLinkedWorkItemURI().getURI(), diffRoleExtStruct.getLinkRole());
            verify(workItem, never()).removeExternallyLinkedItem(keptStruct.getLinkedWorkItemURI().getURI(), keptStruct.getLinkRole());
        }
    }

    @Test
    void testSetLinkedWorkItemsSkipsAlreadyContainedLinks() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        LinkInfo alreadyContainedLink = mock(LinkInfo.class);
        when(alreadyContainedLink.containedIn(any())).thenReturn(true);
        LinkInfo newLink = new LinkInfo("relates_to", "elibrary", "EL-456", false);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("items"), any(IWorkItem.class))).thenReturn(List.of(alreadyContainedLink, newLink));

            IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

            service.setLinkedWorkItems(workItem, "items", unlinkContext(false));

            // only the new link should be added, the already contained one should be skipped
            verify(workItem, times(1)).addLinkedItem(any(), any(), isNull(), anyBoolean());
        }
    }

    @Test
    void testSetLinkedWorkItemsIgnoresFailedLinkWhenIgnoreUnknown() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        LinkInfo newLink = new LinkInfo("relates_to", "someProject", "SOME-123", false);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("items"), any(IWorkItem.class))).thenReturn(List.of(newLink));

            IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
            when(polarionService.getWorkItem("someProject", "SOME-123")).thenThrow(new RuntimeException("work item not found"));

            ImportService.ImportContext context = contextFor(ExcelSheetMappingSettingsModel.builder().ignoreUnknown(true).build());

            assertDoesNotThrow(() -> service.setLinkedWorkItems(workItem, "items", context));
            verify(workItem, never()).addLinkedItem(any(), any(), any(), anyBoolean());
            assertTrue(context.logs.stream().anyMatch(log -> log.contains("SOME-123") && log.contains("Skipping this link")));
        }
    }

    @Test
    void testSetLinkedWorkItemsIgnoresFailedLinkLogsNullRoleWhenRoleEnumIsNull() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        LinkInfo newLink = new LinkInfo("relates_to", "someProject", "SOME-123", false);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("items"), any(IWorkItem.class))).thenReturn(List.of(newLink));

            IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
            when(workItem.getId()).thenReturn("PARENT-1");
            // workItem.getType() returns ITypeOpt (extends IEnumOption, not IPObject), so the production call
            // resolves to wrapOption(String, Object). any(Object.class) forces the matcher to that overload
            // a bare any() would let the compiler pick the more-specific wrapOption(String, IPObject) and the stub would never fire.
            when(workItem.getProject().getWorkItemLinkRoleEnum().wrapOption(anyString(), any(Object.class))).thenReturn(null);
            when(polarionService.getWorkItem("someProject", "SOME-123")).thenThrow(new RuntimeException("work item not found"));

            ImportService.ImportContext context = contextFor(ExcelSheetMappingSettingsModel.builder().ignoreUnknown(true).build());

            assertDoesNotThrow(() -> service.setLinkedWorkItems(workItem, "items", context));
            assertTrue(context.logs.stream().anyMatch(log -> log.contains("by 'null' role") && log.contains("Skipping this link")));
        }
    }

    @Test
    void testSetLinkedWorkItemsRethrowsFailedLinkWhenNotIgnoreUnknown() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        LinkInfo newLink = new LinkInfo("relates_to", "someProject", "SOME-123", false);

        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("items"), any(IWorkItem.class))).thenReturn(List.of(newLink));

            IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
            when(polarionService.getWorkItem("someProject", "SOME-123")).thenThrow(new RuntimeException("work item not found"));

            ImportService.ImportContext context = contextFor(ExcelSheetMappingSettingsModel.builder().ignoreUnknown(false).build());

            assertThrows(RuntimeException.class, () -> service.setLinkedWorkItems(workItem, "items", context));
        }
    }

    @Test
    void testExistingValueDiffers() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class);

        FieldMetadata stringMetadata = FieldMetadata.builder().id("fieldId").type(FieldType.STRING.getType()).build();

        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn(null);
        assertFalse(service.existingValueDiffers(workItem, "fieldId", null, stringMetadata, false));
        assertTrue(service.existingValueDiffers(workItem, "fieldId", "someValue", stringMetadata, false));
        assertTrue(service.existingValueDiffers(workItem, "fieldId", "", stringMetadata, false));

        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn("");
        assertTrue(service.existingValueDiffers(workItem, "fieldId", null, stringMetadata, false));

        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn("someValue");
        assertFalse(service.existingValueDiffers(workItem, "fieldId", "someValue", stringMetadata, false));

        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn("someValue");
        assertTrue(service.existingValueDiffers(workItem, "fieldId", "someValue ", stringMetadata, false));

        FieldMetadata booleanMetadata = FieldMetadata.builder().id("fieldId").type(FieldType.BOOLEAN.getType()).build();
        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn(null);
        assertFalse(service.existingValueDiffers(workItem, "fieldId", null, booleanMetadata, false));
        assertFalse(service.existingValueDiffers(workItem, "fieldId", "someValue", booleanMetadata, false)); // unrealistic scenario
        assertFalse(service.existingValueDiffers(workItem, "fieldId", "", booleanMetadata, false)); // unrealistic scenario

        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn(false);
        assertTrue(service.existingValueDiffers(workItem, "fieldId", "true", booleanMetadata, false));
        assertFalse(service.existingValueDiffers(workItem, "fieldId", null, booleanMetadata, false));
        assertFalse(service.existingValueDiffers(workItem, "fieldId", "FALSE", booleanMetadata, false));

        // boolean fields can hold null values, they are treated as having 'false' value
        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn(null);
        assertTrue(service.existingValueDiffers(workItem, "fieldId", "true", booleanMetadata, false));
        assertFalse(service.existingValueDiffers(workItem, "fieldId", "false", booleanMetadata, false));

        FieldMetadata floatMetadata = FieldMetadata.builder().id("fieldId").type(FieldType.FLOAT.getType()).build();
        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn(null);
        assertFalse(service.existingValueDiffers(workItem, "fieldId", null, floatMetadata, false));
        assertTrue(service.existingValueDiffers(workItem, "fieldId", 0f, floatMetadata, false));

        when(polarionService.getFieldValue(workItem, "fieldId")).thenReturn(42f);
        assertFalse(service.existingValueDiffers(workItem, "fieldId", "42.0", floatMetadata, false));
        assertTrue(service.existingValueDiffers(workItem, "fieldId", "42", floatMetadata, false));
        assertTrue(service.existingValueDiffers(workItem, "fieldId", null, floatMetadata, false));

        // text fields are compared as Text instances, otherwise an unchanged value would be rewritten on every import
        FieldMetadata descriptionMetadata = FieldMetadata.builder().id("description").type(FieldType.TEXT.getType()).build();
        when(polarionService.getFieldValue(workItem, "description")).thenReturn(Text.html("aaa<br/>bbb"));
        assertFalse(service.existingValueDiffers(workItem, "description", Text.html("aaa<br/>bbb"), descriptionMetadata, false));
        assertTrue(service.existingValueDiffers(workItem, "description", Text.html("aaa<br/>ccc"), descriptionMetadata, false));
        assertTrue(service.existingValueDiffers(workItem, "description", Text.plain("aaa<br/>bbb"), descriptionMetadata, false));
    }

    @Test
    void testExistingValueDiffersForLinkedWorkItems() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class);

        FieldMetadata linkedMetadata = FieldMetadata.builder().id("linkedWorkItems").type(FieldType.LIST.getType()).build();
        LinkInfo link1 = mock(LinkInfo.class);
        when(link1.containedIn(workItem)).thenReturn(true);
        lenient().when(link1.isExternal()).thenReturn(false);
        lenient().when(link1.getRoleId()).thenReturn("relates_to");
        lenient().when(link1.getProjectId()).thenReturn("elibrary");
        lenient().when(link1.getWorkItemId()).thenReturn("EL-1");
        LinkInfo link2 = mock(LinkInfo.class);
        when(link2.containedIn(workItem)).thenReturn(false);
        try (MockedStatic<LinkInfo> linkInfoMockedStatic = mockStatic(LinkInfo.class)) {
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("EL-1"), any(IWorkItem.class))).thenReturn(List.of(link1));
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("EL-2"), any(IWorkItem.class))).thenReturn(List.of(link2));
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("EL-1,EL-2"), any(IWorkItem.class))).thenReturn(List.of(link1, link2));

            // non-string value should throw
            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> service.existingValueDiffers(workItem, "linkedWorkItems", 42, linkedMetadata, false));
            assertEquals("linkedWorkItems can be set using string value only", exception.getMessage());

            // all links already exist, unlinkExisting=false → no diff
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-1", linkedMetadata, false));
            // link2 not contained → diff
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-2", linkedMetadata, false));
            // mix of existing and new → diff
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-1,EL-2", linkedMetadata, false));

            // all links already exist, unlinkExisting=true but no extra items → no diff
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(Collections.emptyList());
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(Collections.emptyList());
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-1", linkedMetadata, true));

            // all links already exist, unlinkExisting=true, extra direct items exist (different workItemId) → diff
            ILinkedWorkItemStruct extraStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(extraStruct.getLinkRole().getId()).thenReturn("relates_to");
            when(extraStruct.getLinkedItem().getProjectId()).thenReturn("elibrary");
            when(extraStruct.getLinkedItem().getId()).thenReturn("EL-999");
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(List.of(extraStruct));
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-1", linkedMetadata, true));

            // same scenario but unlinkExisting=false → no diff (extra items ignored)
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-1", linkedMetadata, false));

            // null value with null existingValue → early return false (both null)
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", null, linkedMetadata, false));
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", null, linkedMetadata, true));

            // null newValue with non-null existingValue → enters linked work items branch
            when(polarionService.getFieldValue(workItem, "linkedWorkItems")).thenReturn("someExistingLinks");

            // null newValue, unlinkExisting=false → linksToInsert is empty, no unlink check → false
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(Collections.emptyList());
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(Collections.emptyList());
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", null, linkedMetadata, false));

            // null newValue, unlinkExisting=true, no extra items → false
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", null, linkedMetadata, true));

            // null newValue, unlinkExisting=true, extra direct items exist → true
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(List.of(extraStruct));
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", null, linkedMetadata, true));

            // null newValue, unlinkExisting=false, extra direct items exist → false (unlink not requested)
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", null, linkedMetadata, false));

            // all links contained, unlinkExisting=true, extra external items exist → true
            IExternallyLinkedWorkItemStruct extraExternalStruct = mock(IExternallyLinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(List.of(extraExternalStruct));
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-1", linkedMetadata, true));

            // same but unlinkExisting=false → false (extra external items ignored)
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", "EL-1", linkedMetadata, false));

            // test hasExistingExtraItems with external link in linksToInsert to cover URI comparison (line 254)
            LinkInfo extLink = mock(LinkInfo.class);
            when(extLink.containedIn(workItem)).thenReturn(true);
            when(extLink.isExternal()).thenReturn(true);
            when(extLink.getRoleId()).thenReturn("ext_role");
            when(extLink.getWorkItemId()).thenReturn("http://external/kept");
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("EXT-1"), any(IWorkItem.class))).thenReturn(List.of(extLink));

            // external struct matching extLink → not extra
            IExternallyLinkedWorkItemStruct matchingExtStruct = mock(IExternallyLinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(matchingExtStruct.getLinkRole().getId()).thenReturn("ext_role");
            when(matchingExtStruct.getLinkedWorkItemURI().getURI().toString()).thenReturn("http://external/kept");

            // matching direct struct for link1 → not extra
            ILinkedWorkItemStruct matchingDirectStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(matchingDirectStruct.getLinkRole().getId()).thenReturn("relates_to");
            when(matchingDirectStruct.getLinkedItem().getProjectId()).thenReturn("elibrary");
            when(matchingDirectStruct.getLinkedItem().getId()).thenReturn("EL-1");

            // no extra items at all → no diff
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(List.of(matchingExtStruct));
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(List.of(matchingDirectStruct));
            linkInfoMockedStatic.when(() -> LinkInfo.fromString(eq("EXT-1,EL-1"), any(IWorkItem.class))).thenReturn(List.of(extLink, link1));
            assertFalse(service.existingValueDiffers(workItem, "linkedWorkItems", "EXT-1,EL-1", linkedMetadata, true));

            // add an extra external struct with same role but different URI → diff
            IExternallyLinkedWorkItemStruct extraExtStruct = mock(IExternallyLinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(extraExtStruct.getLinkRole().getId()).thenReturn("ext_role");
            when(extraExtStruct.getLinkedWorkItemURI().getURI().toString()).thenReturn("http://external/extra");
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(List.of(matchingExtStruct, extraExtStruct));
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EXT-1,EL-1", linkedMetadata, true));

            // extra external struct with different roleId → covers roleId-mismatch branch in hasExistingExtraItems
            IExternallyLinkedWorkItemStruct diffRoleExtStruct = mock(IExternallyLinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(diffRoleExtStruct.getLinkRole().getId()).thenReturn("different_role");
            lenient().when(diffRoleExtStruct.getLinkedWorkItemURI().getURI().toString()).thenReturn("http://external/other");
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(List.of(matchingExtStruct, diffRoleExtStruct));
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EXT-1,EL-1", linkedMetadata, true));

            // extra direct struct with different roleId → covers roleId-mismatch branch for direct links
            ILinkedWorkItemStruct diffRoleDirectStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(diffRoleDirectStruct.getLinkRole().getId()).thenReturn("different_role");
            lenient().when(diffRoleDirectStruct.getLinkedItem().getProjectId()).thenReturn("elibrary");
            lenient().when(diffRoleDirectStruct.getLinkedItem().getId()).thenReturn("EL-1");
            when(workItem.getExternallyLinkedWorkItemsStructs()).thenReturn(List.of(matchingExtStruct));
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(List.of(matchingDirectStruct, diffRoleDirectStruct));
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EXT-1,EL-1", linkedMetadata, true));

            // extra direct struct with matching roleId but different projectId → covers projectId-mismatch branch
            ILinkedWorkItemStruct diffProjectDirectStruct = mock(ILinkedWorkItemStruct.class, RETURNS_DEEP_STUBS);
            when(diffProjectDirectStruct.getLinkRole().getId()).thenReturn("relates_to");
            when(diffProjectDirectStruct.getLinkedItem().getProjectId()).thenReturn("other_project");
            lenient().when(diffProjectDirectStruct.getLinkedItem().getId()).thenReturn("EL-1");
            when(workItem.getLinkedWorkItemsStructsDirect()).thenReturn(List.of(matchingDirectStruct, diffProjectDirectStruct));
            assertTrue(service.existingValueDiffers(workItem, "linkedWorkItems", "EXT-1,EL-1", linkedMetadata, true));
        }
    }

    @Test
    void testFindWorkItemByFieldValue() {
        Predicate<IWorkItem> predicate = ImportService.findWorkItemByFieldValue("someFieldId", "someValue");
        IWorkItem workItem = mock(IWorkItem.class);
        when(workItem.getValue("someFieldId")).thenReturn("someValue");
        assertTrue(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn("");
        assertFalse(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn(null);
        assertFalse(predicate.test(workItem));

        predicate = ImportService.findWorkItemByFieldValue("someFieldId", null);
        when(workItem.getValue("someFieldId")).thenReturn("someValue");
        assertFalse(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn("");
        assertFalse(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn(null);
        assertTrue(predicate.test(workItem));
    }

    @Test
    void testFindWorkItemByFieldValueUnwrapsTextField() {
        IWorkItem workItem = mock(IWorkItem.class);

        Predicate<IWorkItem> predicate = ImportService.findWorkItemByFieldValue("someFieldId", "someValue");
        when(workItem.getValue("someFieldId")).thenReturn(Text.plain("someValue"));
        assertTrue(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn(Text.plain("otherValue"));
        assertFalse(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn(Text.html("someValue"));
        assertTrue(predicate.test(workItem));
    }

    @Test
    void testFindWorkItemByFieldValueLooseCrossTypeCompare() {
        IWorkItem workItem = mock(IWorkItem.class);

        // non-String field vs String value: toString-based match
        Predicate<IWorkItem> predicate = ImportService.findWorkItemByFieldValue("someFieldId", "5");
        when(workItem.getValue("someFieldId")).thenReturn(5);
        assertTrue(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn(6);
        assertFalse(predicate.test(workItem));

        // String field vs non-String value: toString-based match
        predicate = ImportService.findWorkItemByFieldValue("someFieldId", 5);
        when(workItem.getValue("someFieldId")).thenReturn("5");
        assertTrue(predicate.test(workItem));
        when(workItem.getValue("someFieldId")).thenReturn("6");
        assertFalse(predicate.test(workItem));

        // both non-String: equal via Objects.equals
        predicate = ImportService.findWorkItemByFieldValue("someFieldId", 5);
        when(workItem.getValue("someFieldId")).thenReturn(5);
        assertTrue(predicate.test(workItem));

        // both non-String, different concrete types but same toString
        predicate = ImportService.findWorkItemByFieldValue("someFieldId", 5L);
        when(workItem.getValue("someFieldId")).thenReturn(5);
        assertTrue(predicate.test(workItem));

        // both non-String and toString differs
        predicate = ImportService.findWorkItemByFieldValue("someFieldId", 5L);
        when(workItem.getValue("someFieldId")).thenReturn(6);
        assertFalse(predicate.test(workItem));
    }

    @Test
    void testAddHyperlinksNull() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class);

        // null and empty values should be no-ops
        service.addHyperlinks(workItem, null);
        service.addHyperlinks(workItem, "");
        service.addHyperlinks(workItem, "  ");

        verify(workItem, never()).addHyperlink(anyString(), any(), anyString());
    }

    @Test
    void testAddHyperlinksSingleEntry() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        IHyperlinkRoleOpt roleEnum = mock(IHyperlinkRoleOpt.class);
        when(workItem.getProject().getHyperlinkRoleEnum().wrapOption("ref_ext")).thenReturn(roleEnum);

        service.addHyperlinks(workItem, "My Link;ref_ext;https://example.com");

        verify(workItem).addHyperlink("https://example.com", roleEnum, "My Link");
    }

    @Test
    void testAddHyperlinksMultipleEntries() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        IHyperlinkRoleOpt role1 = mock(IHyperlinkRoleOpt.class);
        IHyperlinkRoleOpt role2 = mock(IHyperlinkRoleOpt.class);
        when(workItem.getProject().getHyperlinkRoleEnum().wrapOption("ref_ext")).thenReturn(role1);
        when(workItem.getProject().getHyperlinkRoleEnum().wrapOption("ref_int")).thenReturn(role2);

        service.addHyperlinks(workItem, "Link1;ref_ext;https://example.com\nLink2;ref_int;https://other.com");

        verify(workItem).addHyperlink("https://example.com", role1, "Link1");
        verify(workItem).addHyperlink("https://other.com", role2, "Link2");
    }

    @Test
    void testAddHyperlinksEmptyNameAndRole() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        service.addHyperlinks(workItem, ";;https://example.com");

        verify(workItem).addHyperlink("https://example.com", null, null);
    }

    @Test
    void testAddHyperlinksUriWithSemicolon() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        IHyperlinkRoleOpt roleEnum = mock(IHyperlinkRoleOpt.class);
        when(workItem.getProject().getHyperlinkRoleEnum().wrapOption("ref_ext")).thenReturn(roleEnum);

        service.addHyperlinks(workItem, "My Link;ref_ext;https://example.com/path;param=1");

        verify(workItem).addHyperlink("https://example.com/path;param=1", roleEnum, "My Link");
    }

    @Test
    void testAddHyperlinksInvalidFormat() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> service.addHyperlinks(workItem, "invalid-no-semicolons"));
        assertTrue(exception.getMessage().contains("Invalid hyperlink format"));
    }

    @Test
    void testAddHyperlinksSkipsBlankLines() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        IHyperlinkRoleOpt roleEnum = mock(IHyperlinkRoleOpt.class);
        when(workItem.getProject().getHyperlinkRoleEnum().wrapOption("ref_ext")).thenReturn(roleEnum);

        service.addHyperlinks(workItem, "Link;ref_ext;https://example.com\n\n  \n");

        verify(workItem, times(1)).addHyperlink("https://example.com", roleEnum, "Link");
    }

    @Test
    @SuppressWarnings({"rawtypes"})
    void testExistingValueDiffersForHyperlinks() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);
        IWorkItem workItem = mock(IWorkItem.class);

        FieldMetadata hyperlinksMetadata = FieldMetadata.builder().id("hyperlinks").type(FieldType.LIST.getType()).build();

        // both null → no diff
        when(polarionService.getFieldValue(workItem, "hyperlinks")).thenReturn(null);
        assertFalse(service.existingValueDiffers(workItem, "hyperlinks", null, hyperlinksMetadata, false));

        // no existing hyperlinks, new value provided → diff
        java.util.Collection emptyCollection = Collections.emptyList();
        when(workItem.getHyperlinks()).thenReturn(emptyCollection);
        when(polarionService.getFieldValue(workItem, "hyperlinks")).thenReturn(emptyCollection);
        assertTrue(service.existingValueDiffers(workItem, "hyperlinks", "Link;ref_ext;https://example.com", hyperlinksMetadata, false));

        // existing hyperlinks, null new value → diff
        IHyperlinkStruct existingHyperlink = mock(IHyperlinkStruct.class);
        when(existingHyperlink.getUri()).thenReturn("https://example.com");
        when(existingHyperlink.getTitle()).thenReturn("Link");
        IHyperlinkRoleOpt roleOpt = mock(IHyperlinkRoleOpt.class);
        when(roleOpt.getId()).thenReturn("ref_ext");
        when(existingHyperlink.getRole()).thenReturn(roleOpt);
        java.util.Collection singleCollection = List.of(existingHyperlink);
        when(workItem.getHyperlinks()).thenReturn(singleCollection);
        when(polarionService.getFieldValue(workItem, "hyperlinks")).thenReturn(singleCollection);
        assertTrue(service.existingValueDiffers(workItem, "hyperlinks", null, hyperlinksMetadata, false));

        // matching hyperlink → no diff
        assertFalse(service.existingValueDiffers(workItem, "hyperlinks", "Link;ref_ext;https://example.com", hyperlinksMetadata, false));

        // different URI → diff
        assertTrue(service.existingValueDiffers(workItem, "hyperlinks", "Link;ref_ext;https://other.com", hyperlinksMetadata, false));

        // different role → diff
        assertTrue(service.existingValueDiffers(workItem, "hyperlinks", "Link;other_role;https://example.com", hyperlinksMetadata, false));

        // different name → diff
        assertTrue(service.existingValueDiffers(workItem, "hyperlinks", "Other;ref_ext;https://example.com", hyperlinksMetadata, false));

        // different count → diff
        assertTrue(service.existingValueDiffers(workItem, "hyperlinks",
                "Link;ref_ext;https://example.com\nLink2;ref_ext;https://other.com", hyperlinksMetadata, false));

        // empty name and role in both existing and new → no diff
        IHyperlinkStruct noNameNoRole = mock(IHyperlinkStruct.class);
        when(noNameNoRole.getUri()).thenReturn("https://example.com");
        when(noNameNoRole.getTitle()).thenReturn(null);
        when(noNameNoRole.getRole()).thenReturn(null);
        when(workItem.getHyperlinks()).thenReturn(List.of(noNameNoRole));
        when(polarionService.getFieldValue(workItem, "hyperlinks")).thenReturn(List.of(noNameNoRole));
        assertFalse(service.existingValueDiffers(workItem, "hyperlinks", ";;https://example.com", hyperlinksMetadata, false));

        // duplicate hyperlinks (same uri/name/role appearing twice) → no diff when both sides match
        IHyperlinkStruct dup1 = mock(IHyperlinkStruct.class);
        when(dup1.getUri()).thenReturn("https://example.com");
        when(dup1.getTitle()).thenReturn("Link");
        when(dup1.getRole()).thenReturn(roleOpt);
        IHyperlinkStruct dup2 = mock(IHyperlinkStruct.class);
        when(dup2.getUri()).thenReturn("https://example.com");
        when(dup2.getTitle()).thenReturn("Link");
        when(dup2.getRole()).thenReturn(roleOpt);
        when(workItem.getHyperlinks()).thenReturn(List.of(dup1, dup2));
        when(polarionService.getFieldValue(workItem, "hyperlinks")).thenReturn(List.of(dup1, dup2));
        assertFalse(service.existingValueDiffers(workItem, "hyperlinks",
                "Link;ref_ext;https://example.com\nLink;ref_ext;https://example.com", hyperlinksMetadata, false));
    }

    @Test
    @SneakyThrows
    void testAddHyperlinksFromXlsx() {
        PolarionServiceExt polarionService = mock(PolarionServiceExt.class);
        ImportService service = new ImportService(polarionService);

        // Parse the hyperlinks sheet from test.xlsx
        List<Map<String, Object>> parsed;
        xlsxParserMockedConstruction.close();
        try {
            IParserSettings settings = new IParserSettings() {
                @Override
                public String getSheetName() { return "hyperlinks"; }
                @Override
                public int getStartFromRow() { return 1; }
                @Override
                public Integer getEndAtRow() { return null; }
                @Override
                public Set<String> getUsedColumnsLetters() { return Set.of("A", "B"); }
            };
            try (var input = getClass().getClassLoader().getResourceAsStream("test.xlsx")) {
                parsed = new XlsxParser().parseFileStream(input, settings);
            }
        } finally {
            xlsxParserMockedConstruction = mockConstruction(XlsxParser.class,
                    (mock, context) -> when(mock.parseFileStream(any(), any())).thenReturn(parsedData));
        }

        assertEquals(6, parsed.size());

        // Row 1: single internal reference
        IWorkItem workItem1 = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
        IHyperlinkRoleOpt intRole1 = mock(IHyperlinkRoleOpt.class);
        when(workItem1.getProject().getHyperlinkRoleEnum().wrapOption("internal reference")).thenReturn(intRole1);

        service.addHyperlinks(workItem1, parsed.getFirst().get("B"));
        verify(workItem1).addHyperlink("http://localhost/polarion/redirect/project/elibrary/workitem?id=EL-100", intRole1, "title");

        // Row 2: two internal references (newline separated)
        IWorkItem workItem2 = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
        IHyperlinkRoleOpt intRole2 = mock(IHyperlinkRoleOpt.class);
        when(workItem2.getProject().getHyperlinkRoleEnum().wrapOption("internal reference")).thenReturn(intRole2);

        service.addHyperlinks(workItem2, parsed.get(1).get("B"));
        verify(workItem2).addHyperlink("http://localhost/polarion/redirect/project/elibrary_st_6a2a65261c28/workitem?id=EL-139", intRole2, "title");
        verify(workItem2).addHyperlink("http://localhost/polarion/redirect/project/elibrary_st_6a2a65261c28/workitem?id=EL-140", intRole2, "title");

        // Row 3: single external reference
        IWorkItem workItem3 = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
        IHyperlinkRoleOpt extRole3 = mock(IHyperlinkRoleOpt.class);
        when(workItem3.getProject().getHyperlinkRoleEnum().wrapOption("external reference")).thenReturn(extRole3);

        service.addHyperlinks(workItem3, parsed.get(2).get("B"));
        verify(workItem3).addHyperlink("https://example.com/doc", extRole3, "External Doc");

        // Row 4: mixed internal + external references
        IWorkItem workItem4 = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
        IHyperlinkRoleOpt intRole4 = mock(IHyperlinkRoleOpt.class);
        IHyperlinkRoleOpt extRole4 = mock(IHyperlinkRoleOpt.class);
        when(workItem4.getProject().getHyperlinkRoleEnum().wrapOption("internal reference")).thenReturn(intRole4);
        when(workItem4.getProject().getHyperlinkRoleEnum().wrapOption("external reference")).thenReturn(extRole4);

        service.addHyperlinks(workItem4, parsed.get(3).get("B"));
        verify(workItem4).addHyperlink("http://localhost/polarion/redirect/project/elibrary/workitem?id=EL-200", intRole4, "Int Link");
        verify(workItem4).addHyperlink("https://example.com/spec", extRole4, "Ext Link");

        // Row 5: no name and no role
        IWorkItem workItem5 = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        service.addHyperlinks(workItem5, parsed.get(4).get("B"));
        verify(workItem5).addHyperlink("https://no-name-no-role.com", null, null);

        // Row 6: empty value — should be a no-op
        IWorkItem workItem6 = mock(IWorkItem.class, RETURNS_DEEP_STUBS);

        service.addHyperlinks(workItem6, parsed.get(5).get("B"));
        verify(workItem6, never()).addHyperlink(anyString(), any(), anyString());
    }

    private static ImportService.ImportContext contextFor(ExcelSheetMappingSettingsModel settings) {
        return new ImportService.ImportContext(null, null, settings);
    }

    private static ImportService.ImportContext unlinkContext(boolean unlinkExisting) {
        return contextFor(ExcelSheetMappingSettingsModel.builder().unlinkExisting(unlinkExisting).build());
    }

    private void mockSettings(boolean overwriteWithEmpty) {
        when(mockedSettings.getLinkColumn()).thenReturn("B");
        when(mockedSettings.getDefaultWorkItemType()).thenReturn("requirement");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("B", "excelId", "C", "excelData", "D", "nullPossible"));
        when(mockedSettings.isOverwriteWithEmpty()).thenReturn(overwriteWithEmpty);
    }

    private void mockSettingsForIdImport(boolean useIdAsLinkColumn) {
        when(mockedSettings.getLinkColumn()).thenReturn((useIdAsLinkColumn) ? "A" : "B");
        when(mockedSettings.getDefaultWorkItemType()).thenReturn("requirement");
        when(mockedSettings.getColumnsMapping()).thenReturn(Map.of("A", "id", "B", "title"));
    }
}
