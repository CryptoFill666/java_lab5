package ua.kpi.comsys.polyglot.kotlin

import ua.kpi.comsys.polyglot.java.JavaServerLogRepository

/**
 * Extension-функція для Java-класу. З Java викликається як статичний метод згенерованого класу
 * `ExtensionsKt`: `ExtensionsKt.clusterBadge(repo)`.
 */
fun JavaServerLogRepository.clusterBadge(): String = "=== CLUSTER: ${getClusterRegion()} ==="
