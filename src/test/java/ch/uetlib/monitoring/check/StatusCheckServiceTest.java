package ch.uetlib.monitoring.check;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import static java.util.stream.Collectors.joining;

import ch.uetlib.monitoring.check.models.CheckFailed;
import ch.uetlib.monitoring.check.models.CheckItem;
import ch.uetlib.monitoring.check.models.CheckItemResult;
import ch.uetlib.monitoring.check.models.CheckLevel;
import ch.uetlib.monitoring.check.models.CheckResult;
import ch.uetlib.monitoring.check.models.CheckResults;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.models.SimpleCheckItem;
import ch.uetlib.monitoring.check.suppression.CheckSuppression;
import ch.uetlib.monitoring.check.suppression.CheckSuppression.Until;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionStore;
import ch.uetlib.monitoring.check.suppression.InMemoryCheckSuppressionStore;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.stream.Stream;

class StatusCheckServiceTest {

    private static final Instant EXPIRY = Instant.now().plus(Duration.ofDays(1));

    private final JobCheck jobCheck = new JobCheck();
    private final OtherJobCheck otherJobCheck = new OtherJobCheck();
    private final DatasetCheck datasetCheck = new DatasetCheck();
    private final PlainCheck plainCheck = new PlainCheck();

    private CheckSuppressionService suppressionService;
    private StatusCheckService statusCheckService;

    @BeforeEach
    void setUp() {
        useChecks(jobCheck, otherJobCheck, datasetCheck, plainCheck);
    }

    @Test
    void allPassed() {
        final var results = statusCheckService.runChecks(CheckLevel.INFO);

        assertThat(results.checks()).hasSize(4);
        assertThat(results.allPassed()).isTrue();
    }

