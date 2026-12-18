package ch.sbb.polarion.extension.excel_importer.rest.controller;

import ch.sbb.polarion.extension.excel_importer.service.PolarionServiceExt;
import ch.sbb.polarion.extension.generic.exception.ObjectNotFoundException;
import com.polarion.alm.tracker.ITrackerService;
import com.polarion.alm.tracker.exporter.IExport;
import com.polarion.alm.tracker.exporter.IExportManager;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

class ExcelToolInternalControllerTest {

    @Test
    void testWaitForExport() {
        IExportManager exportManager = mock(IExportManager.class);
        ITrackerService trackerService = mock(ITrackerService.class);
        when(trackerService.getExportManager()).thenReturn(exportManager);

        IExport export = mock(IExport.class);
        when(export.isFinished()).thenReturn(true);
        when(exportManager.getExport("known")).thenReturn(export);

        try (MockedConstruction<PolarionServiceExt> ignored = mockConstruction(PolarionServiceExt.class,
                (mock, context) -> when(mock.getTrackerService()).thenReturn(trackerService))) {
            ExcelToolInternalController controller = new ExcelToolInternalController();

            assertTrue(controller.waitForExport("known", 5));

            ObjectNotFoundException exception = assertThrows(ObjectNotFoundException.class, () -> controller.waitForExport("unknown", 5));
            assertEquals("Export 'unknown' not found", exception.getMessage());
        }
    }

}
