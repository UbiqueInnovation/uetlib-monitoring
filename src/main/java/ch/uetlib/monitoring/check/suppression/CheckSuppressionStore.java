package ch.uetlib.monitoring.check.suppression;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Stores the current {@link CheckSuppression}s. Ended suppressions are deleted.
 *
 * <p>Defaults to an {@link InMemoryCheckSuppressionStore}; declare a bean of this type to persist
 * suppressions and share them between instances.
 */
public interface CheckSuppressionStore {

    List<CheckSuppression> findAll();

    void save(CheckSuppression suppression);

    /** Deletes the suppressions with the given ids. Unknown ids are ignored. */
    void delete(Collection<UUID> ids);
}
