package ch.uetlib.monitoring.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class CheckSuppressionControllerConditionTest {

    private final WebApplicationContextRunner contextRunner =
            new WebApplicationContextRunner()
                    .withBean(
                            CheckSuppressionService.class,
                            () -> mock(CheckSuppressionService.class))
                    .withUserConfiguration(CheckSuppressionController.class);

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
}
