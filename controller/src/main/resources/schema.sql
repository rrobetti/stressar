CREATE TABLE IF NOT EXISTS machines (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    host VARCHAR(253) NOT NULL,
    ssh_port INTEGER NOT NULL,
    ssh_username VARCHAR(64) NOT NULL
);

CREATE TABLE IF NOT EXISTS plans (
    id UUID PRIMARY KEY,
    name VARCHAR(1024) NOT NULL,
    duration_seconds BIGINT NOT NULL,
    document CLOB NOT NULL
);
