package ua.kpi.comsys.polyglot.java;

import org.jspecify.annotations.NullMarked;

@NullMarked
public record LogAnalysisReport(String serverId, int totalErrors, int totalWarnings, long durationMs) {
}
