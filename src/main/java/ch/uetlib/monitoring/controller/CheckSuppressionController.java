package ch.uetlib.monitoring.controller;

import ch.uetlib.monitoring.check.suppression.CheckSuppression;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;
import ch.uetlib.monitoring.model.CheckSuppressionRequest;

import jakarta.validation.Valid;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * Lists, creates and revokes {@link CheckSuppression}s under the check endpoint, at {@code
 * /check/suppressions}.
 *
 * <p>disabled unless {@value #ENABLED_PROPERTY}{@code =true}.
 *
 * <p>application needs to restrict {@code /check/suppressions} and {@code /check/suppressions/**}
 */
@Validated
@RestController
@ConditionalOnProperty(name = CheckSuppressionController.ENABLED_PROPERTY, havingValue = "true")
@RequestMapping(
        value = {
            "/check/suppressions",
            "${ch.uetlib.monitoring.check-endpoint:/check}/suppressions"
        },
        produces = MediaType.APPLICATION_JSON_VALUE)
@CrossOrigin(
        value = {
            "https://status.systems.ubique.ch",
            "https://status-dev.systems.ubique.ch",
            "http://localhost:3000"
        },
        allowedHeaders = {"Authorization", "Content-Type"})
public class CheckSuppressionController {

    public static final String ENABLED_PROPERTY =
            "ch.uetlib.monitoring.check-suppression.endpoints.enabled";

    private final CheckSuppressionService checkSuppressionService;

    public CheckSuppressionController(final CheckSuppressionService checkSuppressionService) {
        this.checkSuppressionService = checkSuppressionService;
    }

    @GetMapping
    public List<CheckSuppression> list() {
        return checkSuppressionService.active();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public CheckSuppression create(@Valid @RequestBody final CheckSuppressionRequest request) {
        try {
            return checkSuppressionService.create(
                    request.checkName(),
                    request.itemKey(),
                    request.until(),
                    request.expiresAt(),
                    request.comment());
        } catch (final IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable final UUID id) {
        if (!checkSuppressionService.revoke(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
