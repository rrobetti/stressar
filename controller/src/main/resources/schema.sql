CREATE TABLE IF NOT EXISTS machines (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    host VARCHAR(253) NOT NULL,
    ssh_port INTEGER NOT NULL,
    ssh_username VARCHAR(64) NOT NULL
);

ALTER TABLE machines ADD COLUMN IF NOT EXISTS labels VARCHAR(4096) DEFAULT '[]' NOT NULL;
ALTER TABLE machines ADD COLUMN IF NOT EXISTS machine_groups VARCHAR(4096) DEFAULT '[]' NOT NULL;
ALTER TABLE machines ADD COLUMN IF NOT EXISTS target_version BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE machines ADD COLUMN IF NOT EXISTS credential_revision BIGINT DEFAULT 0 NOT NULL;

CREATE TABLE IF NOT EXISTS machine_discoveries (
    machine_id UUID PRIMARY KEY REFERENCES machines(id) ON DELETE CASCADE,
    captured_at VARCHAR(40) NOT NULL,
    details CLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS credential_vault (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    verifier VARBINARY(32)
);
INSERT INTO credential_vault (id, verifier)
SELECT 1, NULL WHERE NOT EXISTS (SELECT 1 FROM credential_vault WHERE id = 1);

CREATE TABLE IF NOT EXISTS machine_credentials (
    machine_id UUID NOT NULL REFERENCES machines(id) ON DELETE CASCADE,
    kind VARCHAR(32) NOT NULL,
    nonce VARBINARY(12) NOT NULL,
    ciphertext VARBINARY(65552) NOT NULL,
    PRIMARY KEY (machine_id, kind)
);

CREATE TABLE IF NOT EXISTS plans (
    id UUID PRIMARY KEY,
    name VARCHAR(1024) NOT NULL,
    duration_seconds BIGINT NOT NULL,
    document CLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS sql_workloads (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    statement_count INTEGER NOT NULL,
    document CLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS environments (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    component_count INTEGER NOT NULL,
    document CLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS environment_machines (
    environment_id UUID NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    machine_id UUID NOT NULL REFERENCES machines(id),
    PRIMARY KEY (environment_id, machine_id)
);

CREATE TABLE IF NOT EXISTS machine_reservations (
    machine_id UUID PRIMARY KEY REFERENCES machines(id),
    id UUID NOT NULL UNIQUE,
    purpose VARCHAR(120) NOT NULL,
    actor VARCHAR(120) NOT NULL,
    created_at VARCHAR(40) NOT NULL
);

CREATE TABLE IF NOT EXISTS experiments (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    description VARCHAR(4096),
    plan_id UUID NOT NULL REFERENCES plans(id)
);

ALTER TABLE experiments ADD COLUMN IF NOT EXISTS sql_bindings_version BIGINT DEFAULT 0 NOT NULL;

CREATE TABLE IF NOT EXISTS experiment_environments (
    experiment_id UUID NOT NULL REFERENCES experiments(id) ON DELETE CASCADE,
    environment_id UUID NOT NULL REFERENCES environments(id),
    position INTEGER NOT NULL,
    PRIMARY KEY (experiment_id, environment_id),
    UNIQUE (experiment_id, position)
);

CREATE TABLE IF NOT EXISTS experiment_sql_bindings (
    experiment_id UUID NOT NULL REFERENCES experiments(id) ON DELETE CASCADE,
    query_group VARCHAR(1024) NOT NULL,
    sql_workload_id UUID NOT NULL REFERENCES sql_workloads(id),
    PRIMARY KEY (experiment_id, query_group)
);

CREATE TABLE IF NOT EXISTS experiment_snapshots (
    id UUID PRIMARY KEY,
    experiment_id UUID NOT NULL,
    experiment_name VARCHAR(120) NOT NULL,
    captured_at VARCHAR(40) NOT NULL,
    document CLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS monitoring_profiles (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    prometheus_url VARCHAR(2048) NOT NULL
);
