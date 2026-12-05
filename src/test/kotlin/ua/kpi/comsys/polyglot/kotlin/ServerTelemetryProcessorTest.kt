package ua.kpi.comsys.polyglot.kotlin

import java.io.IOException
import java.io.UncheckedIOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import ua.kpi.comsys.polyglot.java.JavaServerLogRepository
import ua.kpi.comsys.polyglot.java.LogChunkRequest

/** Kotlin-сервіс: корутини на віртуальних потоках, null-safety, скасування. */
@Timeout(30)
class ServerTelemetryProcessorTest {

    private fun repo(data: Map<String, List<String>>, min: Int = 1, max: Int = 3) =
        JavaServerLogRepository(data, min, max)

    /** Репозиторій-шпигун: запам'ятовує індекси, потоки та переривання. */
    private class SpyRepository(
        data: Map<String, List<String>>,
        min: Int,
        max: Int,
        private val failOnIndex: Int = -1,
        private val expectedInFlightBeforeFailure: Int = 0
    ) : JavaServerLogRepository(data, min, max) {
        val requestedIndexes: MutableSet<Int> = Collections.synchronizedSet(mutableSetOf())
        val threadWasVirtual: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())
        val started = CountDownLatch(1)
        val interrupted = AtomicInteger()
        val inFlight = AtomicInteger()
        val peakInFlight = AtomicInteger()

