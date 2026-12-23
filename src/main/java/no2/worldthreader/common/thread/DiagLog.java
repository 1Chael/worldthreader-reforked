package no2.worldthreader.common.thread;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Bounded diagnostic file (2 MB + one 2 MB rotation). Single writer by contract: only the
 * stall-watchdog thread calls {@link #write(String)}. Requesters publish volatile snapshots;
 * the watchdog reads them. No locks anywhere in this path.
 */
public final class DiagLog {

    public static final int DEFAULT_MAX_BYTES = 2 * 1024 * 1024;

    private final Path file;
    private final int maxBytes;
    private long bytes;

    public DiagLog(Path file, int maxBytes) {
        this.file = file;
        this.maxBytes = Math.max(1, maxBytes);
        try {
            this.bytes = Files.exists(file) ? Files.size(file) : 0L;
        } catch (IOException ignored) {
            this.bytes = 0L;
        }
    }

    public void write(String line) {
        try {
            byte[] payload = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (Files.exists(this.file) && this.bytes + payload.length > this.maxBytes) {
                rotate();
            }
            Files.write(this.file, payload, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            this.bytes += payload.length;
        } catch (IOException | RuntimeException ignored) {
            // Diagnostics must never affect the server.
        }
    }

    private void rotate() throws IOException {
        Path rotated = this.file.resolveSibling(this.file.getFileName() + ".1");
        Files.move(this.file, rotated, StandardCopyOption.REPLACE_EXISTING);
        this.bytes = 0L;
    }
}
