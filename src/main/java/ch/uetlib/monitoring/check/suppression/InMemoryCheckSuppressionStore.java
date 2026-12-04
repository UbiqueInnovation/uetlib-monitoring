package ch.uetlib.monitoring.check.suppression;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps suppressions in memory: they are lost on restart and not shared between instances. Used
 * when no other {@link CheckSuppressionStore} bean is declared.
 */
public class InMemoryCheckSuppressionStore implements CheckSuppressionStore {

    private static final Logger logger =
            LoggerFactory.getLogger(InMemoryCheckSuppressionStore.class);

    private final Map<UUID, CheckSuppression> suppressions = new ConcurrentHashMap<>();
    private final AtomicBoolean warned = new AtomicBoolean();

    @Override
    public List<CheckSuppression> findAll() {
        return suppressions.values().stream()
                .sorted(Comparator.comparing(CheckSuppression::createdAt))
                .toList();
    }

    @Override
    public void save(final CheckSuppression suppression) {
        if (!warned.getAndSet(true)) {
            logger.warn(
                    "Check suppressions are kept in memory: they are lost on restart and not shared"
                            + " between instances. Declare a CheckSuppressionStore bean to persist"
                            + " them.");
        }
        suppressions.put(suppression.id(), suppression);
    }

    @Override
    public void delete(final Collection<UUID> ids) {
        ids.forEach(suppressions::remove);
    }
}
