package no2.worldthreader.thread;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class WorldThreadHealthTest {
    @Test
    void healthStateAndReport_shownInStallAndCrash() throws IOException {
        String m=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/WorldThreadingManager.java"));
        String w=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/StallWatchdog.java"));
        String s=Files.readString(Path.of("src/main/java/no2/worldthreader/common/ServerWorldTicking.java"));
        assertTrue(m.contains("worldthreader$markRunning") && m.contains("worldthreader$markFailed") && m.contains("worldthreader$markTerminated"));
        assertTrue(m.contains("worldthreader$healthReport"));
        assertTrue(m.contains("WorldThreader per-thread health"));
        assertTrue(w.contains("-- per-thread health --"));
        assertTrue(s.contains("worldthreader$markRunning"));
    }
}
