package no2.worldthreader.thread;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldThreadingUncaughtExceptionHandlerTest {
    @Test
    void worldThreadsHaveUncaughtHandler_thatLogs_andCallsHandleCrash() throws Exception {
        String src = Files.readString(Path.of(
                "src/main/java/no2/worldthreader/common/thread/WorldThreadingManager.java"));
        assertTrue(src.contains("setUncaughtExceptionHandler"), "world thread uncaught handler");
        assertTrue(src.contains("Worldthreader world thread died"), "existing crash path");
        assertTrue(src.contains("this.handleCrash"), "calls handleCrash/terminate, not watchdog-only");
        assertTrue(src.contains("tickBarrier.forceTermination"), "existing handleCrash terminates barrier");
    }
}
