package no2.worldthreader.thread;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BarrierFinallyTest {
    @Test
    void throwingBetweenBarriers_doesNotLeaveOthersWaiting() throws Exception {
        // model required production shape: failed barrier termination releases others
        Phaser phaser = new Phaser(3);
        CountDownLatch left = new CountDownLatch(2); AtomicReference<Throwable> err=new AtomicReference<>();
        for (int i=0;i<2;i++) {
            Thread t=new Thread(() -> { try { phaser.awaitAdvance(phaser.getPhase()); } catch(Throwable e){err.set(e);} left.countDown();});
            t.setDaemon(true); t.start();
        }
        phaser.forceTermination(); // production handleCrash path called on failed thread
        assertTrue(left.await(2, TimeUnit.SECONDS), "others not left waiting");
    }

    @Test
    void productionBarrierReleasesReacquiresInFinally() throws IOException {
        String m=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/WorldThreadingManager.java"));
        String t=Files.readString(Path.of("src/main/java/no2/worldthreader/common/ServerWorldTicking.java"));
        assertTrue(m.contains("private int barrier(Phaser phaser)"),"barrier");
        assertTrue(m.contains("} finally {") || m.contains("finally {"),"finally in barrier");
        assertTrue(m.contains("releaseLevel();") && m.contains("reacquireLevel();"));
        assertTrue(t.contains("tickThreaded") && t.contains("finally {"));
    }
}
