package com.pdf2tz.backend.application.maintenance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pdf2tz.backend.application.maintenance.model.MaintenanceLlmModel;
import com.pdf2tz.backend.application.maintenance.model.RegistrationNumberLookupResult;
import com.pdf2tz.backend.application.maintenance.model.RegistrationNumberLookupStatus;
import com.pdf2tz.backend.application.pdf.PdfChunkingPipeline;
import com.pdf2tz.backend.application.pdf.model.chunk.ChunkedDocument;
import com.pdf2tz.backend.application.pdf.model.chunk.DocumentChunk;
import com.pdf2tz.backend.application.pdf.model.document.PageRange;
import com.pdf2tz.backend.application.pdf.model.structure.SectionPath;
import com.pdf2tz.backend.error.AppException;
import com.pdf2tz.backend.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MaintenancePlanServiceTest {
    @Test
    void rejectsDocumentWithoutMaintenanceEvidenceBeforeCallingLlm() {
        PdfChunkingPipeline pipeline = mock(PdfChunkingPipeline.class);
        RouterAiClient client = mock(RouterAiClient.class);
        when(pipeline.chunk(any())).thenReturn(new ChunkedDocument(List.of(
                new DocumentChunk(1, SectionPath.root(), PageRange.single(1),
                        "Product catalogue. A tip can be replaced during surgery.", 12)
        )));
        var service = new MaintenancePlanService(pipeline, client,
                new MaintenanceChunkSelector(chunks -> Set.of()), new MaintenancePlanResponseNormalizer(),
                new MaintenancePlanDiagnosticsProperties(), mock(RegistrationNumberLookupService.class),
                new RegistrationNumberPlanEnricher());

        AppException error = assertThrows(AppException.class,
                () -> service.generate(new byte[]{1}, "openai/gpt-5.6-luna"));

        assertEquals(ErrorCode.MAINTENANCE_EVIDENCE_NOT_FOUND, error.getCode());
        verifyNoInteractions(client);
    }

    @Test
    void sendsOnlyInternallySelectedMaintenanceContextToPort() throws Exception {
        PdfChunkingPipeline pipeline = mock(PdfChunkingPipeline.class);
        RouterAiClient client = mock(RouterAiClient.class);
        when(pipeline.chunk(any())).thenReturn(new ChunkedDocument(List.of(
                new DocumentChunk(1, SectionPath.root(), PageRange.single(1), "Содержание", 3),
                new DocumentChunk(2, SectionPath.root(), PageRange.single(14), "Техническое обслуживание: очищайте прибор еженедельно.", 12)
        )));
        var expected = new ObjectMapper().readTree("""
                {"sections":[{"name":"x","rows":[{"number":1,"deviceName":"Прибор","maintenanceType":"Очистка","maintenanceWorkDescription":["Очистить."],"registrationNumber":null,"inventoryNumber":"forbidden","frequency":"Еженедельно","sourcePages":[14]}]}],"consumables":[]}
                """);
        when(client.generate(eq(MaintenanceLlmModel.GPT_LUNA), anyString(), anyString())).thenReturn(expected);
        RegistrationNumberLookupService lookupService = mock(RegistrationNumberLookupService.class);
        when(lookupService.lookup(anyList())).thenReturn(new RegistrationNumberLookupResult(
                RegistrationNumberLookupStatus.NOT_FOUND, null, "Прибор", null, null, null, null, java.time.Instant.now()
        ));

        var result = new MaintenancePlanService(
                pipeline, client, new MaintenanceChunkSelector(chunks -> Set.of()), new MaintenancePlanResponseNormalizer(),
                new MaintenancePlanDiagnosticsProperties(), lookupService, new RegistrationNumberPlanEnricher()
        ).generate(new byte[]{1}, "openai/gpt-5.6-luna");

        assertEquals(true, result.path("sections").path(0).path("rows").path(0).path("inventoryNumber").isNull());
        var instruction = ArgumentCaptor.forClass(String.class);
        verify(client).generate(eq(MaintenanceLlmModel.GPT_LUNA), instruction.capture(), contains("CHUNK 2"));
        verify(client, never()).generate(any(), anyString(), contains("CHUNK 1"));
        assertTrue(instruction.getValue().contains("Корневой объект содержит РОВНО два поля: sections и consumables"));
        assertTrue(instruction.getValue().contains("Не отправляй частичный JSON"));
        assertTrue(instruction.getValue().contains("maintenanceType — название ровно одной конкретной работы"));
        assertTrue(instruction.getValue().contains("верни ровно одну секцию с именем \"Работы технического обслуживания\""));
        assertTrue(instruction.getValue().contains("каждый явно упомянутый в нём требуемый расходуемый материал"));
        assertTrue(instruction.getValue().contains("в frequency нет объединённых условий"));
        assertTrue(instruction.getValue().contains("Изделие эксплуатируется в Российской Федерации"));
        assertTrue(instruction.getValue().contains("Вариант «вне США» или «не для США» включает РФ"));
        assertTrue(instruction.getValue().contains("Вариант «только США» к РФ не относится"));
        assertTrue(instruction.getValue().contains("короткое основное наименование медицинского изделия"));
        assertTrue(instruction.getValue().contains("registrationNumber всегда возвращай null"));
        assertTrue(instruction.getValue().contains("первоначальной установки"));
        assertTrue(instruction.getValue().contains("Порог предупреждения не подменяй пределом эксплуатации"));
        assertTrue(instruction.getValue().contains("не позднее предела"));
        assertTrue(instruction.getValue().contains("пройди каждый [CHUNK] по порядку"));
        assertTrue(instruction.getValue().contains("Упаковка, маркировка отправления"));
        assertTrue(instruction.getValue().contains("их собственную регулярную очистку, дезинфекцию или стерилизацию"));
        assertTrue(instruction.getValue().contains("Если одноразовость ткани не указана"));
        assertTrue(instruction.getValue().contains("само по себе не задаёт частоту"));
    }
}
