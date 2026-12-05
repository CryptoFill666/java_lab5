package ua.kpi.comsys.polyglot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import ua.kpi.comsys.polyglot.java.JavaServerLogRepository;
import ua.kpi.comsys.polyglot.java.LogAnalysisReport;
import ua.kpi.comsys.polyglot.java.LogChunkRequest;
import ua.kpi.comsys.polyglot.kotlin.ExtensionsKt;
import ua.kpi.comsys.polyglot.kotlin.ServerTelemetryProcessor;

/** Ідіоматичний виклик Kotlin-коду з Java: extension, overloads, throws, статична фабрика, records. */
@Timeout(20)
class JavaInteropTest {

    /** Чанк i містить i рядків ERROR і 1 рядок WARN. */
    private static JavaServerLogRepository fastRepo() {
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            chunks.add("INFO ok\n" + "ERROR failure\n".repeat(i) + "WARN slow\n");
        }
        return new JavaServerLogRepository(Map.of("SRV", chunks), 1, 3);
    }

    // ---------- extension-функція ----------

    @Test
    void extensionIsCalledAsStaticMethodOfGeneratedKtClass() throws NoSuchMethodException {
        JavaServerLogRepository repo = new JavaServerLogRepository();
        assertEquals("=== CLUSTER: EU-WEST-COMSYS ===", ExtensionsKt.clusterBadge(repo));

        Method method = ExtensionsKt.class.getMethod("clusterBadge", JavaServerLogRepository.class);
        assertTrue(Modifier.isStatic(method.getModifiers()));
        assertTrue(Modifier.isPublic(method.getModifiers()));
    }

    // ---------- сервіс і дефолтні параметри ----------

    @Test
    void defaultArgumentsReadChunksZeroToFive() throws IOException {
        try (ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo())) {
            LogAnalysisReport report = service.analyzeLogsAsync("SRV").join();
            // ERROR: 0+1+2+3+4+5 = 15, WARN: 6
            assertEquals("SRV", report.serverId());
            assertEquals(15, report.totalErrors());
            assertEquals(6, report.totalWarnings());
        }
    }

    @Test
    void defaultServiceOverDefaultRepositoryMatchesStandardData() throws IOException {
        try (ServerTelemetryProcessor service = new ServerTelemetryProcessor(new JavaServerLogRepository())) {
            LogAnalysisReport alpha = service.analyzeLogsAsync("SRV-ALPHA").join();
            assertEquals(6, alpha.totalErrors());
            assertEquals(9, alpha.totalWarnings());
            assertTrue(alpha.durationMs() >= 140, "duration = " + alpha.durationMs());
        }
    }

    @Test
    void jvmOverloadsExposeAllThreeSignatures() {
        Set<Integer> arities = new TreeSet<>();
        for (Method method : ServerTelemetryProcessor.class.getMethods()) {
            if (method.getName().equals("analyzeLogsAsync")) {
                arities.add(method.getParameterCount());
            }
        }
        assertEquals(Set.of(1, 2, 3), arities);
    }

    @Test
    void overloadsApplyTheRightDefaults() throws IOException {
        try (ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo())) {
            assertEquals(15, service.analyzeLogsAsync("SRV", 1).join().totalErrors());        // 1+2+3+4+5
            assertEquals(5, service.analyzeLogsAsync("SRV", 2, 3).join().totalErrors());      // 2+3
            assertEquals(2, service.analyzeLogsAsync("SRV", 2, 3).join().totalWarnings());
        }
    }

    @Test
    void futureIsCompletableFutureOfJavaRecord() throws IOException {
        try (ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo())) {
            CompletableFuture<LogAnalysisReport> future = service.analyzeLogsAsync("SRV", 0, 0);
            LogAnalysisReport report = future.join();
            assertEquals(new LogAnalysisReport("SRV", 0, 1, report.durationMs()), report);
        }
    }

    @Test
    void unknownServerAndMissingChunksAreCountedAsEmpty() throws IOException {
        try (ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo())) {
            LogAnalysisReport unknown = service.analyzeLogsAsync("NOPE").join();
            assertEquals(0, unknown.totalErrors());
            assertEquals(0, unknown.totalWarnings());

            // чанки 4..9 запитано, але існують лише 4 і 5: решта null -> порожній рядок
            LogAnalysisReport partial = service.analyzeLogsAsync("SRV", 4, 9).join();
            assertEquals(9, partial.totalErrors());
            assertEquals(2, partial.totalWarnings());
        }
    }

    // ---------- виключення ----------

    @Test
    void allOverloadsDeclareCheckedIoException() {
        for (Method method : ServerTelemetryProcessor.class.getMethods()) {
            if (method.getName().equals("analyzeLogsAsync")) {
                assertTrue(List.of(method.getExceptionTypes()).contains(IOException.class),
                        "missing throws IOException: " + method);
            }
        }
    }

    @Test
    void closedProcessorThrowsCheckedIoException() {
        ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo());
        service.close();
        IOException ex = assertThrows(IOException.class, () -> service.analyzeLogsAsync("SRV"));
        assertTrue(ex.getMessage().contains("closed"));
    }

    @Test
    void invalidChunkBoundariesFailSynchronously() throws IOException {
        try (ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo())) {
            assertThrows(IllegalArgumentException.class, () -> service.analyzeLogsAsync("SRV", 4, 2));
            assertThrows(IllegalArgumentException.class, () -> service.analyzeLogsAsync("SRV", -1, 2));
        }
    }

    @Test
    void nullServerIdIsRejected() {
        ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo());
        assertThrows(NullPointerException.class, () -> service.analyzeLogsAsync(null));
        service.close();
    }

    // ---------- @JvmStatic без .Companion ----------

    @Test
    void staticFactoryIsCallableWithoutCompanion() throws Exception {
        Method create = ServerTelemetryProcessor.class.getMethod("create", JavaServerLogRepository.class);
        assertTrue(Modifier.isStatic(create.getModifiers()));
        assertTrue(Modifier.isStatic(ServerTelemetryProcessor.class.getMethod("create").getModifiers()),
                "@JvmOverloads must also generate create()");

        try (ServerTelemetryProcessor viaRepo = ServerTelemetryProcessor.create(fastRepo());
                ServerTelemetryProcessor viaDefault = ServerTelemetryProcessor.create()) {
            assertEquals(15, viaRepo.analyzeLogsAsync("SRV").join().totalErrors());
            assertEquals(0, viaDefault.analyzeLogsAsync("NOPE", 0, 0).join().totalErrors());
        }
    }

    // ---------- ресурси ----------

    @Test
    void closeIsIdempotentAndProcessorIsAutoCloseable() {
        ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo());
        assertTrue(service instanceof AutoCloseable);
        service.close();
        service.close();
        assertFalse(service.getClass().isInterface());
    }

    @Test
    void recordsCrossTheBoundaryBothWays() throws Exception {
        // Java record -> Kotlin suspend-функція через reflection недоступна, тому перевіряємо через фасад:
        // LogChunkRequest будується всередині Kotlin, а LogAnalysisReport повертається назад у Java.
        try (ServerTelemetryProcessor service = new ServerTelemetryProcessor(fastRepo())) {
            LogAnalysisReport report = service.analyzeLogsAsync("SRV", 3, 3).join();
            assertEquals("SRV", report.serverId());
            assertEquals(3, report.totalErrors());
            assertEquals(new LogChunkRequest("SRV", 3, 3).serverId(), report.serverId());
        }
    }
}
