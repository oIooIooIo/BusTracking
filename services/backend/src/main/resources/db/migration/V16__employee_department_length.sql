-- SEC's employee export includes full department paths longer than 100 characters.
ALTER TABLE employee ALTER COLUMN department TYPE varchar(255);
ALTER TABLE boarding_event ALTER COLUMN employee_department_snapshot TYPE varchar(255);
