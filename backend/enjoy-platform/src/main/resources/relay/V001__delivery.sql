-- Additive operational schema. Old clients keep their own release history and exact outbox contract.
CREATE SCHEMA relay_v1;
REVOKE ALL ON SCHEMA relay_v1 FROM PUBLIC;
CREATE TABLE relay_v1.installation(
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    version integer NOT NULL CHECK (version=1), checksum char(64) NOT NULL,
    installed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE relay_v1.deferred(
    ordinal bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    stage text NOT NULL CHECK (stage IN ('SEND','APPLY','INVALID')),
    source varchar(32) NOT NULL, stream varchar(264) NOT NULL,
    event_id varchar(96) NOT NULL, envelope bytea,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    retry_after timestamptz NOT NULL DEFAULT clock_timestamp(),
    parked boolean NOT NULL DEFAULT false, reason varchar(96) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE(stage,source,event_id),
    CHECK ((stage='APPLY') = (envelope IS NOT NULL)),
    CHECK (stage <> 'INVALID' OR parked)
);
CREATE INDEX deferred_stream ON relay_v1.deferred(stage,stream,ordinal);
CREATE INDEX deferred_ready ON relay_v1.deferred(stage,retry_after) WHERE NOT parked;
CREATE TABLE relay_v1.replays(
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ordinal bigint NOT NULL, stage text NOT NULL, ticket varchar(64) NOT NULL,
    previous_attempts integer NOT NULL, replayed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX m75_pending_heads ON public.domain_event_outbox(aggregate_type,aggregate_id,id)
    WHERE status='PENDING' AND schema_version=2;
