package com.company.bustracking.service;

import com.company.bustracking.api.DeviceApi.GpsPointInput;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class TrackingStore {
    private final JdbcTemplate jdbc;

    public TrackingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void lockDevice(UUID deviceId) {
        jdbc.queryForObject("select id from device where id=? for update", UUID.class, deviceId);
    }

    public UUID busAt(UUID deviceId, Instant recordedAt, UUID currentBus, UUID snapshotBus) {
        // Prefer the tablet's recorded bus when its assignment history corroborates it.
        // Older queued events only have a timestamp and use the effective assignment.
        return jdbc.query("""
                select bus_id from device_assignment_history
                where device_id=? and installed_at<=?
                  and (bus_id=? or removed_at is null or ?<removed_at)
                order by (bus_id=?::uuid) desc nulls last, installed_at desc limit 1
                """, rs -> rs.next() ? rs.getObject(1, UUID.class) : currentBus,
                deviceId, Timestamp.from(recordedAt), snapshotBus, Timestamp.from(recordedAt), snapshotBus);
    }

    public InsertResult insert(UUID deviceId, UUID busId, GpsPointInput point) {
        int inserted = jdbc.update("""
                INSERT INTO gps_point (
                    device_id, sequence_no, bus_id, recorded_at, position, accuracy_meters
                )
                VALUES (?, ?, ?, ?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?)
                ON CONFLICT (device_id, sequence_no) DO NOTHING
                """,
                deviceId,
                point.sequenceNo(),
                busId,
                Timestamp.from(point.recordedAt()),
                point.longitude(),
                point.latitude(),
                point.accuracyMeters());
        if (inserted == 1) {
            return InsertResult.INSERTED;
        }

        StoredPoint stored = jdbc.queryForObject("""
                SELECT recorded_at,
                       ST_Y(position::geometry) AS latitude,
                       ST_X(position::geometry) AS longitude,
                       accuracy_meters
                FROM gps_point
                WHERE device_id = ? AND sequence_no = ?
                """, this::mapStoredPoint, deviceId, point.sequenceNo());
        return stored != null && stored.sameAs(point)
                ? InsertResult.IDEMPOTENT
                : InsertResult.CONFLICT;
    }

    public List<RoutePoint> route(UUID busId, Instant from, Instant to) {
        return jdbc.query("""
                SELECT recorded_at,
                       ST_Y(position::geometry) AS latitude,
                       ST_X(position::geometry) AS longitude,
                       accuracy_meters
                FROM gps_point
                WHERE bus_id = ? AND recorded_at >= ? AND recorded_at <= ?
                ORDER BY recorded_at
                LIMIT 10000
                """, (rs, row) -> new RoutePoint(
                    rs.getTimestamp("recorded_at").toInstant(),
                    rs.getDouble("latitude"),
                    rs.getDouble("longitude"),
                    nullableFloat(rs, "accuracy_meters")),
                busId, Timestamp.from(from), Timestamp.from(to));
    }

    private StoredPoint mapStoredPoint(ResultSet rs, int row) throws SQLException {
        return new StoredPoint(
                rs.getTimestamp("recorded_at").toInstant(),
                rs.getDouble("latitude"),
                rs.getDouble("longitude"),
                nullableFloat(rs, "accuracy_meters"));
    }

    private Float nullableFloat(ResultSet rs, String column) throws SQLException {
        float value = rs.getFloat(column);
        return rs.wasNull() ? null : value;
    }

    public double mileageMeters(List<RoutePoint> points) {
        double total = 0;
        for (int index = 1; index < points.size(); index++) {
            RoutePoint previous = points.get(index - 1);
            RoutePoint current = points.get(index);
            if (previous.accuracyMeters() != null && previous.accuracyMeters() > 100
                    || current.accuracyMeters() != null && current.accuracyMeters() > 100) continue;
            long elapsedMillis = current.recordedAt().toEpochMilli() - previous.recordedAt().toEpochMilli();
            if (elapsedMillis <= 0) continue;
            double distance = haversineMeters(previous.latitude(), previous.longitude(),
                    current.latitude(), current.longitude());
            double speedKph = distance / elapsedMillis * 3600.0;
            if (speedKph <= 150) total += distance;
        }
        return total;
    }

    private double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        double earthRadius = 6_371_000;
        double latDelta = Math.toRadians(lat2 - lat1);
        double lonDelta = Math.toRadians(lon2 - lon1);
        double value = Math.sin(latDelta / 2) * Math.sin(latDelta / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(lonDelta / 2) * Math.sin(lonDelta / 2);
        return earthRadius * 2 * Math.atan2(Math.sqrt(value), Math.sqrt(1 - value));
    }

    public enum InsertResult { INSERTED, IDEMPOTENT, CONFLICT }

    private record StoredPoint(
            Instant recordedAt,
            double latitude,
            double longitude,
            Float accuracyMeters) {
        boolean sameAs(GpsPointInput point) {
            return recordedAt.equals(point.recordedAt())
                    && Double.compare(latitude, point.latitude()) == 0
                    && Double.compare(longitude, point.longitude()) == 0
                    && java.util.Objects.equals(accuracyMeters, point.accuracyMeters());
        }
    }

    public record RoutePoint(
            Instant recordedAt,
            double latitude,
            double longitude,
            Float accuracyMeters) {}
}
