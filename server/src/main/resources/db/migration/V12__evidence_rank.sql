-- Frozen chunk order per confirmed chapter. Regeneration reuses the same chapter boundaries.
ALTER TABLE project ADD COLUMN evidence_rank_json LONGTEXT;
