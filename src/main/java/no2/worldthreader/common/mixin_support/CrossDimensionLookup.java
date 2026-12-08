package no2.worldthreader.common.mixin_support;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Cross-dimension entity lookup with revalidation after exclusive world access (R-06).
 *
 * <p>When an entity is not in the caller's level, the owner level is looked up in the
 * per-tick interdimensional snapshot. Acquiring exclusive world access may block for a while,
 * and the entity can teleport again in that window, so the owner must be looked up again once
 * exclusive access is held. The result is then checked against that (fresh) owner and against
 * removal before it is returned.
 */
public final class CrossDimensionLookup {

    /**
     * Access to one candidate owner level.
     */
    public interface OwnerAccess<T> {
        /**
         * Looks the UUID up in this owner level. Only called while exclusive world access is
         * held.
         */
        T lookup(UUID uuid);

        /**
         * @return whether the entity still belongs to this owner level.
         */
        boolean isInOwner(T entity);
    }

    @FunctionalInterface
    public interface OwnerLookup<T> {
        /**
         * @return the level that claims the UUID, or {@code null} if no other level does.
         */
        OwnerAccess<T> findOwner();
    }

    /**
     * @param uuid                entity UUID
     * @param sameLevelLookup     lookup in the caller's own level (safe without exclusive access)
     * @param findOwner           finds the other level that claims the UUID
     * @param acquireExclusiveAccess blocks until exclusive world access is held
     * @param isRemoved           whether a resolved entity has been removed
     */
    public static <T> T lookup(UUID uuid,
                               Supplier<? extends T> sameLevelLookup,
                               OwnerLookup<T> findOwner,
                               Runnable acquireExclusiveAccess,
                               java.util.function.Predicate<? super T> isRemoved) {
        T entity = sameLevelLookup.get();
        if (entity != null) {
            return entity;
        }

        // Avoid paying for exclusive access if no other level knows the UUID.
        if (findOwner.findOwner() == null) {
            return null;
        }

        acquireExclusiveAccess.run();

        // The entity may have moved while we were waiting for exclusive access: re-resolve the
        // owner and revalidate instead of using the pre-wait answer.
        OwnerAccess<T> owner = findOwner.findOwner();
        if (owner == null) {
            return null;
        }
        T resolved = owner.lookup(uuid);
        if (resolved == null || isRemoved.test(resolved) || !owner.isInOwner(resolved)) {
            return null;
        }
        return resolved;
    }
}
