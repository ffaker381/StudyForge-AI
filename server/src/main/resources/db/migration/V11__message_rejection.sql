-- Store bounded diagnostics only. Never retain the original message or credentials.
CREATE TABLE message_rejection (
    digest CHAR(64) PRIMARY KEY,
    reason VARCHAR(32) NOT NULL,
    rejected_at DATETIME(3) NOT NULL
);
CREATE INDEX ix_rejection_time ON message_rejection(rejected_at);
