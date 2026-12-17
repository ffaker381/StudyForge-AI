CREATE INDEX ix_task_dispatch ON sub_task(dispatch_status, next_run_at);

-- M1 persisted the outline and chunks synchronously, before there was a task ledger.
INSERT INTO sub_task (project_id,plan_version,task_type,status,dispatch_status,next_run_at,checkpoint_json)
SELECT p.id,0,'PARSE','SUCCEEDED','IMPORTED',p.updated_at,'{"imported":true}'
FROM project p
WHERE p.status='WAIT_CONFIRM' AND p.deleted_at IS NULL AND p.plan_version=0
  AND EXISTS (SELECT 1 FROM document d WHERE d.project_id=p.id AND d.parse_status='READY')
  AND NOT EXISTS (SELECT 1 FROM sub_task t WHERE t.project_id=p.id AND t.task_type='PARSE');
