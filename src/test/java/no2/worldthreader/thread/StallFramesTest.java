package no2.worldthreader.thread;

import no2.worldthreader.common.thread.StallWatchdog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StallFramesTest {

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void framesAreClassMethodOnlyAndCappedAt32() {
        StackTraceElement[] stack = new StackTraceElement[40];
        for (int i = 0; i < stack.length; i++) {
            stack[i] = new StackTraceElement("a.b.C" + i, "m" + i, "ignored.java", 99);
        }
        String formatted = StallWatchdog.formatFrames(stack, 32);
        String[] lines = formatted.split("\n");
        assertEquals(32, lines.length);
        assertEquals("    at a.b.C0.m0", lines[0]);
        assertFalse(formatted.contains("ignored.java"), "file names must not leak");
        assertFalse(formatted.contains(":99"), "line numbers must not leak");
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void shortStackIsNotTruncated() {
        StackTraceElement[] stack = {new StackTraceElement("x.Y", "run", "Y.java", 1)};
        assertEquals("    at x.Y.run", StallWatchdog.formatFrames(stack, 32));
        assertTrue(StallWatchdog.formatFrames(stack, 32).startsWith("    at "));
    }
}