        override fun fetchLogChunk(serverId: String, chunkIndex: Int): String? {
            requestedIndexes.add(chunkIndex)
            threadWasVirtual.add(Thread.currentThread().isVirtual)
            started.countDown()
            peakInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
            try {
                if (chunkIndex == failOnIndex) {
                    // збій відбувається, лише коли решта читань уже заблоковані в I/O: тест детермінований
                    awaitFor { inFlight.get() >= expectedInFlightBeforeFailure }
                    throw IllegalStateException("disk failure on chunk $chunkIndex")
                }
                return super.fetchLogChunk(serverId, chunkIndex)
            } catch (e: UncheckedIOException) {
                interrupted.incrementAndGet()
                throw e
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    // ---------- підрахунок ----------

    @Test
    fun countsOnlyStandaloneTokensCaseInsensitive() = runBlocking {
        val data = mapOf("S" to listOf("ERROR error Error [ERROR] ERRORS WARN warn WARNING"))
        ServerTelemetryProcessor(repo(data)).use { processor ->
            val report = processor.analyzeServerLogs(LogChunkRequest("S", 0, 0))
            assertEquals(3, report.totalErrors())
            assertEquals(2, report.totalWarnings())
        }
    }

    @Test
    fun sumsErrorsAndWarningsAcrossAllChunks() = runBlocking {
        val data = mapOf("S" to listOf("ERROR WARN", "ERROR ERROR", "WARN WARN WARN", "INFO"))
        ServerTelemetryProcessor(repo(data)).use { processor ->
            val report = processor.analyzeServerLogs(LogChunkRequest("S", 0, 3))
            assertEquals("S", report.serverId())
            assertEquals(3, report.totalErrors())
            assertEquals(4, report.totalWarnings())
        }
    }

    @Test
    fun nullChunksFromRepositoryFallBackToEmptyString() = runBlocking {
        val data = mapOf("S" to listOf("ERROR", "WARN"))
        ServerTelemetryProcessor(repo(data)).use { processor ->
            // чанки 2..9 і невідомий сервер повертають null -> ?: ""
            val beyond = processor.analyzeServerLogs(LogChunkRequest("S", 2, 9))
            assertEquals(0, beyond.totalErrors())
            assertEquals(0, beyond.totalWarnings())
            val unknown = processor.analyzeServerLogs(LogChunkRequest("X", 0, 3))
            assertEquals(0, unknown.totalErrors())
        }
    }

    @Test
    fun onlyRequestedRangeIsRead() = runBlocking {
        val spy = SpyRepository(mapOf("S" to List(10) { "INFO" }), 1, 2)
        ServerTelemetryProcessor(spy).use { it.analyzeServerLogs(LogChunkRequest("S", 2, 4)) }
        assertEquals(setOf(2, 3, 4), spy.requestedIndexes)
    }

    @Test
    fun durationMsIsMeasured() = runBlocking {
        ServerTelemetryProcessor(repo(mapOf("S" to listOf("INFO")), 50, 60)).use { processor ->
            val report = processor.analyzeServerLogs(LogChunkRequest("S", 0, 0))
            assertTrue(report.durationMs() >= 45, "duration = ${report.durationMs()}")
        }
    }

    // ---------- паралельність і віртуальні потоки ----------

    @Test
    fun chunksAreReadInParallelOnVirtualThreads() = runBlocking {
        val spy = SpyRepository(mapOf("S" to List(40) { "ERROR" }), 150, 250)
        ServerTelemetryProcessor(spy).use { processor ->
            val report = processor.analyzeServerLogs(LogChunkRequest("S", 0, 39))
            assertEquals(40, report.totalErrors())
            // послідовне читання зайняло б 40 x 150+ мс = 6+ с
            assertTrue(report.durationMs() < 2_500, "duration = ${report.durationMs()}")
        }
        assertEquals(40, spy.threadWasVirtual.size)
        assertTrue(spy.threadWasVirtual.all { it }, "every chunk must be read on a virtual thread")
        assertTrue(spy.peakInFlight.get() >= 20, "peak concurrency = ${spy.peakInFlight.get()}")
    }

    @Test
    fun manyConcurrentFacadeCallsComplete() {
        val data = mapOf("S" to List(6) { "ERROR WARN" })
        ServerTelemetryProcessor(repo(data)).use { processor ->
            val futures = List(100) { processor.analyzeLogsAsync("S") }
            futures.forEach {
                val report = it.get(20, TimeUnit.SECONDS)
                assertEquals(6, report.totalErrors())
                assertEquals(6, report.totalWarnings())
            }
        }
    }

    // ---------- фасад: дефолтні параметри (Kotlin-бік) ----------

    @Test
    fun facadeDefaultsAreChunksZeroToFive() {
        val spy = SpyRepository(mapOf("S" to List(10) { "INFO" }), 1, 2)
        ServerTelemetryProcessor(spy).use { it.analyzeLogsAsync("S").join() }
        assertEquals(setOf(0, 1, 2, 3, 4, 5), spy.requestedIndexes)
    }

    @Test
    fun companionFactoryCreatesWorkingProcessor() {
        ServerTelemetryProcessor.create(repo(mapOf("S" to listOf("ERROR")))).use {
            assertEquals(1, it.analyzeLogsAsync("S", 0, 0).join().totalErrors())
        }
    }

    // ---------- збої та скасування ----------

    @Test
    fun repositoryFailureFailsFutureAndCancelsSiblingReads() {
        val spy = SpyRepository(
            mapOf("S" to List(5) { "INFO" }), 5_000, 5_000,
            failOnIndex = 1, expectedInFlightBeforeFailure = 5
        )
        ServerTelemetryProcessor(spy).use { processor ->
            val start = System.nanoTime()
            val future = processor.analyzeLogsAsync("S", 0, 4)

            val ex = assertThrows(ExecutionException::class.java) { future.get(10, TimeUnit.SECONDS) }
            assertTrue(ex.cause is IllegalStateException, "cause = ${ex.cause}")
            assertTrue(ex.cause!!.message!!.contains("disk failure"))
            // збій не чекав 5 с затримки решти реплік: їх скасовано
            assertTrue((System.nanoTime() - start) / 1_000_000 < 4_000)

            awaitUntil { spy.interrupted.get() == 4 }
            assertEquals(4, spy.interrupted.get(), "the other 4 blocked reads must be interrupted")
        }
    }

    @Test
    fun cancellingFutureInterruptsBlockedReads() {
        val spy = SpyRepository(mapOf("S" to List(5) { "INFO" }), 5_000, 5_000)
        ServerTelemetryProcessor(spy).use { processor ->
            val future = processor.analyzeLogsAsync("S", 0, 4)
            assertTrue(spy.started.await(2, TimeUnit.SECONDS))
            awaitUntil { spy.inFlight.get() == 5 }

            future.cancel(true)

            awaitUntil { spy.interrupted.get() == 5 }
            assertEquals(5, spy.interrupted.get())
            assertTrue(future.isCompletedExceptionally)
        }
    }

    @Test
    fun closeCancelsInFlightRequestsAndRejectsNewOnes() {
        val spy = SpyRepository(mapOf("S" to List(3) { "INFO" }), 5_000, 5_000)
        val processor = ServerTelemetryProcessor(spy)
        val future = processor.analyzeLogsAsync("S", 0, 2)
        assertTrue(spy.started.await(2, TimeUnit.SECONDS))
        awaitUntil { spy.inFlight.get() == 3 }

        processor.close()

        awaitUntil { spy.interrupted.get() == 3 }
        assertEquals(3, spy.interrupted.get())
        awaitUntil { future.isDone }
        assertTrue(future.isCompletedExceptionally)
        assertThrows(IOException::class.java) { processor.analyzeLogsAsync("S") }
        processor.close() // повторне закриття безпечне
    }

    // ---------- extension ----------

    @Test
    fun extensionFunctionBuildsBadge() {
        assertEquals("=== CLUSTER: EU-WEST-COMSYS ===", JavaServerLogRepository().clusterBadge())
    }

    private fun awaitUntil(timeoutMs: Long = 3_000, condition: () -> Boolean) = awaitFor(timeoutMs, condition)
}

private fun awaitFor(timeoutMs: Long = 3_000, condition: () -> Boolean) {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000
    while (!condition() && System.nanoTime() < deadline) {
        Thread.sleep(5)
    }
}
