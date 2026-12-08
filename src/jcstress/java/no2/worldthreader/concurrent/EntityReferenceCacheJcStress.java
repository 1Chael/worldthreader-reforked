package no2.worldthreader.concurrent;

import com.mojang.datafixers.util.Either;
import net.minecraft.world.level.entity.UniquelyIdentifyable;
import no2.worldthreader.common.mixin_support.EntityReferenceCache;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

import java.util.UUID;

/**
 * R-03 publication race. The same {@code EntityReference} is resolved by the overworld and the
 * nether thread at the same time. Either thread may win the cache publication; neither may ever
 * observe an entity belonging to the other dimension.
 *
 * <p>Run with {@code ./gradlew jcstress}.
 */
@JCStressTest
@Outcome(id = "1, 1", expect = Expect.ACCEPTABLE, desc = "both actors saw only their own dimension")
@Outcome(id = "0, 1", expect = Expect.FORBIDDEN, desc = "overworld actor saw a foreign entity")
@Outcome(id = "1, 0", expect = Expect.FORBIDDEN, desc = "nether actor saw a foreign entity")
@Outcome(id = "0, 0", expect = Expect.FORBIDDEN, desc = "both actors saw a foreign entity")
@State
public class EntityReferenceCacheJcStress {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();
    private final FakeEntity overworld = new FakeEntity("overworld");
    private final FakeEntity nether = new FakeEntity("nether");

    public EntityReferenceCacheJcStress() {
        // Start from the unresolved state so both actors race on the same publication.
        this.cache.seed(Either.left(ID));
    }

    @Actor
    public void overworld(II_Result result) {
        result.r1 = check(this.cache.get(candidate -> candidate.isIn(this.overworld), uuid -> this.overworld), this.overworld);
    }

    @Actor
    public void nether(II_Result result) {
        result.r2 = check(this.cache.get(candidate -> candidate.isIn(this.nether), uuid -> this.nether), this.nether);
    }

    private static int check(FakeEntity resolved, FakeEntity expected) {
        return resolved == null || resolved == expected ? 1 : 0;
    }

    private static final class FakeEntity implements UniquelyIdentifyable {

        private final String dimension;

        private FakeEntity(String dimension) {
            this.dimension = dimension;
        }

        private boolean isIn(FakeEntity other) {
            return this.dimension.equals(other.dimension);
        }

        @Override
        public UUID getUUID() {
            return ID;
        }

        @Override
        public boolean isRemoved() {
            return false;
        }
    }
}
