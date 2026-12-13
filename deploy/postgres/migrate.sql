-- Run in a dedicated psql process. The session lock also covers initial V001 selection.
\set ON_ERROR_STOP on
SET lock_timeout = '5s';
SET statement_timeout = '30s';
SET search_path = pg_catalog;
DO $guard$
BEGIN
  IF current_setting('server_version_num')::integer < 180000 THEN
    RAISE EXCEPTION 'PostgreSQL 18 or later required';
  END IF;
END
$guard$;
SELECT pg_advisory_lock(1684108385, 1) AS migration_lock \gset
SELECT to_regnamespace('datacraft') IS NULL AND to_regnamespace('core') IS NULL
       AND to_regnamespace('meta') IS NULL AS install_v1 \gset
\if :install_v1
  \ir V001__engine_snapshots.sql
\endif
\ir V002__core_and_meta.sql
SELECT pg_advisory_unlock(1684108385, 1) AS released \gset
