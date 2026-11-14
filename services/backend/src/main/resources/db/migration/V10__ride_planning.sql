ALTER TABLE stop ADD COLUMN residential_pickup boolean NOT NULL DEFAULT false;

CREATE TABLE employee_pickup (
    id uuid PRIMARY KEY,
    employee_id uuid NOT NULL REFERENCES employee,
    stop_id uuid NOT NULL REFERENCES stop,
    valid_from date NOT NULL,
    valid_until date NOT NULL CHECK (valid_until >= valid_from),
    UNIQUE (employee_id, valid_from)
);
CREATE INDEX idx_pickup_stop_dates ON employee_pickup(stop_id, valid_from, valid_until);

CREATE TABLE departure_option (
    departure time PRIMARY KEY,
    active boolean NOT NULL DEFAULT true
);
INSERT INTO departure_option(departure) VALUES
    ('17:20'), ('18:20'), ('20:20'), ('21:20'), ('22:20');

CREATE TABLE ride_registration (
    id uuid PRIMARY KEY,
    employee_id uuid NOT NULL REFERENCES employee,
    ride_date date NOT NULL,
    employee_no varchar(50) NOT NULL,
    employee_name varchar(100) NOT NULL,
    department varchar(100) NOT NULL,
    project varchar(200) NOT NULL,
    origin_id uuid NOT NULL REFERENCES stop,
    destination_id uuid NOT NULL REFERENCES stop CHECK (destination_id <> origin_id),
    origin_name varchar(100) NOT NULL,
    destination_name varchar(100) NOT NULL,
    departure time NOT NULL REFERENCES departure_option,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (ride_date, employee_id)
);
CREATE INDEX idx_registration_demand ON ride_registration(ride_date, departure, origin_id, destination_id);

CREATE TABLE ride_shift (
    id uuid PRIMARY KEY,
    name varchar(100) NOT NULL,
    direction varchar(10) NOT NULL CHECK (direction IN ('INBOUND', 'OUTBOUND')),
    route_id uuid NOT NULL REFERENCES route,
    valid_from date NOT NULL,
    valid_until date NOT NULL CHECK (valid_until >= valid_from),
    weekdays integer NOT NULL CHECK (weekdays BETWEEN 1 AND 127),
    departure time NOT NULL,
    starts_at time NOT NULL,
    ends_at time NOT NULL CHECK (starts_at <= departure AND departure < ends_at)
);
CREATE TABLE ride_shift_bus (
    shift_id uuid NOT NULL REFERENCES ride_shift,
    bus_id uuid NOT NULL REFERENCES bus,
    valid_from date NOT NULL,
    valid_until date NOT NULL CHECK (valid_until >= valid_from),
    PRIMARY KEY (shift_id, bus_id, valid_from)
);
CREATE INDEX idx_shift_bus_lookup ON ride_shift_bus(bus_id, valid_from, valid_until);
CREATE TABLE ride_shift_passenger (
    shift_id uuid NOT NULL REFERENCES ride_shift,
    employee_id uuid NOT NULL REFERENCES employee,
    valid_from date NOT NULL,
    valid_until date NOT NULL CHECK (valid_until >= valid_from),
    source varchar(16) NOT NULL CHECK (source IN ('FIXED', 'PICKUP', 'REGISTRATION')),
    registration_id uuid UNIQUE REFERENCES ride_registration,
    CHECK ((source = 'REGISTRATION') = (registration_id IS NOT NULL)),
    PRIMARY KEY (shift_id, employee_id, valid_from)
);
ALTER TABLE boarding_event ADD COLUMN shift_id uuid REFERENCES ride_shift,
    ADD COLUMN roster_result varchar(32);

-- A device may already have acknowledged yesterday's route configuration.
-- Mark its configuration pending again whenever dispatch changes the fleet.
CREATE FUNCTION refresh_shift_bus_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        UPDATE bus SET configuration_version=configuration_version+1 WHERE id=OLD.bus_id;
    ELSE
        UPDATE bus SET configuration_version=configuration_version+1 WHERE id=NEW.bus_id;
    END IF;
    RETURN NULL;
END;
$$;
CREATE TRIGGER ride_shift_fleet_changed AFTER INSERT OR UPDATE OR DELETE ON ride_shift_bus
    FOR EACH ROW EXECUTE FUNCTION refresh_shift_bus_version();
