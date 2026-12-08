package no2.worldthreader.concurrent;

import no2.worldthreader.common.thread.RollingWindow;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

/** Single-writer snapshot may be slightly inconsistent but never null / negative / invalid. */
@JCStressTest
@Outcome(id = "1, 1", expect = Expect.ACCEPTABLE, desc = "writer + reader observed valid snapshots")
@Outcome(id = "1, 0", expect = Expect.FORBIDDEN, desc = "reader observed invalid snapshot")
@Outcome(id = "0, 0", expect = Expect.FORBIDDEN, desc = "writer failed")
@Outcome(id = "0, 1", expect = Expect.FORBIDDEN, desc = "unexpected")
@State
public class RollingWindowSnapshotJcStress {
    private final RollingWindow window = new RollingWindow(32);

    @Actor
    public void writer(II_Result result) {
        for (int i = 0; i < 100; i++) window.add(i);
        result.r1 = 1;
    }

    @Actor
    public void reader(II_Result result) {
        int ok = 1;
        for (int i = 0; i < 100; i++) {
            RollingWindow.Snapshot s = window.snapshot();
            if (s == null || s.last() < 0 || s.mean() < 0 || s.max() < 0 || s.p95() < 0
                    || s.total() < 0 || s.ticks() < 0 || s.windowTicks() < 0 || s.windowMean() < 0 || s.windowMax() < 0) {
                ok = 0; break;
            }
        }
        result.r2 = ok;
    }
}
