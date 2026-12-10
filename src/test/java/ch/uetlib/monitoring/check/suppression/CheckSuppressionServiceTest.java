package ch.uetlib.monitoring.check.suppression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.uetlib.monitoring.check.ItemizedStatusCheck;
import ch.uetlib.monitoring.check.StatusCheck;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.models.SimpleCheckItem;
import ch.uetlib.monitoring.check.suppression.CheckSuppression.Until;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

class CheckSuppressionServiceTest {

    private static final Instant EXPIRY = Instant.now().plus(Duration.ofDays(1));

    private InMemoryCheckSuppressionStore store;
    private CheckSuppressionService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryCheckSuppressionStore();
        service = serviceWith(store, new JobCheck(), new OtherCheck());
    }

    @Test
    void create() {
        final var expiresAt = Instant.now().plus(Duration.ofHours(1));

        final var suppression =
                service.create("JobCheck", "job:a", Until.PASSED, expiresAt, "known issue");

        assertThat(suppression.checkName()).isEqualTo("JobCheck");
        assertThat(suppression.itemKey()).isEqualTo("job:a");
        assertThat(suppression.until()).isEqualTo(Until.PASSED);
        assertThat(suppression.expiresAt()).isEqualTo(expiresAt);
        assertThat(suppression.comment()).isEqualTo("known issue");
        assertThat(service.active()).containsExactly(suppression);
    }

    @Test
    void createValidates() {
        assertThatThrownBy(() -> service.create("UnknownCheck", null, Until.MANUAL, EXPIRY, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create("JobCheck", null, Until.MANUAL, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("expiresAt must be in the future.");
        assertThatThrownBy(() -> service.create(null, null, Until.MANUAL, EXPIRY, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create("OtherCheck", "job:a", Until.MANUAL, EXPIRY, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Check OtherCheck does not report items.");
        assertThatThrownBy(() ->
                        service.create(
                                "JobCheck",
                                null,
                                Until.MANUAL,
                                Instant.now().minusSeconds(1),
                                null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(service.active()).isEmpty();
    }

    @Test
    void createRejectsAmbiguousCheckName() {
        final var serviceWithDuplicateNames = serviceWith(store, new JobCheck(), new JobCheck());

        assertThatThrownBy(() ->
                        serviceWithDuplicateNames.create(
                                "JobCheck", null, Until.PASSED, EXPIRY, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Multiple checks are named JobCheck.");
        assertThat(store.findAll()).isEmpty();
    }

    @Test
    void createForItemInEveryCheck() {
        assertThatThrownBy(() -> service.create(null, "job:a", Until.PASSED, EXPIRY, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("PASSED suppressions require a checkName.");

        final var suppression = service.create(null, "job:a", Until.MANUAL, EXPIRY, null);

        assertThat(service.active()).containsExactly(suppression);
    }

    @Test
    void readsLeaveExpiredRowsAndCreateCleansThemUp() {
        final var expired =
                new CheckSuppression(
                        UUID.randomUUID(),
                        "JobCheck",
                        null,
                        Until.MANUAL,
                        Instant.now().minusSeconds(1),
                        null,
                        Instant.now().minus(Duration.ofDays(1)));
        store.save(expired);
        assertThat(service.activeForChecks()).isEmpty();
        assertThat(service.active()).isEmpty();
        assertThat(store.findAll()).containsExactly(expired);

        final var active = service.create("JobCheck", null, Until.MANUAL, EXPIRY, null);

        assertThat(service.active()).containsExactly(active);
        assertThat(store.findAll()).containsExactly(active);
    }

    @Test
    void cleanupFailureKeepsActiveSuppressions() {
        final var expired =
                new CheckSuppression(
                        UUID.randomUUID(),
                        "JobCheck",
                        null,
                        Until.MANUAL,
                        Instant.EPOCH,
                        null,
                        Instant.EPOCH);
        final var active = service.create("JobCheck", null, Until.MANUAL, EXPIRY, null);
        final var storeWithFailedCleanup = mock(CheckSuppressionStore.class);
        when(storeWithFailedCleanup.findActive(any())).thenReturn(List.of(active));
        when(storeWithFailedCleanup.findAll()).thenReturn(List.of(expired, active));
        doThrow(new IllegalStateException("cleanup unavailable"))
                .when(storeWithFailedCleanup)
                .delete(Set.of(expired.id()));
        final var serviceWithFailedCleanup = serviceWith(storeWithFailedCleanup, new JobCheck());

        final var created =
                serviceWithFailedCleanup.create("JobCheck", null, Until.MANUAL, EXPIRY, null);

        verify(storeWithFailedCleanup).save(created);
        verify(storeWithFailedCleanup).delete(Set.of(expired.id()));
        assertThat(serviceWithFailedCleanup.activeForChecks()).containsExactly(active);
        assertThat(serviceWithFailedCleanup.revoke(expired.id())).isFalse();
    }

    @Test
    void legacyEntryCanBeRevokedButCannotMuteChecks() {
        final var legacy =
                new CheckSuppression(
                        UUID.randomUUID(),
                        "JobCheck",
                        null,
                        Until.PASSED,
                        null,
                        null,
                        Instant.EPOCH);
        store.save(legacy);

        assertThat(service.active()).containsExactly(legacy);
        assertThat(service.activeForChecks()).isEmpty();
        assertThat(service.revoke(legacy.id())).isTrue();
    }

    @Test
    void activeOfCheck() {
        final var ofJobCheck = service.create("JobCheck", null, Until.MANUAL, EXPIRY, null);
        final var ofOtherCheck = service.create("OtherCheck", null, Until.MANUAL, EXPIRY, null);
        final var ofEveryCheck = service.create(null, "job:a", Until.MANUAL, EXPIRY, null);

        assertThat(service.active("JobCheck")).containsExactlyInAnyOrder(ofJobCheck, ofEveryCheck);
        assertThat(service.active("OtherCheck"))
                .containsExactlyInAnyOrder(ofOtherCheck, ofEveryCheck);
    }

    @Test
    void revoke() {
        final var suppression = service.create("JobCheck", null, Until.MANUAL, EXPIRY, null);

        assertThat(service.revoke(suppression.id())).isTrue();
        assertThat(service.active()).isEmpty();
        assertThat(service.revoke(suppression.id())).isFalse();
    }

    @Test
    void resolve() {
        final var resolved = service.create("JobCheck", "job:a", Until.PASSED, EXPIRY, null);
        final var kept = service.create("JobCheck", "job:b", Until.PASSED, EXPIRY, null);

        service.resolve(Set.of(resolved.id(), UUID.randomUUID()));
        service.resolve(Set.of());

        assertThat(service.active()).containsExactly(kept);
    }

    @Test
    void usesDeclaredStore() {
        final var declaredStore = new InMemoryCheckSuppressionStore();
        final var serviceWithDeclaredStore = serviceWith(declaredStore, new JobCheck());

        final var suppression =
                serviceWithDeclaredStore.create("JobCheck", null, Until.MANUAL, EXPIRY, null);

        assertThat(declaredStore.findAll()).containsExactly(suppression);
    }

    @Test
    void defaultsToInMemoryStore() {
        final var beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("jobCheck", new JobCheck());
        final var serviceWithoutStore =
                new CheckSuppressionService(
                        beanFactory.getBeanProvider(CheckSuppressionStore.class),
                        beanFactory.getBeanProvider(StatusCheck.class));

        final var suppression =
                serviceWithoutStore.create("JobCheck", null, Until.MANUAL, EXPIRY, null);

        assertThat(serviceWithoutStore.active()).containsExactly(suppression);
    }

    static CheckSuppressionService serviceWith(
            final CheckSuppressionStore store, final StatusCheck... checks) {
        final var beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("store", store);
        for (int i = 0; i < checks.length; i++) {
            beanFactory.addBean("check" + i, checks[i]);
        }
        return new CheckSuppressionService(
                beanFactory.getBeanProvider(CheckSuppressionStore.class),
                beanFactory.getBeanProvider(StatusCheck.class));
    }

    private static final class JobCheck implements ItemizedStatusCheck<SimpleCheckItem> {
        @Override
        public List<SimpleCheckItem> failingItems() {
            return List.of();
        }

        @Override
        public String failureReason(final List<SimpleCheckItem> items) {
            return "Jobs failed.";
        }
    }

    private static final class OtherCheck implements StatusCheck {
        @Override
        public CheckStatus check() {
            return CheckStatus.CHECK_PASSED;
        }
    }
}
