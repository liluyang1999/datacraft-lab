-- Disposable test database only. Every mutation, including the sentinel, is rolled back.
BEGIN;
SET LOCAL search_path = pg_catalog;
DO $contract$
DECLARE
  observation constant jsonb := '{"observedAt":"2026-12-01T01:00:00Z","startedAt":"2026-12-01T00:00:00Z",
    "jobs":3,"maxConcurrentRuns":2,"active":1,"started":8,"succeeded":6,"failed":1,"rejected":0}';
  invalid jsonb;
  original_count bigint;
BEGIN
  IF current_database() <> 'datacraft' OR to_regnamespace('datacraft') IS NOT NULL OR
      (SELECT array_agg(version ORDER BY version) FROM meta.schema_history) IS DISTINCT FROM ARRAY[1,2] THEN
    RAISE EXCEPTION 'Unexpected database or migration history';
  END IF;
  SELECT count(*) INTO original_count FROM core.engine_snapshot;
  IF NOT core.record_engine_snapshot('contract-test', observation) THEN
    RAISE EXCEPTION 'First observation lost';
  END IF;
  IF core.record_engine_snapshot('contract-test', observation)
    OR core.record_engine_snapshot('contract-test', observation || '{"observedAt":"2026-12-01T00:59:59Z"}') THEN
    RAISE EXCEPTION 'A duplicate or older sample replaced the current one';
  END IF;
  IF NOT core.record_engine_snapshot('contract-test',
      observation || '{"observedAt":"2026-12-01T01:00:01Z","rejected":4}') THEN
    RAISE EXCEPTION 'Newer observation lost';
  END IF;
  FOREACH invalid IN ARRAY ARRAY[
      '{"active":3,"started":10}', '{"started":7}', '{"jobs":-1}', '{"failed":-1,"succeeded":8}',
      '{"rejected":null}', '{"started":1.5}', '{"started":9223372036854775808}', '{"observedAt":"infinity"}',
      '{"active":true}', '{"startedAt":null}', '{"jobs":"3"}', '{"unknown":"unexpected"}',
      '{"observedAt":"now"}', '{"startedAt":"2026-12-12"}'
  ]::jsonb[] LOOP
    BEGIN
      PERFORM core.record_engine_snapshot('invalid', observation || invalid);
      RAISE EXCEPTION 'Invalid aggregate accepted';
    EXCEPTION WHEN data_exception OR integrity_constraint_violation THEN NULL;
    END;
  END LOOP;
  BEGIN
    PERFORM core.record_engine_snapshot('/path', observation);
    RAISE EXCEPTION 'Unsafe source accepted';
  EXCEPTION WHEN check_violation THEN NULL;
  END;
  IF (SELECT count(*) FROM core.engine_snapshot) <> original_count + 1 OR
      (SELECT rejected FROM core.engine_snapshot WHERE source_id = 'contract-test') IS DISTINCT FROM 4 THEN
    RAISE EXCEPTION 'Expected exactly one latest sample per source';
  END IF;
END
$contract$;
ROLLBACK;
