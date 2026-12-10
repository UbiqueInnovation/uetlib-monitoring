package ch.uetlib.monitoring.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.uetlib.monitoring.check.StatusCheckService;
import ch.uetlib.monitoring.check.models.CheckFailed;
import ch.uetlib.monitoring.check.models.CheckLevel;
import ch.uetlib.monitoring.check.models.CheckResult;
import ch.uetlib.monitoring.check.models.CheckResults;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;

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
        when(checkService.runChecks(CheckLevel.ERROR)).thenReturn(new CheckResults(List.of(check)));

        new MonitoringService(builder.build(), endpoint, checkService).heartbeat();

        server.verify();
    }
}
