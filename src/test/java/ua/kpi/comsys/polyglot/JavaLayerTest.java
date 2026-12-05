package ua.kpi.comsys.polyglot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ua.kpi.comsys.polyglot.java.JavaServerLogRepository;
import ua.kpi.comsys.polyglot.java.LogAnalysisReport;
import ua.kpi.comsys.polyglot.java.LogChunkRequest;

/** Java-шар: records, репозиторій і контракт JSpecify. */
class JavaLayerTest {

    // ---------- LogChunkRequest ----------

    @Test
    void requestExposesComponents() {
        LogChunkRequest request = new LogChunkRequest("SRV", 2, 7);
        assertEquals("SRV", request.serverId());
        assertEquals(2, request.startChunk());
        assertEquals(7, request.endChunk());
        assertEquals(new LogChunkRequest("SRV", 2, 7), request);
    }

    @Test
    void requestAllowsSingleChunkRange() {
        assertEquals(3, new LogChunkRequest("SRV", 3, 3).endChunk());
    }

    @Test
    void requestRejectsNullServerId() {
        NullPointerException ex =
                assertThrows(NullPointerException.class, () -> new LogChunkRequest(null, 0, 1));
        assertEquals("Server ID required", ex.getMessage());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, -100, Integer.MIN_VALUE})
    void requestRejectsNegativeStart(int start) {
        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> new LogChunkRequest("SRV", start, 5));
        assertEquals("Invalid chunk boundaries", ex.getMessage());
    }

    @Test
    void requestRejectsEndBeforeStart() {
        assertThrows(IllegalArgumentException.class, () -> new LogChunkRequest("SRV", 5, 4));
    }

    // ---------- LogAnalysisReport ----------

    @Test
    void reportIsImmutableValue() {
        LogAnalysisReport report = new LogAnalysisReport("SRV", 3, 4, 120L);
        assertEquals("SRV", report.serverId());
        assertEquals(3, report.totalErrors());
        assertEquals(4, report.totalWarnings());
        assertEquals(120L, report.durationMs());
        assertEquals(new LogAnalysisReport("SRV", 3, 4, 120L), report);
        assertTrue(report.toString().contains("totalErrors=3"));
    }

    // ---------- JavaServerLogRepository ----------

    private static JavaServerLogRepository fastRepo() {
        return new JavaServerLogRepository(Map.of("SRV", List.of("chunk-0", "chunk-1")), 0, 1);
    }

    @Test
    void knownChunkIsReturned() {
        JavaServerLogRepository repo = fastRepo();
        assertEquals("chunk-0", repo.fetchLogChunk("SRV", 0));
        assertEquals("chunk-1", repo.fetchLogChunk("SRV", 1));
    }

    @Test
    void unknownServerReturnsNull() {
        assertNull(fastRepo().fetchLogChunk("OTHER", 0));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 2, 99, Integer.MAX_VALUE, Integer.MIN_VALUE})
    void unknownChunkIndexReturnsNull(int index) {
        assertNull(fastRepo().fetchLogChunk("SRV", index));
    }

    @Test
    void nullServerIdIsRejected() {
        assertThrows(NullPointerException.class, () -> fastRepo().fetchLogChunk(null, 0));
    }

    @Test
    void defaultRepositoryHasAlphaAndBetaData() {
        JavaServerLogRepository repo = new JavaServerLogRepository();
        assertNotNull(repo.fetchLogChunk("SRV-ALPHA", 5));
        assertNull(repo.fetchLogChunk("SRV-ALPHA", 6));
        assertNotNull(repo.fetchLogChunk("SRV-BETA", 3));
        assertNull(repo.fetchLogChunk("SRV-BETA", 4));
    }

    @Test
    void readTakesAtLeast150Milliseconds() {
        JavaServerLogRepository repo = new JavaServerLogRepository();
        long start = System.nanoTime();
        repo.fetchLogChunk("SRV-ALPHA", 0);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(elapsedMs >= 145, "elapsed = " + elapsedMs + " ms");
        assertTrue(elapsedMs < 1_000, "elapsed = " + elapsedMs + " ms");
    }

    @Test
    void unknownServerStillPaysTheIoDelay() {
        JavaServerLogRepository repo = new JavaServerLogRepository();
        long start = System.nanoTime();
        assertNull(repo.fetchLogChunk("NOPE", 0));
        assertTrue((System.nanoTime() - start) / 1_000_000 >= 145);
    }

    @Test
    void clusterRegionIsConstant() {
        assertEquals("EU-WEST-COMSYS", fastRepo().getClusterRegion());
    }

    @Test
    void repositoryCopiesInputData() {
        Map<String, List<String>> data = new HashMap<>();
        List<String> chunks = new ArrayList<>(List.of("a"));
        data.put("SRV", chunks);
        JavaServerLogRepository repo = new JavaServerLogRepository(data, 0, 1);

        chunks.add("b");
        data.put("OTHER", List.of("x"));

        assertNull(repo.fetchLogChunk("SRV", 1));
        assertNull(repo.fetchLogChunk("OTHER", 0));
    }

    @Test
    void constructorValidatesArguments() {
        assertThrows(NullPointerException.class, () -> new JavaServerLogRepository(null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new JavaServerLogRepository(Map.of(), -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new JavaServerLogRepository(Map.of(), 5, 1));
    }

    @Test
    void interruptedReadThrowsUncheckedIoExceptionAndKeepsInterruptFlag() {
        JavaServerLogRepository repo = new JavaServerLogRepository(Map.of("SRV", List.of("a")), 5_000, 5_000);
        Thread.currentThread().interrupt();
        try {
            assertThrows(UncheckedIOException.class, () -> repo.fetchLogChunk("SRV", 0));
            assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag must be restored");
        } finally {
            Thread.interrupted(); // очистити прапорець, щоб не впливати на інші тести
        }
    }

    // ---------- Контракт JSpecify ----------

    @Test
    void packageAndTypesAreNullMarked() {
        assertTrue(JavaServerLogRepository.class.getPackage().isAnnotationPresent(NullMarked.class));
        assertTrue(JavaServerLogRepository.class.isAnnotationPresent(NullMarked.class));
        assertTrue(LogChunkRequest.class.isAnnotationPresent(NullMarked.class));
        assertTrue(LogAnalysisReport.class.isAnnotationPresent(NullMarked.class));
    }

    @Test
    void onlyFetchLogChunkReturnTypeIsNullable() throws NoSuchMethodException {
        Method fetch = JavaServerLogRepository.class.getMethod("fetchLogChunk", String.class, int.class);
        Method region = JavaServerLogRepository.class.getMethod("getClusterRegion");

        assertTrue(fetch.getAnnotatedReturnType().isAnnotationPresent(Nullable.class));
        assertFalse(fetch.getAnnotatedParameterTypes()[0].isAnnotationPresent(Nullable.class));
        assertFalse(region.getAnnotatedReturnType().isAnnotationPresent(Nullable.class));
    }
}
