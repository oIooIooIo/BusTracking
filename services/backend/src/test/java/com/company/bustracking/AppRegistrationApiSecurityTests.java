package com.company.bustracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.bustracking.api.AppRegistrationApi;
import com.company.bustracking.api.RegistrationOptionsApi;
import com.company.bustracking.security.DeviceAuthenticationFilter;
import com.company.bustracking.security.SecurityConfig;
import com.company.bustracking.service.RideRegistrationService;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(controllers = {AppRegistrationApi.class, RegistrationOptionsApi.class}, excludeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE, classes = DeviceAuthenticationFilter.class), properties = {
        "server.port=0",
        "app.cors.allowed-origin=http://localhost:5173"
})
@Import({SecurityConfig.class, AppRegistrationApiSecurityTests.Stubs.class})
@ImportAutoConfiguration({SpringDocConfiguration.class, SpringDocConfigProperties.class, SpringDocWebMvcConfiguration.class})
@ContextConfiguration(initializers = AppRegistrationApiSecurityTests.CredentialEnvironment.class)
// This slice uses explicit stubs and only needs the dependency-injection listener.
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class AppRegistrationApiSecurityTests {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 1);
    private static final UUID ORIGIN = UUID.fromString("c781c179-411a-4075-afca-744edfe73470");
    private static final UUID DESTINATION = UUID.fromString("0cead05d-573a-4798-bdc8-e198e09451df");
    private static final String BODY = """
            {"employeeNo":"E001","origin":"%s","destination":"%s","departure":"17:30","project":"Test"}
            """.formatted(ORIGIN, DESTINATION);

    @Autowired
    MockMvc mvc;

    @Autowired
    RecordingRegistrations registrations;

    @BeforeEach
    void resetRegistration() {
        registrations.request = null;
    }

    @Test
    void swaggerUsesTheBrowserOriginEvenWhenTheBackendReceivesHttp() throws Exception {
        mvc.perform(get("http://proxy.example/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.servers.length()").value(1))
                .andExpect(jsonPath("$.servers[0].url").value("/"));
    }

    @Test
    void appAccountRegistersByEmployeeNumber() throws Exception {
        mvc.perform(registrationRequest().with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationId").value(registrations.id.toString()));
        assertEquals(new RegistrationRequest("E001", DATE, ORIGIN, DESTINATION, LocalTime.of(17, 30), "Test"),
                registrations.request);
    }

    @Test
    void registrationRequiresAppCredentials() throws Exception {
        mvc.perform(registrationRequest()).andExpect(status().isUnauthorized());
        mvc.perform(registrationRequest().with(httpBasic("test-app", "wrong-password")))
                .andExpect(status().isUnauthorized());
        mvc.perform(registrationRequest().with(httpBasic("test-admin", "test-admin-password")))
                .andExpect(status().isForbidden());
        assertNull(registrations.request);
    }

    @Test
    void appAccountCanReadRegistrationOptions() throws Exception {
        mvc.perform(get(AppRegistrationApi.OPTIONS_PATH).with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].id").value(ORIGIN.toString()))
                .andExpect(jsonPath("$.stops[0].code").value("STOP-01"))
                .andExpect(jsonPath("$.stops[0].name").value("Main Gate"))
                .andExpect(jsonPath("$.departures[0]").value("17:30:00"));
    }

    @Test
    void registrationOptionsRequireAppCredentialsAndAreReadOnly() throws Exception {
        mvc.perform(get(AppRegistrationApi.OPTIONS_PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(AppRegistrationApi.OPTIONS_PATH).with(httpBasic("test-admin", "test-admin-password")))
                .andExpect(status().isForbidden());
        mvc.perform(put(AppRegistrationApi.OPTIONS_PATH).with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isForbidden());
    }

    @Test
    void sharedOptionsAreAvailableToBothRolesAndMatchTheExistingAppEndpoint() throws Exception {
        String appOptions = mvc.perform(get(AppRegistrationApi.OPTIONS_PATH)
                        .with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        mvc.perform(get(RegistrationOptionsApi.OPTIONS_PATH)
                        .with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isOk())
                .andExpect(content().string(appOptions));
        mvc.perform(get(RegistrationOptionsApi.OPTIONS_PATH)
                        .with(httpBasic("test-admin", "test-admin-password")))
                .andExpect(status().isOk())
                .andExpect(content().string(appOptions));
    }

    @Test
    void sharedOptionsRequireAuthenticationAndAreReadOnly() throws Exception {
        mvc.perform(get(RegistrationOptionsApi.OPTIONS_PATH)).andExpect(status().isUnauthorized());
        mvc.perform(put(RegistrationOptionsApi.OPTIONS_PATH).with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isForbidden());
        mvc.perform(put(RegistrationOptionsApi.OPTIONS_PATH).with(httpBasic("test-admin", "test-admin-password")))
                .andExpect(status().isForbidden());
    }

    @Test
    void appAccountCannotCallAdminApiOrOtherIntegrationOperations() throws Exception {
        mvc.perform(put("/api/admin/v1/planning/registrations/{date}", DATE)
                        .with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isForbidden());
        for (String adminPath : List.of("/api/admin/v1/stops", "/api/admin/v1/planning/options")) {
            mvc.perform(get(adminPath).with(httpBasic("test-app", "test-app-password")))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/integration/v1/registrations/{date}", DATE)
                        .with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/integration/v1/other/{date}", DATE)
                        .with(httpBasic("test-app", "test-app-password")))
                .andExpect(status().isForbidden());
        assertNull(registrations.request);
    }

    private MockHttpServletRequestBuilder registrationRequest() {
        return put("/api/integration/v1/registrations/{date}", DATE)
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY);
    }

    static class CredentialEnvironment implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            context.getEnvironment().getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                    "app-regression-systemEnvironment", Map.of(
                            "ADMIN_USERNAME", "test-admin",
                            "ADMIN_PASSWORD", "test-admin-password",
                            "APP_ADMIN_USERNAME", "test-app",
                            "APP_ADMIN_PASSWORD", "test-app-password")));
        }
    }

    record RegistrationRequest(
            String employeeNo, LocalDate date, UUID origin, UUID destination, LocalTime departure, String project) {}

    static class RecordingRegistrations extends RideRegistrationService {
        final UUID id = UUID.randomUUID();
        RegistrationRequest request;

        RecordingRegistrations() {
            super(null, "local");
        }

        @Override
        public RegistrationOptions options() {
            return new RegistrationOptions(
                    List.of(new RegistrationStop(ORIGIN, "STOP-01", "Main Gate")), List.of("17:30:00"));
        }

        @Override
        public UUID registerByEmployeeNumber(
                String employeeNumber, LocalDate date, UUID origin, UUID destination, LocalTime departure,
                String project) {
            request = new RegistrationRequest(employeeNumber, date, origin, destination, departure, project);
            return id;
        }
    }

    @TestConfiguration
    static class Stubs {
        @Bean
        RecordingRegistrations registrations() {
            return new RecordingRegistrations();
        }

        @Bean
        DeviceAuthenticationFilter deviceAuthenticationFilter() {
            // This slice verifies integration and admin paths, which bypass device authentication.
            return new DeviceAuthenticationFilter(null, null, "test-device-key");
        }
    }
}
