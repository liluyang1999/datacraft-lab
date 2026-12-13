-- Shared preflight for V002, replay, read-only verification and recovery.
SET LOCAL search_path = pg_catalog;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '30s';

DO $migration$
DECLARE
  action constant text := current_setting('datacraft.schema_action');
  legacy boolean;
  history regclass;
  snapshot regclass;
  recorder regprocedure;
  versions integer[];
  body text;
  old_snapshot text;
  new_snapshot text;
  destination text;
  item record;
BEGIN
  IF current_database() <> 'datacraft' OR current_setting('server_encoding') <> 'UTF8'
     OR current_setting('server_version_num')::integer < 180000 THEN
    RAISE EXCEPTION 'Expected PostgreSQL 18 or later and the UTF-8 datacraft database';
  END IF;
  PERFORM pg_advisory_xact_lock(1684108385, 1);
  legacy := to_regnamespace('datacraft') IS NOT NULL;
  IF legacy THEN
    IF to_regnamespace('core') IS NOT NULL OR to_regnamespace('meta') IS NOT NULL THEN
      RAISE EXCEPTION 'Conflicting core or meta schema';
    END IF;
    history := 'datacraft.schema_migrations'::regclass;
    snapshot := 'datacraft.engine_snapshots'::regclass;
    recorder := 'datacraft.record_engine_snapshot(text,jsonb)'::regprocedure;
  ELSE
    history := 'meta.schema_history'::regclass;
    snapshot := 'core.engine_snapshot'::regclass;
    recorder := 'core.record_engine_snapshot(text,jsonb)'::regprocedure;
  END IF;

  -- Never rename a namespace that also owns another application's objects.
  IF EXISTS (
    SELECT FROM pg_namespace n
    WHERE n.nspname IN ('datacraft', 'core', 'meta') AND (
      n.nspowner <> current_user::regrole OR
      EXISTS (SELECT FROM aclexplode(n.nspacl) a WHERE a.grantee = 0) OR
      EXISTS (SELECT FROM pg_depend d WHERE d.refclassid = 'pg_namespace'::regclass
        AND d.refobjid = n.oid AND NOT (
          (d.classid = 'pg_class'::regclass AND d.objid IN (history, snapshot)) OR
          (d.classid = 'pg_proc'::regclass AND d.objid = recorder))))
  ) THEN
    RAISE EXCEPTION 'Unexpected namespace owner or unmanaged objects';
  END IF;
  IF EXISTS (SELECT FROM pg_class WHERE oid IN (history, snapshot)
               AND (relkind <> 'r' OR relowner <> current_user::regrole OR relrowsecurity OR relhasrules
                    OR EXISTS (SELECT FROM aclexplode(relacl) a WHERE a.grantee = 0)))
     OR EXISTS (SELECT FROM pg_trigger WHERE tgrelid IN (history, snapshot) AND NOT tgisinternal) THEN
    RAISE EXCEPTION 'Unexpected snapshot tables or triggers';
  END IF;
  IF action <> 'check' THEN
    EXECUTE format('LOCK TABLE %s, %s IN ACCESS EXCLUSIVE MODE', history, snapshot);
  END IF;
  IF (SELECT array_agg(attname ORDER BY attnum) FROM pg_attribute WHERE attrelid = history AND attnum > 0)
      IS DISTINCT FROM ARRAY['version','installed_at']::name[]
     OR (SELECT array_agg(attname ORDER BY attnum) FROM pg_attribute WHERE attrelid = snapshot AND attnum > 0)
      IS DISTINCT FROM ARRAY['source_id','observed_at','engine_started_at','jobs','max_concurrent_runs',
                             'active','started','succeeded','failed','rejected']::name[]
     OR (SELECT array_agg(atttypid::regtype ORDER BY attnum) FROM pg_attribute
           WHERE attrelid = history AND attnum > 0 AND attnotnull)
      IS DISTINCT FROM ARRAY['integer','timestamptz']::regtype[]
     OR (SELECT array_agg(atttypid::regtype ORDER BY attnum) FROM pg_attribute
           WHERE attrelid = snapshot AND attnum > 0 AND attnotnull)
      IS DISTINCT FROM ARRAY['text','timestamptz','timestamptz','integer','integer','integer',
                             'bigint','bigint','bigint','bigint']::regtype[]
     OR (SELECT count(*) FROM pg_constraint WHERE conrelid IN (history, snapshot)
           AND contype = 'p' AND conkey = ARRAY[1]::smallint[]) <> 2
     OR (SELECT count(*) FROM pg_constraint WHERE conrelid = snapshot AND contype = 'c' AND convalidated) <> 11
     OR (SELECT count(*) FROM pg_constraint WHERE conrelid = history AND contype = 'c' AND convalidated) <> 1 THEN
    RAISE EXCEPTION 'Unexpected snapshot columns or constraints';
  END IF;

  EXECUTE format('SELECT array_agg(version ORDER BY version) FROM %s', history) INTO versions;
  IF versions IS DISTINCT FROM (CASE WHEN legacy THEN ARRAY[1] ELSE ARRAY[1,2] END) THEN
    RAISE EXCEPTION 'Unexpected migration history';
  END IF;
  -- A PL/pgSQL string body retains qualified table names after ALTER SCHEMA.
  -- Pin the V001 source (LF) before changing the single INSERT target in either direction.
  SELECT replace(prosrc, chr(13), '') INTO body FROM pg_proc WHERE oid = recorder
    AND proowner = current_user::regrole AND NOT prosecdef AND prorettype = 'boolean'::regtype
    AND NOT EXISTS (SELECT FROM aclexplode(coalesce(proacl, acldefault('f', proowner))) a WHERE a.grantee = 0)
    AND proconfig = ARRAY['search_path=pg_catalog'] AND prolang = (SELECT oid FROM pg_language WHERE lanname = 'plpgsql');
  IF encode(sha256(convert_to(body, 'UTF8')), 'hex') IS DISTINCT FROM
     (CASE WHEN legacy THEN '1771df81da246a8d47bec442065b3c3ae2567cc000e94f9a3394bbb8ddf1a5d2'
      ELSE 'fcdf7a6eba0cd90b17236d99ecf8b790118cc4688da204153ec095047aa42e20' END) THEN
    RAISE EXCEPTION 'Unexpected snapshot function definition';
  END IF;

  IF action = 'upgrade' AND legacy THEN
    ALTER SCHEMA datacraft RENAME TO core;
    CREATE SCHEMA meta;
    REVOKE ALL ON SCHEMA meta FROM PUBLIC;
    ALTER TABLE core.schema_migrations SET SCHEMA meta;
    ALTER TABLE meta.schema_migrations RENAME TO schema_history;
    ALTER TABLE core.engine_snapshots RENAME TO engine_snapshot;
    INSERT INTO meta.schema_history (version) VALUES (2);
    destination := 'core';
    old_snapshot := 'datacraft.engine_snapshots';
    new_snapshot := 'core.engine_snapshot';
  ELSIF action = 'downgrade' AND NOT legacy THEN
    IF EXISTS (SELECT FROM pg_namespace n, LATERAL aclexplode(n.nspacl) a
               WHERE n.nspname = 'meta' AND a.grantee <> n.nspowner) THEN
      RAISE EXCEPTION 'Review custom meta grants before rollback';
    END IF;
    DELETE FROM meta.schema_history WHERE version = 2;
    ALTER TABLE meta.schema_history RENAME TO schema_migrations;
    ALTER TABLE meta.schema_migrations SET SCHEMA core;
    ALTER TABLE core.engine_snapshot RENAME TO engine_snapshots;
    DROP SCHEMA meta RESTRICT;
    ALTER SCHEMA core RENAME TO datacraft;
    destination := 'datacraft';
    old_snapshot := 'core.engine_snapshot';
    new_snapshot := 'datacraft.engine_snapshots';
  ELSIF (action IN ('upgrade', 'check') AND NOT legacy) OR (action = 'downgrade' AND legacy) THEN
    RETURN;
  ELSE
    RAISE EXCEPTION 'Expected a valid V002 operation and schema';
  END IF;

  -- Keep each primary index and its grants in place. Rename only generated prefixes.
  FOR item IN SELECT conrelid::regclass AS relation, conname, relname,
                     CASE WHEN conrelid = snapshot THEN split_part(old_snapshot, '.', 2)
                          WHEN legacy THEN 'schema_migrations' ELSE 'schema_history' END AS prefix
              FROM pg_constraint JOIN pg_class ON pg_class.oid = conrelid
              WHERE conrelid IN (snapshot, history)
  LOOP
    IF starts_with(item.conname, item.prefix || '_') THEN
      EXECUTE format('ALTER TABLE %s RENAME CONSTRAINT %I TO %I', item.relation,
                     item.conname, item.relname || substr(item.conname, length(item.prefix) + 1));
    END IF;
  END LOOP;
  EXECUTE format('CREATE OR REPLACE FUNCTION %I.record_engine_snapshot(source text, sample jsonb)
    RETURNS boolean LANGUAGE plpgsql SECURITY INVOKER SET search_path = pg_catalog AS %L',
    destination, replace(body, old_snapshot, new_snapshot));
END
$migration$;
