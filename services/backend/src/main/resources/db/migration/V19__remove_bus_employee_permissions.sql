-- Shift passenger memberships are the authorization source. Boarding events retain
-- their own employee, vehicle and scan snapshots; they do not reference this table.
-- No CASCADE: unexpected dependencies must stop the migration rather than be deleted.
DROP TABLE bus_employee_permission;
