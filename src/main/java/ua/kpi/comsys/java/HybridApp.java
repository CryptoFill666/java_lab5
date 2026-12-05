package ua.kpi.comsys.java;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import ua.kpi.comsys.polyglot.java.*;
import ua.kpi.comsys.polyglot.kotlin.*;

/** Java-клієнт, що демонструє інтероп з Kotlin: extension, сервіс на корутинах, дефолтні параметри. */
public class HybridApp {

    public static void main(String[] args) {
        System.out.println("=== Java 25 - Kotlin Polyglot Interop Application ===");

        // 1. Java-репозиторій
        var repo = new JavaServerLogRepository();

        // 2. Kotlin extension-функція викликається як статичний метод згенерованого класу ExtensionsKt
        String badge = ExtensionsKt.clusterBadge(repo);
        System.out.println("Extension Result: " + badge);

        // 3. Kotlin-сервіс з Java-репозиторієм (try-with-resources: сервіс тримає пул віртуальних потоків)
        try (var service = new ServerTelemetryProcessor(repo)) {

            // 4. Асинхронний Kotlin-фасад з параметрами за замовчуванням (startChunk = 0, endChunk = 5)
            CompletableFuture<LogAnalysisReport> future = service.analyzeLogsAsync("SRV-ALPHA");
            var result = future.join();
            System.out.println("Processed result; " + result);

            // Інші перевантаження, згенеровані @JvmOverloads
            var fromSecond = service.analyzeLogsAsync("SRV-ALPHA", 2).join();           // чанки 2..5
            var explicitRange = service.analyzeLogsAsync("SRV-ALPHA", 2, 3).join();     // чанки 2..3
            System.out.println("From chunk 2:     " + fromSecond);
            System.out.println("Chunks 2..3:      " + explicitRange);

            // Відсутні чанки (null у репозиторії) Kotlin обробляє через ?: "" і рахує як порожні
            var partial = service.analyzeLogsAsync("SRV-BETA").join();                  // у BETA лише чанки 0..3
            var unknown = service.analyzeLogsAsync("SRV-UNKNOWN").join();
            System.out.println("SRV-BETA (4 chunks of 6 requested): " + partial);
            System.out.println("Unknown server:   " + unknown);

            // Статичний фабричний метод без .Companion
            try (var another = ServerTelemetryProcessor.create(repo)) {
                System.out.println("Static factory:   " + another.analyzeLogsAsync("SRV-BETA", 0, 1).join());
            }
        } catch (IOException e) {
            // @Throws(IOException::class) робить виняток частиною Java-сигнатури
            System.err.println("Processor failed: " + e.getMessage());
        }
    }
}
