ALTER TABLE project ADD COLUMN trace_id CHAR(32);
ALTER TABLE task_failure ADD COLUMN trace_id CHAR(32);
