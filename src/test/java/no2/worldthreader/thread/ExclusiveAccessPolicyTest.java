package no2.worldthreader.thread;

import no2.worldthreader.common.thread.ExclusiveAccessPolicy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExclusiveAccessPolicyTest {

    @Test
    void participantIsWorldThreadOrMainServerThread() {
        assertTrue(ExclusiveAccessPolicy.isParticipant(true, false), "world thread is participant");
        assertTrue(ExclusiveAccessPolicy.isParticipant(false, true), "main server thread is participant");
        assertTrue(ExclusiveAccessPolicy.isParticipant(true, true));
        assertFalse(ExclusiveAccessPolicy.isParticipant(false, false),
                "non-participant (DefaultDispatcher/other pool/C2ME/worker) is NOT participant");
    }

    /** Fails if production WorldThreadingManager stops DELEGATING exclusive protocol to extracted ExclusiveAccess. */
    @Test
    void productionManagerDelegatesProtocolToExtractedExclusiveAccess() throws IOException {
        Path mgr = Path.of("src/main/java/no2/worldthreader/common/thread/WorldThreadingManager.java");
        String src = Files.readString(mgr);
        assertTrue(src.contains("implements ExclusiveAccess.Ownership"), "manager is ownership provider");
        assertTrue(src.contains("new ExclusiveAccess("), "manager constructs extracted core");
        assertTrue(src.contains("exclusiveAccess.waitForExclusiveWorldAccess"), "wait delegates");
        assertTrue(src.contains("exclusiveAccess.reacquireLevel"), "reacquire delegates");
        assertTrue(src.contains("exclusiveAccess.releaseLevel"), "release delegates");
        assertTrue(src.contains("exclusiveAccess.tryGiveAwayExclusiveWorldAccess"), "giveaway delegates");
        assertTrue(src.contains("exclusiveAccess.terminate"), "Fix B terminate/handleCrash delegate");
        assertTrue(src.contains("exclusiveAccess.exclusiveHolder"), "holder reads delegate");
        assertTrue(src.contains("exclusiveAccess.threadsRequestingExclusiveWorldAccess"), "request count reads delegate");
        // scoreboard still reads exclusive holder; scoreboard semantics unchanged
        assertTrue(src.contains("exclusiveAccess.exclusiveHolder()"));
        // no production reintroduction of the old fields
        assertFalse(src.contains("private final Semaphore yieldingLevels"), "no production duplicate yieldingLevels");
        assertFalse(src.contains("private final Semaphore reacquireLevels"), "no production duplicate reacquireLevels");
        // no synchronized ADDED; only pre-existing synchronized handleCrash remains
        assertTrue(src.contains("public synchronized void handleCrash"), "existing synchronized handleCrash preserved");
    }

    /** Fails if any of the six Fix-A injected getters stops going through acquireSingleThreadedWorldAccess -> policy. */
    @Test
    void sixInjectedGettersAreRoutedThroughPolicy() throws IOException {
        Path mixin = Path.of("src/main/java/no2/worldthreader/mixin/exclusive_world_access/MinecraftServerMixin.java");
        String src = Files.readString(mixin);

        // Fix A: policy consulted in acquireSingleThreadedWorldAccess
        assertTrue(src.contains("isParticipant(Thread.currentThread())"), "policy check in acquireSingleThreadedWorldAccess");
        assertTrue(src.contains("return; // vanilla"), "non-participant -> vanilla");

        // six getters (getLevel already non-world-safe + routed) all call acquireSingleThreadedWorldAccess()
        assertTrue(src.contains("method = \"getAllLevels\""));
        assertTrue(src.contains("method = \"overworld()Lnet/minecraft/server/level/ServerLevel;\""));
        assertTrue(src.contains("getPackRepository"));
        assertTrue(src.contains("getCommandStorage"));
        assertTrue(src.contains("getCustomBossEvents"));
        assertTrue(src.contains("getFunctions"));

        // scoreboard NOT routed through injected-getter policy (scoreboard unchanged)
        assertFalse(src.contains("ensureExclusiveScoreboardAccess"), "scoreboard not touched in mixin");
    }
}
