-- Run with the prior workers stopped. No object storage writes in this migration.
ALTER TABLE kb_document ADD COLUMN desired_version integer NOT NULL DEFAULT 0;
UPDATE kb_document SET desired_version = version;
ALTER TABLE kb_index_task
    ADD COLUMN target_version integer,
    ADD COLUMN object_key varchar(500),
    ADD COLUMN input_name varchar(255),
    ADD COLUMN input_size bigint,
    ADD COLUMN submitted_by bigint,
    ADD COLUMN content_hash varchar(64),
    ADD COLUMN due_at timestamp NOT NULL DEFAULT LOCALTIMESTAMP,
    ADD COLUMN lease_until timestamp,
    ADD COLUMN attempts integer NOT NULL DEFAULT 0;
CREATE UNIQUE INDEX uq_index_generation ON kb_index_task(doc_id,target_version);
CREATE INDEX idx_index_due ON kb_index_task(due_at,id) WHERE status IN ('PENDING','RUNNING');
-- Historical tasks had no immutable input snapshot. Only a published current file is reconstructible.
INSERT INTO kb_index_task(doc_id,task_type,status,target_version,object_key,input_name,input_size,
                          submitted_by,created_at,finished_at)
SELECT id,'BASELINE','DONE',version,minio_path,file_name,file_size,uploaded_by,uploaded_at,indexed_at
FROM kb_document WHERE NOT is_deleted AND status='DONE' AND version>0;
