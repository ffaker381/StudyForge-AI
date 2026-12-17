CREATE TABLE sub_task (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    plan_version INT NOT NULL,
    task_type VARCHAR(24) NOT NULL,
    target_key VARCHAR(64) NOT NULL DEFAULT 'ROOT',
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    dispatch_status VARCHAR(24) NOT NULL DEFAULT 'NEW',
    next_run_at DATETIME(3) NOT NULL,
    dispatch_until DATETIME(3),
    attempt INT NOT NULL DEFAULT 0,
    retry_count INT NOT NULL DEFAULT 0,
    run_token VARCHAR(36),
    lease_until DATETIME(3),
    checkpoint_json ${jsonType},
    error_code VARCHAR(48),
    error_message VARCHAR(255),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_task_identity UNIQUE(project_id,plan_version,task_type,target_key),
    CONSTRAINT fk_task_project FOREIGN KEY(project_id) REFERENCES project(id)
);
CREATE INDEX ix_task_ready ON sub_task(status,next_run_at,dispatch_until);
CREATE INDEX ix_task_expired ON sub_task(status,lease_until);
