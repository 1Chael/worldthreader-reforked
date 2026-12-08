package no2.worldthreader.thread;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Startup safe-publication contract. Fails on HEAD before fix. */
class WorldThreadingStartupRaceTest {

    private static final Path MGR = Path.of(
            "src/main/java/no2/worldthreader/common/thread/WorldThreadingManager.java");
    private static final Path SET = Path.of(
            "src/main/java/no2/worldthreader/common/thread/WorldThreadSet.java");
    private static final Path EXCL = Path.of(
            "src/main/java/no2/worldthreader/common/thread/ExclusiveAccess.java");

    @Test
    void exclusiveAccessAssignedBeforeStartAll_andStartAllLast() throws IOException {
        String mgr = Files.readString(MGR);
        int assign = mgr.indexOf("this.exclusiveAccess = new ExclusiveAccess");
        int start = mgr.indexOf("this.worldThreadSet.startAll();");
        assertTrue(assign >= 0, "exclusiveAccess constructed");
        assertTrue(start >= 0, "startAll called");
        assertTrue(assign < start, "exclusiveAccess before startAll");
        // startAll must be last constructor statement (safe publication). Only
        // try/catch watchdog before it is okay; nothing after startAll in ctor.
        String tail = mgr.substring(start, mgr.indexOf("public void worldthreader$touch"));
        assertTrue(!tail.contains("this.exclusiveAccess ="), "no assignment after startAll");
        assertTrue(!tail.contains("this.worldThreadSet ="), "no worldThreadSet assignment after startAll");
        assertTrue(!tail.contains("this.worldThreadSet.register"), "no registration after startAll");
    }

    @Test
    void noThisEscapeDuringExclusiveAccessConstruction_beforeThreadsStart() throws IOException {
        String excl = Files.readString(EXCL);
        // Constructor only assigns; no ownership.* callback during construction.
        String ctor = excl.substring(excl.indexOf("public ExclusiveAccess("),
                excl.indexOf("public boolean isParticipant"));
        assertTrue(!ctor.contains("ownership."), "ExclusiveAccess must not call back during construction");
        String mgr = Files.readString(MGR);
        int start = mgr.indexOf("this.worldThreadSet.startAll();");
        String beforeStart = mgr.substring(0, start);
        assertTrue(beforeStart.contains("this.exclusiveAccess = new ExclusiveAccess("),
                "this escapes into ExclusiveAccess only after fields ready, before threads start");
    }

    @Test
    void startAllPublishesCompletedMapsAndStartsOnce() throws IOException {
        String set = Files.readString(SET);
        assertTrue(set.contains("this.started = true;"), "started set before starting");
        assertTrue(set.contains("for (Thread thread : this.pending)"), "pending started");
        // registration prohibited after start
        assertTrue(set.contains("Cannot register a thread after startup!"));
    }
}
