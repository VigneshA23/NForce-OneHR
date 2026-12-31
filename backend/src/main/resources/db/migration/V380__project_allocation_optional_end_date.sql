-- ONEHR-1183: an allocation may have no end date of its own (it then follows the project's end date).
ALTER TABLE project_allocations ALTER COLUMN end_date DROP NOT NULL;
