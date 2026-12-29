package no2.worldthreader.thread;

import no2.worldthreader.common.thread.DebugLogFiles;
import no2.worldthreader.common.thread.DiagLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

class DebugFilesTest {
    static String gunzip(Path p) throws Exception {
        try (var in = new GZIPInputStream(Files.newInputStream(p));
             var r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return r.readAllLines().stream().reduce("", (a, b) -> a + b + "\n");
        }
    }

    @Test @Timeout(value = 5, unit = java.util.concurrent.TimeUnit.SECONDS)
    void diagRotatesGzipKeepLimitWithHeader(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("diag.log");
        DiagLog log = new DiagLog(f, 80, 2, "# commit=abc123");
        String line = "x".repeat(50);
        for (int i = 0; i < 6; i++) log.write(line);
        assertTrue(Files.exists(dir.resolve("diag.log.1.gz")));
        assertTrue(Files.exists(dir.resolve("diag.log.2.gz")));
        assertFalse(Files.exists(dir.resolve("diag.log.3.gz")));
        assertTrue(Files.readString(f).startsWith("# commit=abc123"));
        assertTrue(gunzip(dir.resolve("diag.log.1.gz")).contains("xxx"));
    }

    @Test @Timeout(value = 5, unit = java.util.concurrent.TimeUnit.SECONDS)
    void incidentGzipKeepAndFolderCap(@TempDir Path dir) throws Exception {
        Path inc = dir.resolve("incidents");
        for (int i = 0; i < 4; i++) {
            DebugLogFiles.writeIncident(inc, "stall", "body-" + i + "x".repeat(200), 2, 20L * 1024 * 1024, "# commit=abc123");
        }
        try (var s = Files.list(inc)) {
            assertEquals(2, s.filter(p -> p.toString().endsWith(".txt.gz")).count());
        }
        // folder cap: prune oldest until under cap, preserving newest explicit file
        Path keep = DebugLogFiles.writeIncident(inc, "stall", "newest", 10, 20L * 1024 * 1024, "# commit=abc123");
        Path old = dir.resolve("old.log"); Files.writeString(old, "o".repeat(5000));
        old.toFile().setLastModified(System.currentTimeMillis() - 100000);
        DebugLogFiles.pruneFolder(dir, 1024, keep);
        assertTrue(Files.exists(keep));
        assertFalse(Files.exists(old));
    }
}
