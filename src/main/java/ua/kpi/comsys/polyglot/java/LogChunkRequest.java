package ua.kpi.comsys.polyglot.java;

import java.util.Objects;
import org.jspecify.annotations.NullMarked;

@NullMarked
public record LogChunkRequest(String serverId, int startChunk, int endChunk) {

    public LogChunkRequest {
        Objects.requireNonNull(serverId, "Server ID required");
        if (startChunk < 0 || endChunk < startChunk) {
            throw new IllegalArgumentException("Invalid chunk boundaries");
        }
    }
}
