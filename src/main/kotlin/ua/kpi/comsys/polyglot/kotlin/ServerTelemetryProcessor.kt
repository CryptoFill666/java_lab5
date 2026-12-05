package ua.kpi.comsys.polyglot.kotlin

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import kotlinx.coroutines.future.future
import ua.kpi.comsys.polyglot.java.JavaServerLogRepository
import ua.kpi.comsys.polyglot.java.LogAnalysisReport
import ua.kpi.comsys.polyglot.java.LogChunkRequest

/**
 * Високорівневий Kotlin-сервіс: паралельно читає чанки логів на корутинах, що працюють поверх
 * віртуальних потоків Java 25, і зводить кількість ERROR/WARN у звіт.
 *
 * Клас володіє пулом віртуальних потоків, тому реалізує [AutoCloseable]: у Java його зручно
 * використовувати в try-with-resources.
 */
class ServerTelemetryProcessor(
    private val repository: JavaServerLogRepository
) : AutoCloseable {

    // Диспатчер корутин поверх віртуальних потоків: кожна корутина виконується у власному віртуальному потоці.
    private val LoomDispatcher = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher()

    // Область для Java-фасаду. SupervisorJob: збій одного запиту не скасовує інші.
    private val scope = CoroutineScope(SupervisorJob() + LoomDispatcher)

    @Volatile
    private var closed = false

    suspend fun analyzeServerLogs(request: LogChunkRequest): LogAnalysisReport = coroutineScope {
        val startTime = System.currentTimeMillis()

        // Паралельне читання чанків: по одній async-корутині на чанк, результати збирає awaitAll().
        val counts: List<Pair<Int, Int>> = (request.startChunk()..request.endChunk())
            .map { index ->
                async(LoomDispatcher) {
                    // runInterruptible: скасування корутини перериває блокуюче читання (Thread.interrupt).
                    // fetchLogChunk помічений @Nullable, тому в Kotlin це String?, і без ?: код не скомпілюється.
                    val chunk = runInterruptible { repository.fetchLogChunk(request.serverId(), index) } ?: ""
                    Pair(countOccurrences(chunk, "ERROR"), countOccurrences(chunk, "WARN"))
                }
            }
            .awaitAll()

        val totalErrors = counts.sumOf { it.first }
        val totalWarnings = counts.sumOf { it.second }

        LogAnalysisReport(
            request.serverId(),
            totalErrors,
            totalWarnings,
            System.currentTimeMillis() - startTime
        )
    }

    /**
     * Java-friendly фасад над [analyzeServerLogs]: виконується на [LoomDispatcher] і повертає
     * [CompletableFuture].
     *
     * - `@JvmOverloads`: Java бачить перевантаження `(serverId)`, `(serverId, startChunk)` і повну форму;
     * - `@Throws(IOException::class)`: у Java-сигнатурі з'являється `throws IOException`
     *   (кидається, якщо процесор уже закрито);
     * - некоректні межі чанків дають `IllegalArgumentException` синхронно, а помилки читання
     *   потрапляють у майбутній результат.
     */
    @JvmOverloads
    @Throws(IOException::class)
    fun analyzeLogsAsync(
        serverId: String,
        startChunk: Int = 0,
        endChunk: Int = 5
    ): CompletableFuture<LogAnalysisReport> {
        if (closed) {
            throw IOException("ServerTelemetryProcessor is closed")
        }
        val request = LogChunkRequest(serverId, startChunk, endChunk)
        return scope.future { analyzeServerLogs(request) }
    }

    /** Скасовує незавершені запити та звільняє пул віртуальних потоків. Повторний виклик безпечний. */
    override fun close() {
        closed = true
        scope.cancel()
        LoomDispatcher.close()
    }

    private fun countOccurrences(text: String, word: String): Int =
        text.split("\\s+".toRegex()).count {
            it.equals(word, ignoreCase = true)
        }

    companion object {
        /** Статичний фабричний метод: у Java `ServerTelemetryProcessor.create()` без `.Companion`. */
        @JvmStatic
        @JvmOverloads
        fun create(repository: JavaServerLogRepository = JavaServerLogRepository()): ServerTelemetryProcessor =
            ServerTelemetryProcessor(repository)
    }
}
