package ch.uetlib.monitoring.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.uetlib.monitoring.check.StatusCheck;
import ch.uetlib.monitoring.check.StatusCheckService;
import ch.uetlib.monitoring.check.models.CheckLevel;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurationSupport;

class CheckSuppressionControllerConditionTest {

    private final WebApplicationContextRunner contextRunner =
            new WebApplicationContextRunner()
                    .withBean(
                            CheckSuppressionService.class,
                            () -> mock(CheckSuppressionService.class))
                    .withUserConfiguration(CheckSuppressionController.class);

    private final WebApplicationContextRunner checkRunner =
            contextRunner
                    .withUserConfiguration(StatusCheckService.class)
                    .withBean(StatusCheck.class, () -> () -> CheckStatus.CHECK_PASSED);

    @Test
    void disabledByDefault() {
        contextRunner.run(
                context -> assertThat(context).doesNotHaveBean(CheckSuppressionController.class));
    }

    @Test
    void enabledByProperty() {
        contextRunner
                .withPropertyValues(CheckSuppressionController.ENABLED_PROPERTY + "=true")
                .run(context ->
                        assertThat(context).hasSingleBean(CheckSuppressionController.class));
    }

    @Test
    void checkReadsAreDisabledByDefault() {
        checkRunner.run(context -> {
            context.getBean(StatusCheckService.class).runChecks(CheckLevel.ERROR);
            verifyNoInteractions(context.getBean(CheckSuppressionService.class));
        });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ch.uetlib.monitoring.check-suppression.enabled",
                CheckSuppressionController.ENABLED_PROPERTY
            })
    void eitherOptInEnablesCheckReads(final String property) {
        checkRunner
                .withPropertyValues(property + "=true")
                .run(context -> {
                    context.getBean(StatusCheckService.class).runChecks(CheckLevel.ERROR);
                    verify(context.getBean(CheckSuppressionService.class)).activeForChecks();
                });
    }

    @Test
    void customCheckEndpointHasNoDefaultSuppressionRoute() {
        contextRunner
                .withUserConfiguration(WebMvcConfigurationSupport.class)
                .withPropertyValues(
                        CheckSuppressionController.ENABLED_PROPERTY + "=true",
                        "ch.uetlib.monitoring.check-endpoint=/monitoring")
                .run(context -> {
                    final var mvc = MockMvcBuilders.webAppContextSetup(context).build();
                    mvc.perform(get("/monitoring/suppressions")).andExpect(status().isOk());
                    mvc.perform(get("/check/suppressions")).andExpect(status().isNotFound());
                });
    }
}
