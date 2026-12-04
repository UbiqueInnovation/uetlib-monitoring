package ch.uetlib.monitoring.check;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.map;

import static java.util.stream.Collectors.joining;

import ch.uetlib.monitoring.check.models.CheckFailed;
import ch.uetlib.monitoring.check.models.CheckItem;
import ch.uetlib.monitoring.check.models.CheckLevel;
import ch.uetlib.monitoring.check.models.CheckResult;
import ch.uetlib.monitoring.check.models.CheckResults;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.models.SimpleCheckItem;
import ch.uetlib.monitoring.check.models.SuppressedCheckItem;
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
import java.util.stream.Stream;

class StatusCheckServiceTest {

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
    void someItemsSuppressed() {
        jobCheck.failing("job:a", "job:b");
        final var suppression =
                suppressionService.create("JobCheck", "job:a", Until.MANUAL, null, null);

        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), JobCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:b");
        assertThat(failed(result).context())
                .isEqualTo(
                        Map.of(
                                "failures",
                                List.of(new SimpleCheckItem("job:b")),
                                "suppressed",
                                List.of(
                                        new SuppressedCheckItem(
                                                new SimpleCheckItem("job:a"),
                                                List.of(suppression.id())))));
    }

    @Test
    void someItemsSuppressedKeepsLevel() {
        otherJobCheck.failing("job:a", "job:b");
        suppressionService.create("OtherJobCheck", "job:a", Until.MANUAL, null, null);

        final var result =
                result(statusCheckService.runChecks(CheckLevel.INFO), OtherJobCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.WARNING);
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:b");
    }

    @Test
    void allItemsSuppressedDemotedToInfo() {
        jobCheck.failing("job:a", "job:b");
        final var suppression =
                suppressionService.create("JobCheck", null, Until.MANUAL, null, null);

        final var errorResults = statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(errorResults.checks())
                .extracting(CheckResult::check)
                .doesNotContain(JobCheck.class);
        assertThat(errorResults.allPassed()).isTrue();

        final var result = result(statusCheckService.runChecks(CheckLevel.INFO), JobCheck.class);
        assertThat(result.level()).isEqualTo(CheckLevel.INFO);
        assertThat(result.result().passed()).isFalse();
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a, job:b (suppressed)");
        assertThat(failed(result).context())
                .isEqualTo(
                        Map.of(
                                "suppressed",
                                List.of(
                                        new SuppressedCheckItem(
                                                new SimpleCheckItem("job:a"),
                                                List.of(suppression.id())),
                                        new SuppressedCheckItem(
                                                new SimpleCheckItem("job:b"),
                                                List.of(suppression.id())))));
    }

    @Test
    void untilPassedResolvedOnceItemPasses() {
        jobCheck.failing("job:a");
        suppressionService.create("JobCheck", "job:a", Until.PASSED, null, null);

        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).hasSize(1);

        jobCheck.failing("job:b");
        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).isEmpty();

        jobCheck.failing("job:a");
        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), JobCheck.class);
        assertThat(failed(result).reason()).isEqualTo("Jobs failed: job:a");
    }

    @Test
    void untilPassedOfWholeCheck() {
        jobCheck.failing("job:a", "job:b");
        suppressionService.create("JobCheck", null, Until.PASSED, null, null);

        jobCheck.failing("job:b");
        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).hasSize(1);

        jobCheck.failing();
        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void manualNotResolvedWhenPassing() {
        suppressionService.create("JobCheck", "job:a", Until.MANUAL, null, null);

        statusCheckService.runChecks(CheckLevel.ERROR);

        assertThat(suppressionService.active()).hasSize(1);
    }

    @Test
    void itemInEveryCheck() {
        jobCheck.failing("job:a");
        otherJobCheck.failing("job:a", "job:b");
        suppressionService.create(null, "job:a", Until.PASSED, null, null);

        final var results = statusCheckService.runChecks(CheckLevel.INFO);
        assertThat(result(results, JobCheck.class).level()).isEqualTo(CheckLevel.INFO);
        assertThat(failed(result(results, OtherJobCheck.class)).reason())
                .isEqualTo("Jobs failed: job:b");

        // Still failing in OtherJobCheck
        jobCheck.failing();
        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).hasSize(1);

        // Not all checks ran
        otherJobCheck.failing("job:b");
        statusCheckService.runChecks(CheckLevel.ERROR, List.of("JobCheck", "OtherJobCheck"));
        assertThat(suppressionService.active()).hasSize(1);

        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void throwingCheckResolvesNothing() {
        final var throwingCheck = new ThrowingCheck();
        useChecks(jobCheck, throwingCheck);
        suppressionService.create(null, "job:a", Until.PASSED, null, null);
        suppressionService.create("ThrowingCheck", null, Until.PASSED, null, null);

        final var results = statusCheckService.runChecks(CheckLevel.ERROR);

        final var result = result(results, StatusCheckService.class);
        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(failed(result).reason()).isEqualTo("boom");
        assertThat(suppressionService.active()).hasSize(2);

        throwingCheck.throwing = false;
        statusCheckService.runChecks(CheckLevel.ERROR);
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void customIsResolved() {
        final var suppression =
                suppressionService.create("DatasetCheck", "dataset:x", Until.PASSED, null, null);

        // No newer run since the suppression was created
        datasetCheck.failing(new Dataset("x", suppression.createdAt().minus(Duration.ofHours(1))));
        var result = result(statusCheckService.runChecks(CheckLevel.INFO), DatasetCheck.class);
        assertThat(result.level()).isEqualTo(CheckLevel.INFO);
        assertThat(suppressionService.active()).hasSize(1);

        // A newer run resolves the suppression, even though the dataset is still failing
        datasetCheck.failing(new Dataset("x", suppression.createdAt().plusSeconds(1)));
        result = result(statusCheckService.runChecks(CheckLevel.INFO), DatasetCheck.class);
        assertThat(result.level()).isEqualTo(CheckLevel.INFO);
        assertThat(suppressionService.active()).isEmpty();

        result = result(statusCheckService.runChecks(CheckLevel.INFO), DatasetCheck.class);
        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
    }

    @Test
    void customContextForUnsuppressedItems() {
        final var latest = Instant.now();
        datasetCheck.failing(new Dataset("x", latest), new Dataset("y", latest));
        suppressionService.create("DatasetCheck", "dataset:x", Until.MANUAL, null, null);

        final var result =
                result(statusCheckService.runChecks(CheckLevel.ERROR), DatasetCheck.class);

        assertThat(failed(result).context())
                .asInstanceOf(map(String.class, Object.class))
                .containsEntry("failures", Map.of("outdated", List.of("y")));
    }

    @Test
    void plainCheckSuppressedAsWhole() {
        plainCheck.status = new CheckFailed("down", Map.of("host", "db"));
        final var suppression =
                suppressionService.create("PlainCheck", null, Until.PASSED, null, null);

        var result = result(statusCheckService.runChecks(CheckLevel.INFO), PlainCheck.class);
        assertThat(result.level()).isEqualTo(CheckLevel.INFO);
        assertThat(failed(result).reason()).isEqualTo("down (suppressed)");
        assertThat(failed(result).context())
                .isEqualTo(
                        Map.of(
                                "suppressionIds",
                                List.of(suppression.id()),
                                "context",
                                Map.of("host", "db")));
        assertThat(suppressionService.active()).hasSize(1);

        plainCheck.status = CheckStatus.CHECK_PASSED;
        result = result(statusCheckService.runChecks(CheckLevel.INFO), PlainCheck.class);
        assertThat(result.result().passed()).isTrue();
        assertThat(suppressionService.active()).isEmpty();
    }

    @Test
    void plainCheckNotSuppressedByItem() {
        plainCheck.status = new CheckFailed("down");
        suppressionService.create("PlainCheck", "host:db", Until.MANUAL, null, null);

        final var result = result(statusCheckService.runChecks(CheckLevel.ERROR), PlainCheck.class);

        assertThat(result.level()).isEqualTo(CheckLevel.ERROR);
        assertThat(failed(result).reason()).isEqualTo("down");
    }

    @Test
    void directCheckIgnoresSuppressions() {
        jobCheck.failing("job:a");
        suppressionService.create("JobCheck", null, Until.MANUAL, null, null);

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
        suppressionService.create("DatasetCheck", "dataset:x", Until.MANUAL, null, null);

        final var json =
                JsonMapper.builder()
                        .build()
                        .writeValueAsString(statusCheckService.runChecks(CheckLevel.ERROR));

        assertThat(json)
                .contains("\"key\":\"job:a\"")
                .contains("\"key\":\"dataset:x\"")
                .contains("\"id\":\"x\"")
                .contains("\"suppressionIds\":[");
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
