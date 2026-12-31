package no2.worldthreader.thread;

import no2.worldthreader.common.thread.WorldThreadingManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PlayerAttachmentCopyTest {
    static class FakeEntity {
        private Map<String, Object> dataAttachments;
    }

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void copiesAttachmentMapToNewInstance() {
        FakeEntity oldE = new FakeEntity();
        FakeEntity newE = new FakeEntity();
        Map<String, Object> map = new IdentityHashMap<>();
        map.put("k", "ATTACHOK");
        oldE.dataAttachments = map;
        assertTrue(WorldThreadingManager.copyEntityField(oldE, newE, "dataAttachments"));
        assertSame(map, newE.dataAttachments);
    }

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void missingOrNullFieldIsNoOp() {
        FakeEntity oldE = new FakeEntity();
        FakeEntity newE = new FakeEntity();
        assertFalse(WorldThreadingManager.copyEntityField(oldE, newE, "noSuchField"));
        assertTrue(WorldThreadingManager.copyEntityField(oldE, newE, "dataAttachments"));
        assertNull(newE.dataAttachments);
    }
}
