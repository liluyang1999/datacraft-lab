-- Use psql -X -v source=... -f record.sql. Read one sanitized JSON record from stdin.
\set ON_ERROR_STOP on
\prompt sample
BEGIN;
SET LOCAL search_path = pg_catalog;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '15s';
DO $guard$
BEGIN
  IF current_database() <> 'datacraft' THEN
    RAISE EXCEPTION 'Expected the datacraft database';
  END IF;
END
$guard$;
SELECT datacraft.record_engine_snapshot(:'source', :'sample'::jsonb);
COMMIT;
