ALTER TABLE kb_doc_chunk ADD COLUMN IF NOT EXISTS embedding_space varchar(100) NOT NULL DEFAULT 'legacy';
