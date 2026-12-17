CREATE TABLE document (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    filename VARCHAR(255) NOT NULL,
    mime_type VARCHAR(120) NOT NULL,
    byte_size BIGINT NOT NULL,
    sha256 BINARY(32) NOT NULL,
    object_key VARCHAR(255) NOT NULL,
    parse_status VARCHAR(24) NOT NULL,
    error_code VARCHAR(64),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_doc_hash UNIQUE(project_id, sha256),
    CONSTRAINT fk_document_project FOREIGN KEY(project_id) REFERENCES project(id)
);

CREATE TABLE document_chunk (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    document_id BIGINT UNSIGNED NOT NULL,
    project_id BIGINT UNSIGNED NOT NULL,
    seq INT NOT NULL,
    heading_path VARCHAR(512),
    page_start INT,
    page_end INT,
    paragraph_no INT NOT NULL,
    content TEXT NOT NULL,
    content_hash BINARY(32) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_chunk_order UNIQUE(document_id, seq),
    CONSTRAINT fk_chunk_doc FOREIGN KEY(document_id) REFERENCES document(id) ON DELETE CASCADE
);
CREATE INDEX ix_chunk_project ON document_chunk(project_id, seq);

CREATE TABLE artifact (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    plan_version INT NOT NULL,
    kind VARCHAR(24) NOT NULL,
    item_key VARCHAR(64) NOT NULL,
    revision INT NOT NULL DEFAULT 1,
    content_json ${jsonType} NOT NULL,
    evidence_json ${jsonType} NOT NULL,
    status VARCHAR(24) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_artifact_revision UNIQUE(project_id,plan_version,kind,item_key,revision),
    CONSTRAINT fk_artifact_project FOREIGN KEY(project_id) REFERENCES project(id)
);

CREATE TABLE export_file (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    plan_version INT NOT NULL,
    format VARCHAR(12) NOT NULL,
    object_key VARCHAR(255) NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 BINARY(32) NOT NULL,
    status VARCHAR(24) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_export_version UNIQUE(project_id, plan_version, format),
    CONSTRAINT fk_export_project FOREIGN KEY(project_id) REFERENCES project(id)
);
