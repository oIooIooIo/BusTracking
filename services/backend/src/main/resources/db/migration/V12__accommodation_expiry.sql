ALTER TABLE ride_shift_passenger ADD COLUMN revoked_at timestamptz;
ALTER TABLE ride_shift_passenger ADD COLUMN revocation_reason varchar(40);

CREATE FUNCTION expire_accommodation_passengers() RETURNS integer LANGUAGE plpgsql AS $$
DECLARE affected integer;
BEGIN
    WITH revoked AS (
        UPDATE ride_shift_passenger p
        SET revoked_at=now(), revocation_reason='ACCOMMODATION_EXPIRED'
        WHERE p.revoked_at IS NULL
          AND p.valid_until >= (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
          AND EXISTS (
            SELECT 1 FROM employee_pickup a WHERE a.employee_id=p.employee_id
              AND a.valid_from <= (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
              AND (a.valid_until < (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date OR a.ended_at IS NOT NULL))
          AND NOT EXISTS (
            SELECT 1 FROM employee_pickup a WHERE a.employee_id=p.employee_id AND a.ended_at IS NULL
              AND (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date BETWEEN a.valid_from AND a.valid_until)
        RETURNING shift_id
    )
    UPDATE bus SET configuration_version=configuration_version+1
      WHERE id IN (SELECT bus_id FROM ride_shift_bus WHERE shift_id IN (SELECT shift_id FROM revoked));
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected;
END;
$$;
