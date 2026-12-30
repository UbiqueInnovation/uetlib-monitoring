package ch.uetlib.monitoring.check.suppression;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Stores the current {@link CheckSuppression}s. Ended suppressions are deleted.
 *
 * <p>Defaults to an {@link InMemoryCheckSuppressionStore}. Declare a bean of this type to persist
 * suppressions. Configure bounded database connection and query timeouts for persistent stores.
 */
public interface CheckSuppressionStore {

    List<CheckSuppression> findAll();

    /** Returns unexpired entries. Override this method to filter by expiry in the store query. */
    default List<CheckSuppression> findActive(final Instant now) {
        return findAll().stream().filter(suppression -> !suppression.isExpired(now)).toList();
    }

    void save(CheckSuppression suppression);

    /** Deletes the suppressions with the given ids. Unknown ids are ignored. */
    void delete(Collection<UUID> ids);
}
