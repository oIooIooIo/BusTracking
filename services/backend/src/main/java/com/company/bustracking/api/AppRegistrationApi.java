package com.company.bustracking.api;

import com.company.bustracking.service.RideRegistrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "App registrations")
@SecurityRequirement(name = "appBasic")
public class AppRegistrationApi {
    public static final String REGISTRATION_PATH = "/api/integration/v1/registrations/{date}";
    public static final String OPTIONS_PATH = "/api/integration/v1/registrations/options";

    private final RideRegistrationService registrations;

    public AppRegistrationApi(RideRegistrationService registrations) {
        this.registrations = registrations;
    }

    public record Registration(
            @NotBlank @Size(max = 50) String employeeNo,
            @NotNull UUID origin,
            @NotNull UUID destination,
            @NotNull LocalTime departure,
            @NotBlank @Size(max = 200) String project) {}

    public record RegistrationResult(UUID registrationId) {}

    @PutMapping(REGISTRATION_PATH)
    @Operation(summary = "Create or update an employee's daily ride registration",
            description = "The App backend supplies the employee number from its authenticated employee session.")
    public RegistrationResult register(
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Valid @RequestBody Registration registration) {
        UUID registrationId = registrations.registerByEmployeeNumber(
                registration.employeeNo(), date, registration.origin(), registration.destination(),
                registration.departure(), registration.project());
        return new RegistrationResult(registrationId);
    }

    @GetMapping(OPTIONS_PATH)
    @Operation(summary = "List registration options for existing App integrations",
            description = "New integrations can use GET /api/v1/registrations/options.")
    public RideRegistrationService.RegistrationOptions options() {
        return registrations.options();
    }
}
