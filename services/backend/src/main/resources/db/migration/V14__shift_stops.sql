CREATE TABLE ride_shift_stop (
    shift_id uuid NOT NULL REFERENCES ride_shift,
    stop_id uuid NOT NULL REFERENCES stop,
    stop_order integer NOT NULL CHECK (stop_order > 0),
    stop_name varchar(100) NOT NULL,
    PRIMARY KEY (shift_id, stop_id),
    UNIQUE (shift_id, stop_order)
);
INSERT INTO ride_shift_stop
SELECT s.id, rs.stop_id, rs.stop_order, stop.name
FROM ride_shift s JOIN route_stop rs ON rs.route_id=s.route_id JOIN stop ON stop.id=rs.stop_id;
