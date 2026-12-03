package com.company.bustracking.api;

import com.company.bustracking.domain.BoardingResult;
import com.company.bustracking.domain.Device;
import com.company.bustracking.security.DeviceAuthenticationFilter;
import com.company.bustracking.service.DeviceService;
import com.company.bustracking.service.OfflineRosterService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/device/v1")
public class DeviceApi {
    private final DeviceService service;
    private final OfflineRosterService offlineRosters;
    private final ObjectMapper json;

    public DeviceApi(DeviceService service, OfflineRosterService offlineRosters, ObjectMapper json) {
        this.service = service;
        this.offlineRosters = offlineRosters;
        this.json = json;
    }

    @GetMapping("/offline-roster")
    ResponseEntity<byte[]> offlineRoster(HttpServletRequest request, WebRequest conditional)
            throws JsonProcessingException, NoSuchAlgorithmException {
        byte[] body = json.writeValueAsBytes(offlineRosters.forDevice(device(request)));
        String tag = '"' + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)) + '"';
        if (conditional.checkNotModified(tag)) {
            return ResponseEntity.status(304).cacheControl(CacheControl.noStore()).eTag(tag).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).eTag(tag)
                .contentType(MediaType.APPLICATION_JSON).body(body);
    }

    @GetMapping("/permissions")
    PermissionSnapshot permissions(HttpServletRequest request) {
        // This is the tablet's current shift snapshot endpoint, not legacy bus-level grants.
        return service.permissionSnapshot(device(request));
    }

    @PostMapping("/configuration-ack")
    void acknowledgeConfiguration(HttpServletRequest request,
            @Valid @RequestBody ConfigurationAck body) {
        service.acknowledgeConfiguration(device(request), body.version());
    }

    @PostMapping("/gps-points/batch")
    UploadGpsResult uploadGps(
            HttpServletRequest request,
            @Valid @RequestBody GpsBatch body) {
        return service.uploadGps(device(request), body.points());
    }

    @PostMapping("/boarding-events/batch")
    UploadEventResult uploadEvents(
            HttpServletRequest request,
            @Valid @RequestBody EventBatch body) {
        return service.uploadEvents(device(request), body.events());
    }

    private Device device(HttpServletRequest request) {
        return (Device) request.getAttribute(DeviceAuthenticationFilter.DEVICE_ATTRIBUTE);
    }

    public record PermissionSnapshot(
            long version,
            Instant generatedAt,
            PermissionBus bus,
            List<PermissionRoute> routes,
            List<PermissionEmployee> employees,
            List<PermissionStop> stops, com.company.bustracking.service.ShiftRosterService.Roster roster) {}

    public record PermissionBus(UUID id, String code, String name) {}

    public record PermissionRoute(UUID id, String code, String name) {}
    public record PermissionEmployee(UUID id, String employeeNo, String name, String department,
            String cardSn, List<UUID> routeIds) {}
    public record PermissionStop(UUID id, String code, String name, double latitude,
            double longitude, float radiusMeters, int order) {}
    public record ConfigurationAck(@Positive long version) {}

    public record GpsBatch(
            @NotEmpty @Size(max = 500) List<@Valid GpsPointInput> points) {}

    public record GpsPointInput(
            @Positive long sequenceNo,
            @NotNull Instant recordedAt,
            double latitude,
            double longitude,
            Float accuracyMeters, UUID snapshotBusId) {}

    public record UploadGpsResult(
            List<Long> acceptedSequenceNos,
            List<RejectedGpsPoint> rejected) {}

    public record RejectedGpsPoint(long sequenceNo, String code, boolean retryable) {}

    public record EventBatch(
            @NotEmpty @Size(max = 200) List<@Valid BoardingEventInput> events) {}

    public record BoardingEventInput(
            @NotNull UUID id,
            @NotBlank @Size(max = 100) String cardSn,
            UUID employeeId,
            @NotNull BoardingResult result,
            @NotNull Instant scannedAt,
            Long permissionVersion,
            @Size(max = 20) String eventType,
            @Size(max = 50) String employeeNo,
            @Size(max = 100) String employeeName,
            @Size(max = 255) String employeeDepartment,
            Double latitude,
            Double longitude,
            Instant locationRecordedAt,
            @Size(max = 20) String locationSource,
            Float accuracyMeters,
            List<UUID> routeIds, UUID shiftId, @Size(max=32) String rosterResult,
            @Pattern(regexp = "[0-9a-f]{64}") String rosterRevision, UUID snapshotBusId) {}

    public record UploadEventResult(
            List<UUID> acceptedIds,
            List<RejectedEvent> rejected) {}

    public record RejectedEvent(UUID id, String code, boolean retryable) {}
}
