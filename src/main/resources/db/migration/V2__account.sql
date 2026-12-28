-- Existing installations must map each existing principal to its original ID.
CREATE TABLE kb_account (
    id BIGINT PRIMARY KEY CHECK (id > 0),
    username VARCHAR(100) UNIQUE NOT NULL,
    password_hash TEXT NOT NULL,
    department_id VARCHAR(100) NOT NULL,
    role VARCHAR(16) NOT NULL CHECK (role IN ('ADMIN','MEMBER')),
    enabled BOOLEAN NOT NULL DEFAULT FALSE
);