    @Test
    void failuresWithoutSuppressions() {
        jobCheck.failing("job:a", "job:b");

        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), JobCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a, job:b");
        assertThat(failed(result).context()).isEqualTo(jobCheck.failingItems());
    }

    @Test
    void runsWithoutSuppressionService() {
        plainCheck.status = new CheckFailed("down");
        final var service = new StatusCheckService(List.of(plainCheck));

        final var result = result(service.runChecks(CheckLevel.ERROR), PlainCheck.class);

        assertThat(result.result()).isEqualTo(plainCheck.status);
    }

    @Test
    void someItemsSuppressed() {
        jobCheck.failing("job:a", "job:b");
        final var suppression =
                suppressionService.create("JobCheck", "job:a", Until.MANUAL, EXPIRY, null);

        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), JobCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a, job:b");
        assertThat(failed(result).context()).isEqualTo(jobCheck.failingItems());
        assertThat(result.alertable()).isTrue();
        assertThat(result.items())
                .containsExactly(
                        new CheckItemResult("job:a", List.of(suppression.id())),
                        new CheckItemResult("job:b", List.of()));
    }

    @Test
    void someItemsSuppressedKeepsLevel() {
        otherJobCheck.failing("job:a", "job:b");
        suppressionService.create("OtherJobCheck", "job:a", Until.MANUAL, EXPIRY, null);

        final var result =
                result(statusCheckService.runChecks(CheckLevel.INFO), OtherJobCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.WARNING);
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a, job:b");
    }

    @Test
    void allItemsSuppressedStillReportObservedFailure() {
        jobCheck.failing("job:a", "job:b");
        suppressionService.create("JobCheck", "job:a", Until.MANUAL, EXPIRY, null);
        suppressionService.create("JobCheck", "job:b", Until.MANUAL, EXPIRY, null);

        final var results = statusCheckService.runChecks(CheckLevel.ERROR);
        final var result = result(results, JobCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(result.result().passed()).isFalse();
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a, job:b");
        assertThat(result.items()).allMatch(CheckItemResult::suppressed);
        assertThat(results.allPassed()).isFalse();
        assertThat(results.hasAlertableFailures()).isFalse();
    }

    @Test
    void untilPassedResolvedOnceItemPasses() {
        jobCheck.failing("job:a");
        suppressionService.create("JobCheck", "job:a", Until.PASSED, EXPIRY, null);

        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).hasSize(1);

        jobCheck.failing("job:b");
        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).hasSize(1);
        statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);
        assertThat(suppressionService.active()).isEmpty();

        jobCheck.failing("job:a");
        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), JobCheck.class);
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a");
    }

    @Test
    void untilPassedOfWholeCheck() {
        jobCheck.failing("job:a", "job:b");
        final var suppression =
                suppressionService.create("JobCheck", null, Until.PASSED, EXPIRY, null);

        jobCheck.failing("job:b");
        final var results = statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);
        final var result = result(results, JobCheck.class);
        assertThat(result.suppressionIds()).containsExactly(suppression.id());
        assertThat(result.items()).allMatch(CheckItemResult::suppressed);
        assertThat(suppressionService.active()).containsExactly(suppression);

        jobCheck.failing();
        statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void manualNotResolvedWhenPassing() {
        suppressionService.create("JobCheck", "job:a", Until.MANUAL, EXPIRY, null);

        statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);

        assertThat(suppressionService.active()).hasSize(1);
    }

    @Test
    void itemInEveryCheck() {
        jobCheck.failing("job:a");
        otherJobCheck.failing("job:a", "job:b");
        final var suppression =
                suppressionService.create(null, "job:a", Until.MANUAL, EXPIRY, null);

        final var results = statusCheckService.runChecksAndResolveSuppressions(CheckLevel.INFO);
        assertThat(result(results, JobCheck.class).alertable()).isFalse();
        assertThat(result(results, OtherJobCheck.class).alertable()).isTrue();

        jobCheck.failing();
        otherJobCheck.failing();
        statusCheckService.runChecksAndResolveSuppressions(CheckLevel.INFO);
        assertThat(suppressionService.active()).containsExactly(suppression);
    }

    @Test
    void throwingCheckRemainsAlertableAndDoesNotResolveItsSuppression() {
        final var throwingCheck = new ThrowingCheck();
        useChecks(jobCheck, throwingCheck);
        suppressionService.create("ThrowingCheck", null, Until.PASSED, EXPIRY, null);
        suppressionService.create("JobCheck", null, Until.PASSED, EXPIRY, null);

        final var results = statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);
        final var result = result(results, StatusCheckService.class);
        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(result.alertable()).isTrue();
        assertThat(failed(result).reason()).isEqualTo("boom");
        assertThat(suppressionService.active())
                .extracting(CheckSuppression::checkName)
                .containsExactly("ThrowingCheck");

        throwingCheck.throwing = false;
        statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void customIsResolved() {
        final var suppression =
                suppressionService.create("datasets", "dataset:x", Until.PASSED, EXPIRY, null);

        datasetCheck.failing(new Dataset("x", suppression.createdAt().minus(Duration.ofHours(1))));
        var results = statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);
        assertThat(result(results, DatasetCheck.class).alertable()).isFalse();
        assertThat(suppressionService.active()).containsExactly(suppression);

        // A newer run can resolve the suppression even when the dataset still fails.
        datasetCheck.failing(new Dataset("x", suppression.createdAt().plusSeconds(1)));
        assertThat(statusCheckService.runChecks(CheckLevel.ERROR).hasAlertableFailures()).isFalse();
        assertThat(suppressionService.active()).containsExactly(suppression);

        results = statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR);
        assertThat(result(results, DatasetCheck.class).alertable()).isTrue();
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void customContextKeepsAllObservedItems() {
        final var latest = Instant.now();
        datasetCheck.failing(new Dataset("x", latest), new Dataset("y", latest));
        suppressionService.create("datasets", "dataset:x", Until.MANUAL, EXPIRY, null);

        final var result =
                result(statusCheckService.runChecks(CheckLevel.ERROR), DatasetCheck.class);

        assertThat(failed(result).context()).isEqualTo(Map.of("outdated", List.of("x", "y")));
        assertThat(result.items())
                .extracting(CheckItemResult::key)
                .containsExactly("dataset:x", "dataset:y");
    }

    @Test
    void plainCheckSuppressedAsWhole() {
        plainCheck.status = new CheckFailed("down", Map.of("host", "db"));
        final var suppression =
                suppressionService.create("PlainCheck", null, Until.PASSED, EXPIRY, null);

        var result = result(statusCheckService.runChecks(CheckLevel.ERROR), PlainCheck.class);
        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(result.result()).isEqualTo(plainCheck.status);
        assertThat(result.alertable()).isFalse();
        assertThat(result.suppressionIds()).containsExactly(suppression.id());

        plainCheck.status = CheckStatus.CHECK_PASSED;
        result =
                result(
                        statusCheckService.runChecksAndResolveSuppressions(CheckLevel.ERROR),
                        PlainCheck.class);
        assertThat(result.result().passed()).isTrue();
        assertThat(result.suppressionIds()).isEmpty();
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void plainCheckNotSuppressedByItem() {
        plainCheck.status = new CheckFailed("down");
        suppressionService.create(null, "host:db", Until.MANUAL, EXPIRY, null);

        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), PlainCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(failed(result).reason()).isEqualTo("down");
    }

    @Test
    void directCheckIgnoresSuppressions() {
        jobCheck.failing("job:a");
        suppressionService.create("JobCheck", null, Until.MANUAL, EXPIRY, null);

        assertThat(jobCheck.check())
                .isEqualTo(
                        new CheckFailed(
                                "Jobs failed: job:a", List.of(new SimpleCheckItem("job:a"))));
    }

    @Test
    void storeFailureAppliesNoSuppressions() {
        jobCheck.failing("job:a");
        suppressionService = suppressionService(new FailingStore(), List.of(jobCheck));
        statusCheckService = new StatusCheckService(List.of(jobCheck), suppressionService);

        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), JobCheck.class);

        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a");
    }

    @Test
    void serializesItemsWithKeys() {
        final var latest = Instant.parse("2026-12-01T00:00:00Z");
        datasetCheck.failing(new Dataset("x", latest), new Dataset("y", latest));
        jobCheck.failing("job:a");
        final var suppression =
                suppressionService.create("datasets", "dataset:x", Until.MANUAL, EXPIRY, null);

        final var json =
                JsonMapper.builder()
                        .build()
                        .writeValueAsString(statusCheckService.runChecks(CheckLevel.ERROR));

        assertThat(json)
                .contains("\"key\":\"job:a\"")
                .contains("\"checkName\":\"datasets\"")
                .contains("\"key\":\"dataset:x\"")
                .contains("\"suppressionIds\":[\"" + suppression.id() + "\"]");
    }

    @Test
    void stalledStoreCannotHoldUpAResult() {
        plainCheck.status = new CheckFailed("down");
        final var release = new Semaphore(0);
        final var store =
                new InMemoryCheckSuppressionStore() {
                    @Override
                    public List<CheckSuppression> findAll() {
                        release.acquireUninterruptibly();
                        return super.findAll();
                    }
                };
        final var checks = List.<StatusCheck>of(plainCheck);
        final var service = new StatusCheckService(checks, suppressionService(store, checks));

        try {
            final var results =
                    assertTimeoutPreemptively(
                            Duration.ofSeconds(3), () -> service.runChecks(CheckLevel.ERROR));
            assertThat(results.hasAlertableFailures()).isTrue();
        } finally {
            release.release();
        }
    }

    private void useChecks(final StatusCheck... checks) {
        final var checkList = List.of(checks);
        suppressionService = suppressionService(new InMemoryCheckSuppressionStore(), checkList);
        statusCheckService = new StatusCheckService(checkList, suppressionService);
    }

    private static CheckSuppressionService suppressionService(
            final CheckSuppressionStore store, final List<StatusCheck> checks) {
        final var beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("store", store);
        checks.forEach(check -> beanFactory.addBean(check.checkName(), check));
        return new CheckSuppressionService(
                beanFactory.getBeanProvider(CheckSuppressionStore.class),
                beanFactory.getBeanProvider(StatusCheck.class));
    }

    private static CheckResult result(final CheckResults results, final Class<?> checkClass) {
        return results.checks().stream()
                .filter(result -> result.check().equals(checkClass))
                .findFirst()
                .orElseThrow();
    }

    private static CheckFailed failed(final CheckResult result) {
        assertThat(result.result()).isInstanceOf(CheckFailed.class);
        return (CheckFailed) result.result();
    }

    private abstract static class KeyCheck implements ItemizedStatusCheck<SimpleCheckItem> {

        private List<SimpleCheckItem> failing = List.of();

        void failing(final String... keys) {
            failing = Stream.of(keys).map(SimpleCheckItem::new).toList();
        }

        @Override
        public List<SimpleCheckItem> failingItems() {
            return failing;
        }

        @Override
        public String failureReason(final List<SimpleCheckItem> items) {
            return "Jobs failed: " + items.stream().map(CheckItem::key).collect(joining(", "));
        }
    }

    private static final class JobCheck extends KeyCheck {}

    private static final class OtherJobCheck extends KeyCheck {
        @Override
        public CheckLevel level() {
            return CheckLevel.WARNING;
        }
    }

    /** An item whose key is derived and not a record component. */
    private record Dataset(String id, Instant latest) implements CheckItem {
        @Override
        public String key() {
            return "dataset:" + id;
        }
    }

    private static final class DatasetCheck implements ItemizedStatusCheck<Dataset> {

        private List<Dataset> failing = List.of();

        @Override
        public String checkName() {
            return "datasets";
        }

        void failing(final Dataset... datasets) {
            failing = List.of(datasets);
        }

        @Override
        public List<Dataset> failingItems() {
            return failing;
        }

        @Override
        public String failureReason(final List<Dataset> items) {
            return "Some datasets are outdated.";
        }

        /** Keeps a legacy context shape. */
        @Override
        public Object context(final List<Dataset> items) {
            return Map.of("outdated", items.stream().map(Dataset::id).toList());
        }

        /** Resolved once every matching dataset has a run newer than the suppression. */
        @Override
        public boolean isResolved(
                final CheckSuppression suppression, final List<Dataset> matchingFailingItems) {
            return matchingFailingItems.stream()
                    .allMatch(dataset -> dataset.latest().isAfter(suppression.createdAt()));
        }
    }

    private static final class PlainCheck implements StatusCheck {

        private CheckStatus status = CheckStatus.CHECK_PASSED;

        @Override
        public CheckStatus check() {
            return status;
        }
    }

    private static final class ThrowingCheck implements ItemizedStatusCheck<SimpleCheckItem> {

        private boolean throwing = true;

        @Override
        public List<SimpleCheckItem> failingItems() {
            if (throwing) {
                throw new IllegalStateException("boom");
            }
            return List.of();
        }

        @Override
        public String failureReason(final List<SimpleCheckItem> items) {
            return "Unreachable";
        }
    }

    private static final class FailingStore implements CheckSuppressionStore {

        @Override
        public List<CheckSuppression> findAll() {
            throw new IllegalStateException("store unavailable");
        }

        @Override
        public void save(final CheckSuppression suppression) {
            throw new IllegalStateException("store unavailable");
        }

        @Override
        public void delete(final Collection<UUID> ids) {
            throw new IllegalStateException("store unavailable");
        }
    }
}
