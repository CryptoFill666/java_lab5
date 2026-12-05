package ua.kpi.comsys.polyglot.java;

import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Репозиторій логів серверів. Імітує блокуюче I/O: кожне читання займає 150-250 мс.
 * Відомі пари (serverId, chunkIndex) повертають сирі логи, невідомі повертають {@code null}.
 */
@NullMarked
public class JavaServerLogRepository {

    public static final int MIN_DELAY_MS = 150;
    public static final int MAX_DELAY_MS = 250;

    private final Map<String, List<String>> chunksByServer;
    private final int minDelayMs;
    private final int maxDelayMs;

    /** Репозиторій зі стандартними даними (SRV-ALPHA: 6 чанків, SRV-BETA: 4 чанки). */
    public JavaServerLogRepository() {
        this(defaultData(), MIN_DELAY_MS, MAX_DELAY_MS);
    }

    /** Репозиторій із власними даними та діапазоном затримки (зручно для тестів). */
    public JavaServerLogRepository(Map<String, List<String>> chunksByServer, int minDelayMs, int maxDelayMs) {
        Objects.requireNonNull(chunksByServer, "chunksByServer");
        if (minDelayMs < 0 || maxDelayMs < minDelayMs) {
            throw new IllegalArgumentException("Delay range must satisfy 0 <= min <= max");
        }
        Map<String, List<String>> copy = new LinkedHashMap<>();
        chunksByServer.forEach((serverId, chunks) -> copy.put(serverId, List.copyOf(chunks)));
        this.chunksByServer = Map.copyOf(copy);
        this.minDelayMs = minDelayMs;
        this.maxDelayMs = maxDelayMs;
    }

    /**
     * Повертає сирі логи чанка або {@code null}, якщо сервер або індекс чанка невідомі.
     *
     * @throws java.io.UncheckedIOException якщо очікування I/O було перервано
     */
    public @Nullable String fetchLogChunk(String serverId, int chunkIndex) {
        Objects.requireNonNull(serverId, "serverId");
        simulateBlockingIo();

        List<String> chunks = chunksByServer.get(serverId);
        if (chunks == null || chunkIndex < 0 || chunkIndex >= chunks.size()) {
            return null;
        }
        return chunks.get(chunkIndex);
    }

    public String getClusterRegion() {
        return "EU-WEST-COMSYS";
    }

    private void simulateBlockingIo() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(minDelayMs, maxDelayMs + 1L));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException cause = new InterruptedIOException("Log read was interrupted");
            cause.initCause(e);
            throw new UncheckedIOException(cause);
        }
    }

    private static Map<String, List<String>> defaultData() {
        Map<String, List<String>> data = new LinkedHashMap<>();
        List<String> alpha = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            alpha.add(buildChunk(i, i % 3, (i % 2) + 1)); // всього: 6 ERROR, 9 WARN
        }
        List<String> beta = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            beta.add(buildChunk(i, (i % 3) + 1, i % 2));  // всього: 7 ERROR, 2 WARN
        }
        data.put("SRV-ALPHA", alpha);
        data.put("SRV-BETA", beta);
        return data;
    }

    /** Формує чанк, у якому рівно {@code errors} рядків рівня ERROR і {@code warnings} рівня WARN. */
    private static String buildChunk(int chunkIndex, int errors, int warnings) {
        StringBuilder sb = new StringBuilder();
        int second = 0;
        sb.append(line(chunkIndex, second++, "INFO", "service started"));
        for (int i = 0; i < errors; i++) {
            sb.append(line(chunkIndex, second++, "ERROR", "database connection lost"));
        }
        sb.append(line(chunkIndex, second++, "INFO", "request handled"));
        for (int i = 0; i < warnings; i++) {
            sb.append(line(chunkIndex, second++, "WARN", "slow response detected"));
        }
        return sb.toString();
    }

    private static String line(int chunkIndex, int second, String level, String message) {
        return String.format("2026-10-01T10:%02d:%02dZ %s %s%n", chunkIndex, second, level, message);
    }
}
