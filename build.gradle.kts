plugins {
    java
    application
    alias(libs.plugins.kotlin.jvm)
    jacoco
}

group = "ua.kpi.comsys"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    // Nullability-розмітка (JSpecify): @NullMarked, @Nullable, ...
    implementation(libs.jspecify)

    // Корутини: core + міст до CompletableFuture (kotlinx-coroutines-jdk8)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.jdk8)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// Java 25 LTS: Gradle знайде локальну JDK 25 або сам завантажить її (див. settings.gradle.kts).
// jvmToolchain налаштовує одразу і javac, і Kotlin (jvmTarget = 25) -> байткод major version 69.
kotlin {
    jvmToolchain(25)
    compilerOptions {
        // JSpecify-анотації з Java сприймаються як суворі типи Kotlin: String? замість String!
        freeCompilerArgs.add("-Xjspecify-annotations=strict")
    }
}

application {
    mainClass = "ua.kpi.comsys.java.HybridApp"
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

jacoco {
    toolVersion = libs.versions.jacoco.get()
}

tasks.test {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required = true
        html.required = true
    }
}
