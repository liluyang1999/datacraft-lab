-- Run as the migration owner. Verify the managed objects without writing observations.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL datacraft.schema_action = 'check';
\ir schema_v2.sql
SELECT current_database(), current_setting('server_encoding'), max(version),
       (SELECT count(*) FROM core.engine_snapshot) AS sources FROM meta.schema_history;
COMMIT;
