package ch.uetlib.monitoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.uetlib.monitoring.check.StatusCheck;
import ch.uetlib.monitoring.check.StatusCheckService;
import ch.uetlib.monitoring.check.models.CheckFailed;
import ch.uetlib.monitoring.check.models.CheckLevel;
import ch.uetlib.monitoring.check.models.CheckResult;
import ch.uetlib.monitoring.check.models.CheckResults;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.suppression.CheckSuppression.Until;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionStore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

class MonitoringServiceTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void heartbeatUsesAlertability(final boolean suppressed) {
        final var endpoint = "https://monitoring.example/heartbeat";
        final var builder = RestClient.builder();
        final var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(suppressed ? endpoint : endpoint + "/fail"))
                .andExpect(method(suppressed ? HttpMethod.GET : HttpMethod.POST))
                .andRespond(withSuccess());

        final var check =
                new CheckResult(
                        MonitoringServiceTest.class,
                        CheckLevel.ERROR,
                        new CheckFailed("down"),
                        "Example",
                        suppressed ? List.of(UUID.randomUUID()) : List.of(),
                        List.of());
        final var checkService = mock(StatusCheckService.class);
        when(checkService.runChecksAndResolveSuppressions(CheckLevel.ERROR))
                .thenReturn(new CheckResults(List.of(check)));

        new MonitoringService(builder.build(), endpoint, checkService).heartbeat();

        server.verify();
    }

    @Test
    void heartbeatEndsSuppressionOnceCheckPasses() {
        final var endpoint = "https://monitoring.example/heartbeat";
        final var builder = RestClient.builder();
        final var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(times(2), requestTo(endpoint)).andRespond(withSuccess());
        server.expect(requestTo(endpoint + "/fail")).andRespond(withSuccess());

        final var status = new AtomicReference<CheckStatus>(new CheckFailed("down"));
        final var check = new ExampleCheck(status);
        final var beanFactory = new StaticListableBeanFactory(Map.of("check", check));
        final var suppressionService =
                new CheckSuppressionService(
                        beanFactory.getBeanProvider(CheckSuppressionStore.class),
                        beanFactory.getBeanProvider(StatusCheck.class));
        final var monitoringService =
                new MonitoringService(
                        builder.build(),
                        endpoint,
                        new StatusCheckService(List.of(check), suppressionService));
        final var expiry = Instant.now().plus(Duration.ofDays(1));
        suppressionService.create("ExampleCheck", null, Until.PASSED, expiry, null);

        monitoringService.heartbeat();
        assertThat(suppressionService.active()).hasSize(1);

        status.set(CheckStatus.CHECK_PASSED);
        monitoringService.heartbeat();
        assertThat(suppressionService.active()).isEmpty();

        status.set(new CheckFailed("down again"));
        monitoringService.heartbeat();
        server.verify();
    }

    private record ExampleCheck(AtomicReference<CheckStatus> status) implements StatusCheck {
        @Override
        public CheckStatus check() {
            return status.get();
        }
    }
}
