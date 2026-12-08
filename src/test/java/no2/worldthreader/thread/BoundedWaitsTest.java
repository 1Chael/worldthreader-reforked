package no2.worldthreader.thread;

import org.junit.jupiter.api.Test;
import no2.worldthreader.common.thread.ExclusiveAccess;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BoundedWaitsTest {
    @Test
    void stuckHolder_expires_andReports() throws Exception {
        AtomicBoolean timedOut = new AtomicBoolean(); AtomicReference<String> msg = new AtomicReference<>();
        ExclusiveAccess.Ownership ownership = new ExclusiveAccess.Ownership() {
            public void setOwner(Thread owner) {} public void resetOwnership() {}
            public void onTimeout(String message) { timedOut.set(true); msg.set(message); throw new RuntimeException(message); }
        };
        ExclusiveAccess ex = new ExclusiveAccess(() -> 1, t -> false, t -> true, ownership); ex.setTimeoutNanos(1_000_000L);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                assertThrows(RuntimeException.class, () -> ex.waitForExclusiveWorldAccess(false)));
        assertTrue(timedOut.get()); assertTrue(msg.get().contains("waitForExclusiveWorldAccess"));
    }

    @Test
    void noUnboundedWaits_boundedWatchdogCrash() throws IOException {
        String ex=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/ExclusiveAccess.java"));
        String wt=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/WorldThreadingManager.java"));
        String wd=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/StallWatchdog.java"));
        assertFalse(ex.contains("acquireUninterruptibly")); assertFalse(wt.contains("awaitAdvance("));
        assertTrue(wt.contains("awaitAdvanceInterruptibly")); assertTrue(wt.contains("barrierExpired"));
        assertTrue(wt.contains("handleCrash") && wt.contains("watchdog.reportNow")); assertTrue(wd.contains("reportNow"));
    }
}
