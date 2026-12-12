-- Run as the database owner on the dedicated UTF-8 datacraft database.
BEGIN;
SET LOCAL search_path = pg_catalog;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '30s';

DO $migration$
BEGIN
  IF current_database() <> 'datacraft' OR current_setting('server_encoding') <> 'UTF8' THEN
    RAISE EXCEPTION 'Expected the UTF-8 datacraft database';
  END IF;
  PERFORM pg_advisory_xact_lock(1684108385, 1);
  IF to_regnamespace('datacraft') IS NOT NULL THEN
    IF to_regclass('datacraft.schema_migrations') IS NULL THEN
      RAISE EXCEPTION 'Unmanaged datacraft schema';
    END IF;
    IF (SELECT array_agg(version) FROM datacraft.schema_migrations) IS DISTINCT FROM ARRAY[1]
       OR to_regprocedure('datacraft.record_engine_snapshot(text,jsonb)') IS NULL THEN
      RAISE EXCEPTION 'Unexpected datacraft revision';
    END IF;
    PERFORM source_id, observed_at, engine_started_at, jobs, max_concurrent_runs,
            active, started, succeeded, failed, rejected
      FROM datacraft.engine_snapshots LIMIT 0;
    RETURN;
  END IF;

  CREATE SCHEMA datacraft;
  REVOKE ALL ON SCHEMA datacraft FROM PUBLIC;
  CREATE TABLE datacraft.schema_migrations (
    version integer PRIMARY KEY CHECK (version > 0),
    installed_at timestamptz NOT NULL DEFAULT transaction_timestamp()
  );
  CREATE TABLE datacraft.engine_snapshots (
    source_id text PRIMARY KEY CHECK (source_id COLLATE "C" ~ '^[a-z0-9][a-z0-9_-]{0,62}$'),
    observed_at timestamptz NOT NULL CHECK (isfinite(observed_at)),
    engine_started_at timestamptz NOT NULL CHECK (isfinite(engine_started_at)),
    jobs integer NOT NULL CHECK (jobs >= 0),
    max_concurrent_runs integer NOT NULL CHECK (max_concurrent_runs > 0),
    active integer NOT NULL CHECK (active BETWEEN 0 AND max_concurrent_runs),
    started bigint NOT NULL CHECK (started >= 0),
    succeeded bigint NOT NULL CHECK (succeeded >= 0),
    failed bigint NOT NULL CHECK (failed >= 0),
    rejected bigint NOT NULL CHECK (rejected >= 0),
    CONSTRAINT consistent_runs CHECK (started = succeeded::numeric + failed + active)
  );
  REVOKE ALL ON TABLE datacraft.schema_migrations, datacraft.engine_snapshots FROM PUBLIC;

  CREATE FUNCTION datacraft.record_engine_snapshot(source text, sample jsonb)
  RETURNS boolean LANGUAGE plpgsql SECURITY INVOKER SET search_path = pg_catalog AS $record$
  DECLARE
    field text;
    counters constant text[] := ARRAY['jobs','maxConcurrentRuns','active','started','succeeded','failed','rejected'];
    instant_pattern constant text := '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})$';
  BEGIN
    IF jsonb_typeof(sample) IS DISTINCT FROM 'object'
       OR jsonb_typeof(sample->'startedAt') IS DISTINCT FROM 'string'
       OR jsonb_typeof(sample->'observedAt') IS DISTINCT FROM 'string'
       OR (sample->>'startedAt') !~ instant_pattern
       OR (sample->>'observedAt') !~ instant_pattern
       OR sample - counters - 'startedAt' - 'observedAt' <> '{}'::jsonb THEN
      RAISE EXCEPTION 'Unexpected snapshot fields' USING ERRCODE = '22023';
    END IF;
    FOREACH field IN ARRAY counters LOOP
      IF jsonb_typeof(sample->field) IS DISTINCT FROM 'number' THEN
        RAISE EXCEPTION 'Expected numeric counters' USING ERRCODE = '22023';
      END IF;
    END LOOP;
    INSERT INTO datacraft.engine_snapshots AS current_sample
        (source_id, observed_at, engine_started_at, jobs, max_concurrent_runs,
         active, started, succeeded, failed, rejected)
    VALUES (source, (sample->>'observedAt')::timestamptz, (sample->>'startedAt')::timestamptz,
            (sample->>'jobs')::integer, (sample->>'maxConcurrentRuns')::integer,
            (sample->>'active')::integer, (sample->>'started')::bigint,
            (sample->>'succeeded')::bigint, (sample->>'failed')::bigint, (sample->>'rejected')::bigint)
    ON CONFLICT (source_id) DO UPDATE SET
        observed_at = EXCLUDED.observed_at, engine_started_at = EXCLUDED.engine_started_at,
        jobs = EXCLUDED.jobs, max_concurrent_runs = EXCLUDED.max_concurrent_runs,
        active = EXCLUDED.active, started = EXCLUDED.started, succeeded = EXCLUDED.succeeded,
        failed = EXCLUDED.failed, rejected = EXCLUDED.rejected
    WHERE EXCLUDED.observed_at > current_sample.observed_at;
    RETURN FOUND;
  END
  $record$;
  REVOKE EXECUTE ON FUNCTION datacraft.record_engine_snapshot(text, jsonb) FROM PUBLIC;
  INSERT INTO datacraft.schema_migrations (version) VALUES (1);
END
$migration$;
COMMIT;
