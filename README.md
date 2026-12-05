# Лабораторна робота: Java 25 ↔ Kotlin interop

## Опис проєкту

Двошаровий мультимовний модуль **аналітики логів серверів**:

- **Java-шар** (`ua.kpi.comsys.polyglot.java`): незмінні `record`-и `LogChunkRequest`, `LogAnalysisReport`
  та репозиторій `JavaServerLogRepository` з блокуючим I/O (150-250 мс), який може повернути `null`.
- **Kotlin-шар** (`ua.kpi.comsys.polyglot.kotlin`): `ServerTelemetryProcessor` паралельно читає чанки логів
  на корутинах (`coroutineScope` + `async` + `awaitAll`), що виконуються на **віртуальних потоках Java 25**, а також
  extension-функція `JavaServerLogRepository.clusterBadge()`.
- **Java-клієнт** `ua.kpi.comsys.java.HybridApp`: викликає Kotlin-код ідіоматично, без `.Companion`.

Пакетна структура: `ua.kpi.comsys.polyglot.{java,kotlin}` та `ua.kpi.comsys.java`.

## Розрахунок варіанта

`V = N mod 3`, де N — номер залікової книжки (за відсутності — номер у списку групи).

N = 4, тому V = 4 mod 3 = **1** — «Аналітика розподілених логів та телеметрії вузлів».

## Як це працює

### Паралельна обробка на віртуальних потоках

```kotlin
private val LoomDispatcher = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher()

suspend fun analyzeServerLogs(request: LogChunkRequest) = coroutineScope {
    val counts = (request.startChunk()..request.endChunk())
        .map { index -> async(LoomDispatcher) { /* читання чанка + підрахунок */ } }
        .awaitAll()
    ...
}
```

Кожен чанк читається в окремій корутині, а кожна корутина виконується у власному віртуальному потоці, тож
`Thread.sleep` у репозиторії паркує віртуальний потік і не блокує потік ОС. Читання обгорнуто в
`runInterruptible`, тому скасування корутини (збій сусіднього чанка, `future.cancel()`, `close()`) реально
перериває блокуюче читання. Це перевіряють тести.

### Null-safety на межі мов (JSpecify)

- `package-info.java` та кожен Java-тип позначені `@NullMarked`: усе за замовчуванням не-null.
- `fetchLogChunk` повертає `@Nullable String`, тому Kotlin бачить його як `String?`.
- Kotlin обробляє `null` оператором Елвіса: `... ?: ""` (невідомий сервер/чанк рахується порожнім логом).
- Gradle: `-Xjspecify-annotations=strict` робить порушення помилками компіляції, а не попередженнями.

Видаліть `?: ""` у `ServerTelemetryProcessor.kt`, і проєкт не скомпілюється:

```
error: argument type mismatch: actual type is 'String?', but 'String' was expected.
```

Так само Kotlin відхилить `repository.fetchLogChunk(null, 1)`:
`error: null cannot be a value of a non-null type 'String'`.

> `@NullMarked` дубльовано на рівні кожного Java-типу, а не лише в `package-info.java`: коли Kotlin читає Java
> з вихідних кодів того самого модуля, package-level розмітка дає тільки попередження, а class-level дає помилку.

### Java-friendly ABI

| Kotlin | Як виглядає в Java |
|---|---|
| `fun JavaServerLogRepository.clusterBadge()` у `Extensions.kt` | `ExtensionsKt.clusterBadge(repo)`, статичний метод згенерованого класу |
| `@JvmOverloads fun analyzeLogsAsync(serverId, startChunk = 0, endChunk = 5)` | три перевантаження: `(id)`, `(id, start)`, `(id, start, end)` |
| `@Throws(IOException::class)` | `throws IOException` у сигнатурі всіх перевантажень (кидається, якщо процесор уже закрито) |
| `companion object { @JvmStatic @JvmOverloads fun create(repository = ...) }` | `ServerTelemetryProcessor.create()` без `.Companion` |
| `CompletableFuture<LogAnalysisReport>` | звичайний `CompletableFuture`; `join()`, `thenApply()` тощо |
| `class ServerTelemetryProcessor : AutoCloseable` | `try (var service = new ServerTelemetryProcessor(repo))` |
| Java `record` | передаються через межу без обгорток (`LogChunkRequest`, `LogAnalysisReport`) |

Некоректні межі чанків (`LogChunkRequest`) дають `IllegalArgumentException` синхронно, помилки читання
потрапляють у `CompletableFuture` (`CompletionException` при `join()`).

## Вимоги

- **JDK 17-24 для запуску Gradle** (Gradle 9.0 не запускається на JDK 25).
- Сам проєкт збирається на **JDK 25** через Gradle toolchain: її буде знайдено локально або **автоматично
  завантажено** при першій збірці (потрібен інтернет).
- Gradle встановлювати не потрібно: використовується Gradle Wrapper (`gradlew`).

Конфігурація (`build.gradle.kts` + `gradle/libs.versions.toml`): плагіни `java`, `application`,
`kotlin("jvm")` (Kotlin 2.3.0), `jvmToolchain(25)`, залежності JSpecify 1.0.0,
`kotlinx-coroutines-core` та `kotlinx-coroutines-jdk8` (1.10.2), `mainClass = ua.kpi.comsys.java.HybridApp`.

## Збірка, тести, запуск

```bash
./gradlew build   # збірка + тести
./gradlew test    # лише тести
./gradlew run     # запуск HybridApp
```

На Windows: `gradlew.bat build` тощо. Звіт покриття (JaCoCo): `build/reports/jacoco/test/html/index.html`.

Очікуваний вивід `./gradlew run` (значення `durationMs` відрізняються):

```
=== Java 25 - Kotlin Polyglot Interop Application ===
Extension Result: === CLUSTER: EU-WEST-COMSYS ===
Processed result; LogAnalysisReport[serverId=SRV-ALPHA, totalErrors=6, totalWarnings=9, durationMs=272]
...
```

### Тести (JUnit 5, 52 тести)

- `JavaLayerTest`: records, репозиторій (`null` для невідомого, затримка ≥ 150 мс, переривання), JSpecify-розмітка через reflection.
- `JavaInteropTest`: виклик із Java: `ExtensionsKt`, `@JvmOverloads`, `throws IOException`, `create()` без `.Companion`, `try-with-resources`.
- `ServerTelemetryProcessorTest` (Kotlin): підрахунок, fallback для `null`, паралельність (40 чанків < 2,5 с),
  усі читання на віртуальних потоках, скасування й `close()` перериває читання, збій сусіднього чанка.

## Верифікація байткоду (`javap`)

```bash
./gradlew build
javap -v build/classes/kotlin/main/ua/kpi/comsys/polyglot/kotlin/*.class | grep "major version"
```

Очікуваний результат (по рядку на кожен згенерований клас):

```
  major version: 69
```

`69` відповідає байткоду Java 25. `jvmToolchain(25)` налаштовує і `javac`, і Kotlin (`jvmTarget = 25`).

## Структура

```
build.gradle.kts, settings.gradle.kts
gradle/libs.versions.toml                                  # Version Catalog
src/main/java/ua/kpi/comsys/polyglot/java                  # package-info, LogChunkRequest, LogAnalysisReport, JavaServerLogRepository
src/main/kotlin/ua/kpi/comsys/polyglot/kotlin              # Extensions.kt, ServerTelemetryProcessor.kt
src/main/java/ua/kpi/comsys/java/HybridApp.java            # Java-клієнт
src/test/java, src/test/kotlin                             # JUnit 5 тести
```
