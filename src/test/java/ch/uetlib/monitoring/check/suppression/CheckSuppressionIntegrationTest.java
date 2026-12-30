package ch.uetlib.monitoring.check.suppression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.uetlib.monitoring.check.ItemizedStatusCheck;
import ch.uetlib.monitoring.check.StatusCheckService;
import ch.uetlib.monitoring.check.models.SimpleCheckItem;
import ch.uetlib.monitoring.controller.CheckSuppressionController;
import ch.uetlib.monitoring.service.MonitoringService;
import ch.uetlib.spring.boot.http.autoconfigure.UetlibSpringBootHttpClientAutoConfiguration;
import ch.uetlib.spring.boot.http.restclient.autoconfigure.UetlibSpringBootRestClientAutoConfiguration;
import ch.uetlib.spring.boot.http.resttemplate.autoconfigure.UetlibSpringBootRestTemplateAutoConfiguration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Properties;
import java.util.UUID;

/** Suppressions in an auto-configured application, from the endpoints to the heartbeat. */
@SpringBootTest(
        classes = CheckSuppressionIntegrationTest.TestApplication.class,
        properties = CheckSuppressionController.ENABLED_PROPERTY + "=true")
@AutoConfigureMockMvc
class CheckSuppressionIntegrationTest {

    private static final String HEARTBEAT = "https://monitoring.example/heartbeat";

    @Autowired private MockMvc mvc;
    @Autowired private JobCheck jobCheck;
    @Autowired private StatusCheckService statusCheckService;
    @Autowired private CheckSuppressionService suppressionService;

    @BeforeEach
    void setUp() {
        suppressionService.active().forEach(active -> suppressionService.revoke(active.id()));
    }

    @Test
    void suppressedItemsDoNotAlertUntilTheyFailAgain() throws Exception {
        jobCheck.failing = List.of("a", "b");
        assertHeartbeatFails();

        suppressUntilPassed("job:a");
        assertHeartbeatFails();

        suppressUntilPassed("job:b");
        mvc.perform(get("/check"))
                .andExpectAll(
                        jsonPath("$.allPassed").value(false),
                        jsonPath("$.hasAlertableFailures").value(false),
                        jsonPath("$.checks[0].checkName").value("JobCheck"),
                        jsonPath("$.checks[0].level").value("ERROR"),
                        jsonPath("$.checks[0].items[0].key").value("job:a"),
                        jsonPath("$.checks[0].items[0].suppressionIds", hasSize(1)));
        mvc.perform(get("/check").accept(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("<li>job:a</li>")));
        assertHeartbeatSucceeds();

        jobCheck.failing = List.of("b");
        mvc.perform(get("/check"));
        assertThat(suppressionService.active()).as("reading does not resolve").hasSize(2);
        assertHeartbeatSucceeds();
        assertThat(suppressionService.active())
                .extracting(CheckSuppression::itemKey)
                .containsExactly("job:b");

        jobCheck.failing = List.of("a", "b");
        assertHeartbeatFails();
    }

    @Test
    void revokedSuppressionAlertsAgain() throws Exception {
        jobCheck.failing = List.of("a");
        suppressUntilPassed("job:a");
        assertHeartbeatSucceeds();

        final UUID id = suppressionService.active().getFirst().id();
        mvc.perform(delete("/check/suppressions/" + id)).andExpect(status().isNoContent());
        mvc.perform(delete("/check/suppressions/" + id)).andExpect(status().isNotFound());
        assertHeartbeatFails();
    }

    @Test
    void rejectsInvalidRequests() throws Exception {
        create("{\"checkName\": \"JobCheck\", \"until\": \"PASSED\"}", 400);
        create(
                """
                {"checkName": "UnknownCheck", "until": "PASSED", "expiresAt": "2999-01-01T00:00:00Z"}
                """,
                400);
        create(
                """
                {"checkName": "JobCheck", "until": "PASSED", "expiresAt": "2020-01-01T00:00:00Z"}
                """,
                400);
        assertThat(suppressionService.active()).isEmpty();
    }

    private void suppressUntilPassed(final String itemKey) throws Exception {
        create(
                """
                {"checkName": "JobCheck", "itemKey": "%s", "until": "PASSED",
                 "expiresAt": "2999-01-01T00:00:00Z"}
                """
                        .formatted(itemKey),
                201);
    }

    private void create(final String body, final int expectedStatus) throws Exception {
        mvc.perform(
                        post("/check/suppressions")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().is(expectedStatus));
    }

    private void assertHeartbeatSucceeds() {
        assertHeartbeatSentTo(HEARTBEAT);
    }

    private void assertHeartbeatFails() {
        assertHeartbeatSentTo(HEARTBEAT + "/fail");
    }

    private void assertHeartbeatSentTo(final String endpoint) {
        final var builder = RestClient.builder();
        final var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(endpoint)).andRespond(withSuccess());
        new MonitoringService(builder.build(), HEARTBEAT, statusCheckService).heartbeat();
        server.verify();
    }

    // No stereotype, as the auto-configuration scans this package in other tests too. The HTTP
    // client auto-configurations need Apache HttpClient, which this library does not depend on.
    @EnableAutoConfiguration(
            exclude = {
                UetlibSpringBootHttpClientAutoConfiguration.class,
                UetlibSpringBootRestClientAutoConfiguration.class,
                UetlibSpringBootRestTemplateAutoConfiguration.class
            })
    static class TestApplication {

        @Bean
        BuildProperties buildProperties() {
            return new BuildProperties(new Properties());
        }

        @Bean
        JobCheck jobCheck() {
            return new JobCheck();
        }
    }

    static class JobCheck implements ItemizedStatusCheck<SimpleCheckItem> {

        private List<String> failing = List.of();

        @Override
        public List<SimpleCheckItem> failingItems() {
            return failing.stream().map(id -> SimpleCheckItem.of("job", id)).toList();
        }

        @Override
        public String failureReason(final List<SimpleCheckItem> items) {
            return items.size() + " jobs failed.";
        }
    }
}
