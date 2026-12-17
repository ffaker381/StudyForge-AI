ALTER TABLE document_chunk ADD COLUMN candidates_json ${jsonType};
ALTER TABLE document_chunk ADD COLUMN index_status VARCHAR(20) NOT NULL DEFAULT 'PENDING';
ALTER TABLE document_chunk ADD COLUMN index_version INT NOT NULL DEFAULT 1;
ALTER TABLE document_chunk ADD COLUMN indexed_at DATETIME(3);
ALTER TABLE artifact ADD COLUMN index_status VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUIRED';
ALTER TABLE artifact ADD COLUMN index_version INT NOT NULL DEFAULT 1;
ALTER TABLE artifact ADD COLUMN indexed_at DATETIME(3);
UPDATE artifact SET index_status='PENDING' WHERE kind='QUESTION' AND status='ACCEPTED';
CREATE INDEX ix_chunk_hash ON document_chunk(project_id,content_hash);

CREATE TABLE knowledge_concept (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    name VARCHAR(200) NOT NULL,
    normalized_name VARCHAR(200) NOT NULL,
    scope_key VARCHAR(100) NOT NULL,
    aliases_json ${jsonType} NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE(project_id,normalized_name,scope_key),
    FOREIGN KEY(project_id) REFERENCES project(id)
);

CREATE TABLE knowledge_claim (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT UNSIGNED NOT NULL,
    concept_id BIGINT UNSIGNED NOT NULL,
    statement TEXT NOT NULL,
    conditions_json ${jsonType} NOT NULL,
    claim_hash BINARY(32) NOT NULL,
    relation VARCHAR(32) NOT NULL,
    conflict_group VARCHAR(64),
    review_status VARCHAR(24) NOT NULL,
    index_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    index_version INT NOT NULL DEFAULT 1,
    indexed_at DATETIME(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE(concept_id,claim_hash),
    FOREIGN KEY(project_id) REFERENCES project(id),
    FOREIGN KEY(concept_id) REFERENCES knowledge_concept(id) ON DELETE CASCADE
);
CREATE INDEX ix_claim_review ON knowledge_claim(project_id,review_status);

CREATE TABLE claim_source (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    claim_id BIGINT UNSIGNED NOT NULL,
    chunk_id BIGINT UNSIGNED NOT NULL,
    start_offset INT NOT NULL,
    end_offset INT NOT NULL,
    excerpt TEXT NOT NULL,
    UNIQUE(claim_id,chunk_id,start_offset,end_offset),
    FOREIGN KEY(claim_id) REFERENCES knowledge_claim(id) ON DELETE CASCADE,
    FOREIGN KEY(chunk_id) REFERENCES document_chunk(id) ON DELETE CASCADE
);
CREATE INDEX ix_source_chunk ON claim_source(chunk_id);
CREATE INDEX ix_document_chunk_sync ON document_chunk(index_status,updated_at);
CREATE INDEX ix_knowledge_claim_sync ON knowledge_claim(index_status,updated_at);
CREATE INDEX ix_artifact_sync ON artifact(index_status,updated_at);

INSERT INTO sub_task(project_id,plan_version,task_type,target_key,next_run_at)
SELECT id,plan_version,'INDEX','BACKFILL',CURRENT_TIMESTAMP(3)
FROM project WHERE deleted_at IS NULL AND status IN ('WAIT_CONFIRM','COMPLETED','PARTIAL_SUCCESS');
