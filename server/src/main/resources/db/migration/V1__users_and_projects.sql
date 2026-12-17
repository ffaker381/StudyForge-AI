CREATE TABLE app_user (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    login_name VARCHAR(32) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    CONSTRAINT uk_user_login UNIQUE (login_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE project (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id BIGINT UNSIGNED NOT NULL,
    title VARCHAR(120) NOT NULL,
    goal VARCHAR(2000) NOT NULL,
    options_json ${jsonType} NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
    stage VARCHAR(32) NULL,
    plan_json ${jsonType} NULL,
    plan_version INT NOT NULL DEFAULT 0,
    lock_version INT NOT NULL DEFAULT 0,
    usage_json ${jsonType} NULL,
    deleted_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    CONSTRAINT fk_project_owner FOREIGN KEY (user_id) REFERENCES app_user(id)
);
CREATE INDEX ix_project_owner_visible ON project(user_id, deleted_at, updated_at, id);
