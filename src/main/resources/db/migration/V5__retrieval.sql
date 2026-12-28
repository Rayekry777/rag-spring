ALTER TABLE kb_doc_chunk ADD COLUMN search_text TEXT;
CREATE INDEX idx_chunk_terms ON kb_doc_chunk USING GIN (to_tsvector('simple'::regconfig, coalesce(search_text,content)));
CREATE TABLE kb_graph_edge (
    chunk_id BIGINT NOT NULL REFERENCES kb_doc_chunk(id) ON DELETE CASCADE,
    subject VARCHAR(80) NOT NULL,
    predicate VARCHAR(32) NOT NULL,
    object VARCHAR(80) NOT NULL,
    PRIMARY KEY (chunk_id, subject, predicate, object)
);
CREATE INDEX ix_kb_graph_edge_subject ON kb_graph_edge(subject);
CREATE INDEX ix_kb_graph_edge_object ON kb_graph_edge(object);
