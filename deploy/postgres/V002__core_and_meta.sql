\set ON_ERROR_STOP on
BEGIN;
SET LOCAL datacraft.schema_action = 'upgrade';
\ir schema_v2.sql
COMMIT;
