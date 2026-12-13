-- Explicit V002 -> V001 recovery. Stop writers and switch clients back to V001 together.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL datacraft.schema_action = 'downgrade';
\ir schema_v2.sql
COMMIT;
