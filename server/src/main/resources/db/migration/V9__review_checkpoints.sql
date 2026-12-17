CREATE TABLE review_checkpoint (
    project_id BIGINT UNSIGNED NOT NULL,
    plan_version INT NOT NULL,
    item_key VARCHAR(100) NOT NULL,
    round_no INT NOT NULL,
    operation VARCHAR(16) NOT NULL,
    model VARCHAR(128) NOT NULL,
    prompt_version VARCHAR(32) NOT NULL,
    input_hash CHAR(64) NOT NULL,
    result_json LONGTEXT NOT NULL,
    result_hash CHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(project_id,plan_version,item_key,round_no,operation),
    FOREIGN KEY(project_id) REFERENCES project(id)
);
