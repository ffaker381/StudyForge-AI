ALTER TABLE project ADD COLUMN deadline_at DATETIME(3);
CREATE INDEX ix_project_deadline ON project(deadline_at,deleted_at);

CREATE TABLE task_failure (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    task_id BIGINT UNSIGNED NOT NULL,
    plan_version INT NOT NULL,
    task_type VARCHAR(24) NOT NULL,
    attempt INT NOT NULL,
    error_code VARCHAR(48) NOT NULL,
    failed_at DATETIME(3) NOT NULL,
    replayed_at DATETIME(3),
    FOREIGN KEY(project_id) REFERENCES project(id)
);
CREATE INDEX ix_failure_project ON task_failure(project_id,id);

CREATE TABLE object_intent (
    object_key VARCHAR(255) PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    reason VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    due_at DATETIME(3) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    run_token VARCHAR(36),
    last_error VARCHAR(48),
    FOREIGN KEY(project_id) REFERENCES project(id)
);
CREATE INDEX ix_object_due ON object_intent(status,due_at);
CREATE INDEX ix_document_object ON document(object_key);
CREATE INDEX ix_export_object ON export_file(object_key);
