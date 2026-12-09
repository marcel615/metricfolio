package io.metricfolio.lab.collect;

import io.metricfolio.lab.support.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/** Preserves complete original JSONL records, including their line endings, up to the capture cutoff. */
final class SessionLogSnapshot {

    private SessionLogSnapshot() {
    }

    static void copy(Path source, Path destination, Instant cutoff) throws IOException {
        byte[] bytes = Files.readAllBytes(source);
        try (var out = Files.newOutputStream(destination)) {
            int start = 0;
            boolean inWindow = true;
            for (int end = 0; end < bytes.length; end++) {
                if (bytes[end] != '\n') {
                    continue;
                }
                Instant at = timestamp(bytes, start, end);
                if (at != null) {
                    inWindow = !at.isAfter(cutoff);
                }
                if (inWindow) {
                    out.write(bytes, start, end - start + 1);
                }
                start = end + 1;
            }
            // Active provider logs may end in a partially written record.
            if (start < bytes.length) {
                Instant at = timestamp(bytes, start, bytes.length);
                if (at != null && !at.isAfter(cutoff)) {
                    out.write(bytes, start, bytes.length - start);
                }
            }
        }
    }

    private static Instant timestamp(byte[] bytes, int start, int end) {
        try {
            String line = new String(bytes, start, end - start, StandardCharsets.UTF_8);
            return CodexLogParser.parseInstant(Json.tree(line).path("timestamp").asString(null));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
