package no2.worldthreader.thread;

import no2.worldthreader.commands.WorldThreaderCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class ReportZipTest {

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void redactIpsRemovesIpv4AndIpv6() {
        String in = "connect from 203.0.113.7 and 2001:db8::1 and [2001:db8:85a3::8a2e:370:7334]:25565 end";
        String out = WorldThreaderCommand.redactIps(in);
        assertFalse(out.contains("203.0.113.7"), out);
        assertFalse(out.contains("2001:db8"), out);
        assertTrue(out.contains("<redacted-ip>"), out);
        assertEquals("no ips here", WorldThreaderCommand.redactIps("no ips here"));
    }

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void reportZipContainsVersionsModsDebugAndRedactedLog(@TempDir Path dir) throws Exception {
        Path debug = dir.resolve("debug/worldthreader");
        Files.createDirectories(debug.resolve("incidents"));
        Files.writeString(debug.resolve("diag.log"), "WT-WAIT from 198.51.100.23\n");
        Files.writeString(debug.resolve("incidents/x.txt"), "incident\n");
        Path latest = dir.resolve("logs/latest.log");
        Files.createDirectories(latest.getParent());
        Files.writeString(latest, "joined from 192.0.2.55\n");

        Path zip = dir.resolve("report.zip");
        WorldThreaderCommand.writeReport(zip, debug, latest, "versions-v1", "mods-v1");

        try (ZipFile zf = new ZipFile(zip.toFile())) {
            assertNotNull(zf.getEntry("versions.txt"));
            assertNotNull(zf.getEntry("mods.txt"));
            assertNotNull(zf.getEntry("logs/latest.log"));
            assertNotNull(zf.getEntry("debug/diag.log"));
            assertNotNull(zf.getEntry("debug/incidents/x.txt"));
            String log = new String(zf.getInputStream(zf.getEntry("logs/latest.log")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertFalse(log.contains("192.0.2.55"), log);
            assertTrue(log.contains("<redacted-ip>"), log);
            String diag = new String(zf.getInputStream(zf.getEntry("debug/diag.log")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertFalse(diag.contains("198.51.100.23"), diag);
        }
    }

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void successiveReportsExcludeTheirOwnAndPreviousArchives(@TempDir Path dir) throws Exception {
        Path debug = dir.resolve("debug/worldthreader");
        Files.createDirectories(debug);
        Files.writeString(debug.resolve("diag.txt"), "diagnostic\n");
        Path latest = dir.resolve("logs/latest.log");
        Files.createDirectories(latest.getParent());
        Files.writeString(latest, "latest\n");

        Path first = debug.resolve("report-first.zip");
        WorldThreaderCommand.writeReport(first, debug, latest, "versions-v1", "mods-v1");
        try (ZipFile zf = new ZipFile(first.toFile())) {
            assertNull(zf.getEntry("debug/report-first.zip"), "a report must not include itself");
        }

        Path second = debug.resolve("report-second.zip");
        WorldThreaderCommand.writeReport(second, debug, latest, "versions-v2", "mods-v2");
        try (ZipFile zf = new ZipFile(second.toFile())) {
            assertNull(zf.getEntry("debug/report-first.zip"), "a report must not include prior reports");
            assertNull(zf.getEntry("debug/report-second.zip"), "a report must not include itself");
            assertNotNull(zf.getEntry("debug/diag.txt"));
        }
    }
}
