package ch.uetlib.monitoring.check.suppression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.uetlib.monitoring.check.StatusCheck;
import ch.uetlib.monitoring.check.models.CheckStatus;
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
        assertThatThrownBy(() -> service.create("UnknownCheck", null, Until.MANUAL, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(null, null, Until.MANUAL, null, null))
                .isInstanceOf(IllegalArgumentException.class);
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
    void createForItemInEveryCheck() {
        final var suppression = service.create(null, "job:a", Until.PASSED, null, null);

        assertThat(service.active()).containsExactly(suppression);
    }

    @Test
    void activeDeletesExpired() {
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
        final var active = service.create("JobCheck", null, Until.MANUAL, null, null);

        assertThat(service.active()).containsExactly(active);
        assertThat(store.findAll()).containsExactly(active);
    }

    @Test
    void activeOfCheck() {
        final var ofJobCheck = service.create("JobCheck", null, Until.MANUAL, null, null);
        final var ofOtherCheck = service.create("OtherCheck", null, Until.MANUAL, null, null);
        final var ofEveryCheck = service.create(null, "job:a", Until.MANUAL, null, null);

        assertThat(service.active("JobCheck")).containsExactlyInAnyOrder(ofJobCheck, ofEveryCheck);
        assertThat(service.active("OtherCheck"))
                .containsExactlyInAnyOrder(ofOtherCheck, ofEveryCheck);
    }

    @Test
    void revoke() {
        final var suppression = service.create("JobCheck", null, Until.MANUAL, null, null);

        assertThat(service.revoke(suppression.id())).isTrue();
        assertThat(service.active()).isEmpty();
        assertThat(service.revoke(suppression.id())).isFalse();
    }

    @Test
    void resolve() {
        final var resolved = service.create("JobCheck", "job:a", Until.PASSED, null, null);
        final var kept = service.create("JobCheck", "job:b", Until.PASSED, null, null);

        service.resolve(Set.of(resolved.id(), UUID.randomUUID()));
        service.resolve(Set.of());

        assertThat(service.active()).containsExactly(kept);
    }

    @Test
    void usesDeclaredStore() {
        final var declaredStore = new InMemoryCheckSuppressionStore();
        final var serviceWithDeclaredStore = serviceWith(declaredStore, new JobCheck());

        final var suppression =
                serviceWithDeclaredStore.create("JobCheck", null, Until.MANUAL, null, null);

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
                serviceWithoutStore.create("JobCheck", null, Until.MANUAL, null, null);

        assertThat(serviceWithoutStore.active()).containsExactly(suppression);
    }

    static CheckSuppressionService serviceWith(
            final CheckSuppressionStore store, final StatusCheck... checks) {
        final var beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("store", store);
        for (final var check : List.of(checks)) {
            beanFactory.addBean(check.checkName(), check);
        }
        return new CheckSuppressionService(
                beanFactory.getBeanProvider(CheckSuppressionStore.class),
                beanFactory.getBeanProvider(StatusCheck.class));
    }

    private static final class JobCheck implements StatusCheck {
        @Override
        public CheckStatus check() {
            return CheckStatus.CHECK_PASSED;
        }
    }

    private static final class OtherCheck implements StatusCheck {
        @Override
        public CheckStatus check() {
            return CheckStatus.CHECK_PASSED;
        }
    }
}
