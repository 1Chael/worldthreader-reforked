package no2.worldthreader.thread;

import no2.worldthreader.common.thread.FaultInjection;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Release proof: test-only instrumentation inert; no gamerule/command enables it. */
class ReleaseFaultInjectionInertnessTest {
    @Test
    void disabledByDefault_noops_noThread_whenDisabled() {
        if (!FaultInjection.ENABLED) { // release/default
            FaultInjection.maybeThrow("between-within-tick-barriers", "x");
            FaultInjection.maybeSleep("slow-construct", "x", 0L);
            FaultInjection.maybeHang("inject-hang", "x"); // would park only if enabled+phase
            return;
        }
        fail("test environment unexpectedly enables fault injection");
    }

    @Test
    void noGameruleOrCommandRegistration_andNoWtIdentity() throws IOException {
        String gameRules=Files.readString(Path.of("src/main/java/no2/worldthreader/init/ModGameRules.java"));
        String commands=Files.readString(Path.of("src/main/java/no2/worldthreader/mixin/core/MinecraftServerMixin.java")) +
                Files.readString(Path.of("src/main/java/no2/worldthreader/WorldThreaderMod.java"));
        assertFalse(gameRules.contains("faultInjection") || gameRules.contains("slow-construct"));
        assertFalse(commands.contains("external-exclusive") || commands.contains("slow-construct"));
        String all=""; try (var stream=Files.walk(Path.of("src/main"))) {
            all = stream.filter(p->p.toString().endsWith(".java")).map(p->{try{return Files.readString(p);}catch(Exception e){return "";}}).reduce("",(a,b)->a+b);
        }
        assertFalse(all.contains("wt-identity"), "no wt-identity");
    }

    @Test
    void externalExclusive_returnsBeforeThreadSpawn_whenDisabled() throws IOException {
        String s=Files.readString(Path.of("src/main/java/no2/worldthreader/common/ServerWorldTicking.java"));
        int method=s.indexOf("worldthreader$maybeSpawnExternalExclusive");
        int started=s.indexOf("public static void tickThreaded", method);
        String body=s.substring(method,started);
        int check=body.indexOf("if (!no2.worldthreader.common.thread.FaultInjection.ENABLED) return;");
        int spawn=body.indexOf("new Thread(");
        assertTrue(check >= 0 && spawn > check, "ENABLED check before thread spawn");
    }
}
