-- Backfill and install the maintenance trigger in the same transaction.
-- Spread writes for a popular district across 32 rows. Never count unfinished documents.
LOCK TABLE semantic.unit_state IN SHARE ROW EXCLUSIVE MODE;
CREATE TABLE semantic.region (
    generation bigint NOT NULL REFERENCES semantic.generation,
    city text NOT NULL,
    district text NOT NULL,
    bucket smallint NOT NULL CHECK (bucket BETWEEN 0 AND 31),
    units bigint NOT NULL CHECK (units >= 0),
    changes bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (generation,city,district,bucket)
);
INSERT INTO semantic.region(generation,city,district,bucket,units)
SELECT generation,city,district,(unit_id % 32)::smallint,count(*)
FROM semantic.unit_state WHERE NOT tombstone AND doc_key IS NOT NULL
GROUP BY generation,city,district,(unit_id % 32)::smallint;

CREATE FUNCTION semantic.maintain_region() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $body$
DECLARE
    was_visible boolean := TG_OP <> 'INSERT' AND OLD.doc_key IS NOT NULL AND NOT OLD.tombstone;
    is_visible boolean := TG_OP <> 'DELETE' AND NEW.doc_key IS NOT NULL AND NOT NEW.tombstone;
BEGIN
    IF was_visible AND is_visible AND
        (OLD.generation,OLD.unit_id,OLD.city,OLD.district) =
        (NEW.generation,NEW.unit_id,NEW.city,NEW.district) THEN
        RETURN NULL;
    END IF;
    IF was_visible THEN
        UPDATE semantic.region SET units=units-1,changes=changes+1
          WHERE generation=OLD.generation AND city=OLD.city AND district=OLD.district
            AND bucket=OLD.unit_id % 32;
        IF NOT FOUND THEN RAISE EXCEPTION 'Missing semantic region counter'; END IF;
    END IF;
    IF is_visible THEN
        INSERT INTO semantic.region AS r(generation,city,district,bucket,units,changes)
        VALUES (NEW.generation,NEW.city,NEW.district,NEW.unit_id % 32,1,1)
        ON CONFLICT(generation,city,district,bucket)
        DO UPDATE SET units=r.units+1,changes=r.changes+1;
    END IF;
    RETURN NULL;
END
$body$;
REVOKE ALL ON FUNCTION semantic.maintain_region() FROM PUBLIC;
CREATE TRIGGER update_semantic_region AFTER INSERT OR UPDATE OR DELETE ON semantic.unit_state
    FOR EACH ROW EXECUTE FUNCTION semantic.maintain_region();
