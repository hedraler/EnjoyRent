-- Vector extension is installed by the cluster administrator, never by the application.
CREATE SCHEMA semantic;
CREATE TABLE semantic.generation (
    generation bigint PRIMARY KEY CHECK (generation > 0),
    environment text NOT NULL CHECK (environment IN ('dev','test','exercise','bench','prod')),
    model text NOT NULL CHECK (model = 'text-embedding-v4'),
    dimensions integer NOT NULL CHECK (dimensions = 1024),
    template text NOT NULL CHECK (template = 'rent-v1'),
    phase text NOT NULL DEFAULT 'FILLING' CHECK (phase IN ('FILLING','READY','RETIRED')),
    cursor_id bigint NOT NULL DEFAULT 0,
    scanned boolean NOT NULL DEFAULT false,
    region_version bigint NOT NULL DEFAULT 0,
    created_at timestamptz(3) NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE semantic.active_generation (
    slot text PRIMARY KEY CHECK (slot IN ('shadow','active')),
    generation bigint NOT NULL REFERENCES semantic.generation,
    changed_at timestamptz(3) NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE semantic.unit_state (
    generation bigint NOT NULL REFERENCES semantic.generation,
    unit_id bigint NOT NULL CHECK (unit_id>0),
    property_id bigint NOT NULL CHECK (property_id>0),
    revision bigint NOT NULL CHECK (revision>=0),
    tombstone boolean NOT NULL,
    source_digest char(64) NOT NULL,
    doc_key char(64),
    content_key char(64),
    city text,
    district text,
    mode text CHECK (mode IN ('ROOM','WHOLE')),
    rent_fen bigint CHECK (rent_fen > 0),
    updated_at timestamptz(3) NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY(generation,unit_id),
    CHECK ((doc_key IS NULL)=(content_key IS NULL)),
    CHECK (CASE WHEN tombstone THEN num_nonnulls(city,district,mode,rent_fen,doc_key,content_key)=0
                ELSE num_nonnulls(city,district,mode,rent_fen)=4 END)
) PARTITION BY LIST(generation);
CREATE INDEX state_filter ON semantic.unit_state(city,district,mode,rent_fen)
    WHERE NOT tombstone AND doc_key IS NOT NULL;
CREATE INDEX state_property ON semantic.unit_state(property_id,unit_id);

CREATE TABLE semantic.unit_vector (
    generation bigint NOT NULL,
    unit_id bigint NOT NULL,
    content_key char(64) NOT NULL,
    embedding vector(1024) NOT NULL CHECK (vector_norm(embedding)>0),
    PRIMARY KEY(generation,unit_id),
    FOREIGN KEY(generation,unit_id) REFERENCES semantic.unit_state
) PARTITION BY LIST(generation);

-- Same screen of public data as AssistantCatalog. No model credentials or tenant data.
CREATE TABLE semantic.task (
    generation bigint NOT NULL,
    unit_id bigint NOT NULL,
    revision bigint NOT NULL,
    source_digest char(64) NOT NULL,
    snapshot jsonb NOT NULL,
    lease_id uuid,
    available_at timestamptz(3) NOT NULL DEFAULT clock_timestamp(),
    attempts integer NOT NULL DEFAULT 0,
    PRIMARY KEY(generation,unit_id),
    FOREIGN KEY(generation,unit_id) REFERENCES semantic.unit_state
);
CREATE INDEX task_due ON semantic.task(generation,available_at,unit_id);
CREATE TABLE semantic.refresh (
    generation bigint NOT NULL REFERENCES semantic.generation,
    property_id bigint NOT NULL,
    revision bigint NOT NULL,
    available_at timestamptz(3) NOT NULL DEFAULT clock_timestamp(),
    attempts integer NOT NULL DEFAULT 0,
    PRIMARY KEY(generation,property_id)
);
CREATE INDEX refresh_due ON semantic.refresh(available_at,generation,property_id);
