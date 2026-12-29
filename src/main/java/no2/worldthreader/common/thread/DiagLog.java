package no2.worldthreader.common.thread;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.List;

/**
 * Bounded diagnostic file (2 MB, gzip rotations kept, default 5). Single writer by
 * contract: only the stall-watchdog thread calls {@link #write(String)}. Requesters
 * publish volatile snapshots; the watchdog reads them. No locks anywhere in this path.
 */
public final class DiagLog {

    public static final int DEFAULT_MAX_BYTES = 2 * 1024 * 1024;
    public static final int DEFAULT_KEEP = 5;

    private final Path file;
    private final int maxBytes;
    private final int keep;
    private final String header;
    private long bytes;
    private boolean headerWritten;

    public DiagLog(Path file, int maxBytes) {
        this(file, maxBytes, 1, null);
    }

    public DiagLog(Path file, int maxBytes, String header) {
        this(file, maxBytes, DEFAULT_KEEP, header);
    }

    public DiagLog(Path file, int maxBytes, int keep, String header) {
        this.file = file;
        this.maxBytes = Math.max(1, maxBytes);
        this.keep = Math.max(0, keep);
        this.header = header;
        try {
            this.bytes = Files.exists(file) ? Files.size(file) : 0L;
            this.headerWritten = this.bytes > 0;
        } catch (IOException ignored) {
            this.bytes = 0L;
        }
    }

    public void write(String line) {
        try {
            if (this.file.getParent() != null) Files.createDirectories(this.file.getParent());
            ensureHeader();
            byte[] payload = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (Files.exists(this.file) && this.bytes + payload.length > this.maxBytes) {
                rotate();
                ensureHeader();
            }
            Files.write(this.file, payload, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            this.bytes += payload.length;
        } catch (IOException | RuntimeException ignored) {
            // Diagnostics must never affect the server.
        }
    }

    private void ensureHeader() throws IOException {
        if (this.headerWritten || this.header == null || this.header.isBlank()) {
            this.headerWritten = true;
            return;
        }
        byte[] h = (this.header + "\n").getBytes(StandardCharsets.UTF_8);
        Files.write(this.file, h, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        this.bytes += h.length;
        this.headerWritten = true;
    }

    private void rotate() throws IOException {
        if (this.keep <= 0) {
            Files.deleteIfExists(this.file);
            this.bytes = 0L;
            this.headerWritten = false;
            return;
        }
        // Shift .2.gz -> .3.gz ... then current -> .1.gz, delete beyond keep.
        for (int i = this.keep - 1; i >= 1; i--) {
            Path from = rotated(i);
            Path to = rotated(i + 1);
            if (Files.exists(from)) Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
        byte[] content = Files.readAllBytes(this.file);
        DebugLogFiles.writeGzip(rotated(1), new String(content, StandardCharsets.UTF_8));
        Files.deleteIfExists(this.file);
        pruneRotated();
        this.bytes = 0L;
        this.headerWritten = false;
    }

    private Path rotated(int i) {
        return this.file.resolveSibling(this.file.getFileName() + "." + i + ".gz");
    }

    private void pruneRotated() {
        try {
            Path parent = this.file.getParent();
            if (parent == null) return;
            String prefix = this.file.getFileName().toString() + ".";
            List<Path> all;
            try (var stream = Files.list(parent)) {
                all = stream.<Path>filter(p -> p.getFileName().toString().startsWith(prefix)
                        && p.getFileName().toString().endsWith(".gz"))
                        .sorted(Comparator.comparingLong((Path p) -> {
                            try { return Files.getLastModifiedTime(p).toMillis(); } catch (Exception e) { return 0L; }
                        }).reversed()).toList();
            }
            for (int i = this.keep; i < all.size(); i++) {
                try { Files.deleteIfExists(all.get(i)); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }
}
