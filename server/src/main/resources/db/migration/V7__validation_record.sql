CREATE TABLE validation_record (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    artifact_id BIGINT UNSIGNED NOT NULL,
    round_no INT NOT NULL,
    check_type VARCHAR(32) NOT NULL,
    verdict VARCHAR(24) NOT NULL,
    issues_json ${jsonType} NOT NULL,
    action VARCHAR(32) NOT NULL,
    model VARCHAR(128) NOT NULL,
    usage_json ${jsonType} NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_validation_round UNIQUE (artifact_id,round_no,check_type),
    CONSTRAINT fk_validation_item FOREIGN KEY (artifact_id) REFERENCES artifact(id) ON DELETE CASCADE
);
CREATE INDEX ix_artifact_delivery ON artifact(project_id,plan_version,status);
