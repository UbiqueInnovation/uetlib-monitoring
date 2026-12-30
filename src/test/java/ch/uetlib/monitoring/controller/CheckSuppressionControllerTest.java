package ch.uetlib.monitoring.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.uetlib.monitoring.check.suppression.CheckSuppression;
import ch.uetlib.monitoring.check.suppression.CheckSuppression.Until;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;
import ch.uetlib.monitoring.controller.config.CheckControllerTestConfig;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@WebMvcTest(
        value = CheckSuppressionController.class,
        properties = CheckSuppressionController.ENABLED_PROPERTY + "=true")
@ContextConfiguration(classes = CheckControllerTestConfig.class)
class CheckSuppressionControllerTest extends BaseControllerTest {

    private static final Instant EXPIRY = Instant.parse("2027-01-01T00:00:00Z");
    private static final CheckSuppression SUPPRESSION =
            new CheckSuppression(
                    UUID.randomUUID(),
                    "JobCheck",
                    "job:a",
                    Until.PASSED,
                    EXPIRY,
                    "known issue",
                    Instant.parse("2026-12-01T00:00:00Z"));

    @MockitoBean private CheckSuppressionService checkSuppressionService;

    @Test
    void list() throws Exception {
        when(checkSuppressionService.active()).thenReturn(List.of(SUPPRESSION));

        testRequest(
                get("/check/suppressions"),
                status().isOk(),
                jsonPath("$[0].id").value(SUPPRESSION.id().toString()),
                jsonPath("$[0].checkName").value("JobCheck"),
                jsonPath("$[0].itemKey").value("job:a"),
                jsonPath("$[0].until").value("PASSED"));
    }

    @Test
    void create() throws Exception {
        when(checkSuppressionService.create(
                        "JobCheck", "job:a", Until.PASSED, EXPIRY, "known issue"))
                .thenReturn(SUPPRESSION);

        testRequest(
                post("/check/suppressions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {"checkName": "JobCheck", "itemKey": "job:a", "until": "PASSED",
                                 "comment": "known issue", "expiresAt": "2027-01-01T00:00:00Z"}
                                """),
                status().isCreated(),
                jsonPath("$.id").value(SUPPRESSION.id().toString()));
    }

    @Test
    void createInvalid() throws Exception {
        when(checkSuppressionService.create(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("Unknown check UnknownCheck."));

        testRequest(
                post("/check/suppressions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {"checkName": "UnknownCheck", "until": "MANUAL", "expiresAt": "2027-01-01T00:00:00Z"}
                                """),
                status().isBadRequest());
        verify(checkSuppressionService).create("UnknownCheck", null, Until.MANUAL, EXPIRY, null);
    }

    @Test
    void createRequiresUntil() throws Exception {
        testRequest(
                post("/check/suppressions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {"checkName": "JobCheck", "expiresAt": "2027-01-01T00:00:00Z"}
                                """),
                status().isBadRequest());
        verifyNoInteractions(checkSuppressionService);
    }

    @Test
    void createRequiresExpiry() throws Exception {
        testRequest(
                post("/check/suppressions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {"checkName": "JobCheck", "until": "MANUAL"}
                                """),
                status().isBadRequest());
        verifyNoInteractions(checkSuppressionService);
    }

    @Test
    void revoke() throws Exception {
        when(checkSuppressionService.revoke(SUPPRESSION.id())).thenReturn(true);

        testRequest(delete("/check/suppressions/" + SUPPRESSION.id()), status().isNoContent());
    }

    @Test
    void revokeUnknown() throws Exception {
        testRequest(delete("/check/suppressions/" + UUID.randomUUID()), status().isNotFound());
    }
}
