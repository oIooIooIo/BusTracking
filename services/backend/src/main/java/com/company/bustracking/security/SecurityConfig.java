package com.company.bustracking.security;

import com.company.bustracking.api.AppRegistrationApi;
import com.company.bustracking.api.RegistrationOptionsApi;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@SecurityScheme(name = "appBasic", type = SecuritySchemeType.HTTP, scheme = "basic",
        description = "Bus Tracking HTTP Basic account. The allowed roles depend on the operation.")
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            DeviceAuthenticationFilter deviceFilter,
            CorsConfigurationSource corsConfigurationSource) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/device/**").permitAll()
                        .requestMatchers("/actuator/health", "/v3/api-docs/**", "/swagger-ui/**",
                                "/swagger-ui.html").permitAll()
                        .requestMatchers(HttpMethod.GET, RegistrationOptionsApi.OPTIONS_PATH)
                                .hasAnyRole("ADMIN", "APP_ADMIN")
                        .requestMatchers(HttpMethod.GET, AppRegistrationApi.OPTIONS_PATH).hasRole("APP_ADMIN")
                        .requestMatchers(RegistrationOptionsApi.OPTIONS_PATH, AppRegistrationApi.OPTIONS_PATH).denyAll()
                        .requestMatchers(HttpMethod.PUT, AppRegistrationApi.REGISTRATION_PATH).hasRole("APP_ADMIN")
                        .requestMatchers("/api/integration/**").denyAll()
                        .anyRequest().hasRole("ADMIN"))
                .httpBasic(Customizer.withDefaults())
                .addFilterBefore(deviceFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    // Spring maps APP_ADMIN_* to app.admin.*, so read both credentials by their exact names.
    @Bean
    UserDetailsService userDetailsService(
            PasswordEncoder encoder,
            @Value("${ADMIN_USERNAME}") String username,
            @Value("${ADMIN_PASSWORD}") String password,
            @Value("${APP_ADMIN_USERNAME:}") String appUsername,
            @Value("${APP_ADMIN_PASSWORD:}") String appPassword) {
        var users = new InMemoryUserDetailsManager(User.withUsername(username)
                .password(encoder.encode(password))
                .roles("ADMIN")
                .build());
        if (appUsername.isBlank() && appPassword.isBlank()) {
            return users;
        }
        if (appUsername.isBlank() || appPassword.isBlank() || appUsername.equalsIgnoreCase(username)
                || appPassword.equals(password)) {
            throw new IllegalStateException("Configure a separate APP_ADMIN username and password");
        }
        users.createUser(User.withUsername(appUsername)
                .password(encoder.encode(appPassword))
                .roles("APP_ADMIN")
                .build());
        return users;
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origin}") String allowedOrigin) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(allowedOrigin));
        config.setAllowedMethods(List.of(
                HttpMethod.GET.name(),
                HttpMethod.POST.name(),
                HttpMethod.PUT.name(),
                HttpMethod.DELETE.name(),
                HttpMethod.OPTIONS.name()));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }
}
