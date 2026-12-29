package no2.worldthreader.thread;

import no2.worldthreader.common.thread.DiagLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagLogTest {

    @TempDir
    Path tempDir;

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void rotatesAtLimitKeepingOneBackup() throws Exception {
        Path file = tempDir.resolve("worldthreader_reforked-diag.log");
        DiagLog log = new DiagLog(file, 64);
        String line = "x".repeat(40);
        log.write(line);
        log.write(line);
        log.write(line);
        Path rotated = tempDir.resolve("worldthreader_reforked-diag.log.1.gz");
        assertTrue(Files.exists(rotated), "rotated file missing");
        assertTrue(DebugFilesTest.gunzip(rotated).contains("x".repeat(40)));
        assertTrue(Files.size(file) <= 64 + line.length() + 1, "active file exceeds one line over the limit");
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(content.contains("x".repeat(80)), "old content should have rotated out");
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void appendsLines() throws Exception {
        Path file = tempDir.resolve("worldthreader_reforked-diag.log");
        DiagLog log = new DiagLog(file, 4096);
        log.write("WT-WAIT seq=1");
        assertEquals("WT-WAIT seq=1\n", Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(2 * 1024 * 1024, DiagLog.DEFAULT_MAX_BYTES);
    }
}
