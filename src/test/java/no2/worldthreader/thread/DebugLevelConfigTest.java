package no2.worldthreader.thread;

import no2.worldthreader.common.WorldThreaderConfig;
import no2.worldthreader.common.thread.DebugLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DebugLevelConfigTest {
    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void defaultsToBasicAnd20MbCap(@TempDir Path dir) throws Exception {
        Path p = dir.resolve("c.json");
        WorldThreaderConfig c = WorldThreaderConfig.read(p);
        assertEquals(DebugLevel.BASIC, c.debugLevel());
        assertEquals(20, c.debugFolderCapMb());
        c.setDebugLevel(DebugLevel.DETAIL);
        c.setDebugFolderCapMb(7);
        c.write(p);
        WorldThreaderConfig r = WorldThreaderConfig.read(p);
        assertEquals(DebugLevel.DETAIL, r.debugLevel());
        assertEquals(7, r.debugFolderCapMb());
        assertTrue(Files.readString(p).contains("\"debugLevel\":\"detail\""));
    }

    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void legacyBooleanMapsTrueToDetailFalseToBasic(@TempDir Path dir) throws Exception {
        Path p = dir.resolve("c.json");
        Files.writeString(p, "{\"debug\":true}");
        assertEquals(DebugLevel.DETAIL, WorldThreaderConfig.read(p).debugLevel());
        Files.writeString(p, "{\"debug\":false}");
        assertEquals(DebugLevel.BASIC, WorldThreaderConfig.read(p).debugLevel());
        assertEquals(DebugLevel.OFF, DebugLevel.parse("off").orElseThrow());
        assertEquals(DebugLevel.BASIC, DebugLevel.parse("basic").orElseThrow());
        assertTrue(DebugLevel.parse("bogus").isEmpty());
    }
}
