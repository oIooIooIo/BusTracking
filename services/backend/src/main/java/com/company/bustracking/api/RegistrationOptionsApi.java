package com.company.bustracking.api;

import com.company.bustracking.service.RideRegistrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Ride registrations")
public class RegistrationOptionsApi {
    public static final String OPTIONS_PATH = "/api/v1/registrations/options";

    private final RideRegistrationService registrations;

    public RegistrationOptionsApi(RideRegistrationService registrations) {
        this.registrations = registrations;
    }

    @GetMapping(OPTIONS_PATH)
    @Operation(summary = "List the active stops and departures available for registration",
            description = "Available to ADMIN and APP_ADMIN. Use a stop's id for origin or destination and a departure value as returned.",
            security = @SecurityRequirement(name = "appBasic"))
    public RideRegistrationService.RegistrationOptions options() {
        return registrations.options();
    }
}
