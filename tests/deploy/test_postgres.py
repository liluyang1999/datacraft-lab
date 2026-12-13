"""PostgreSQL target selection is explicit and isolated from ambient libpq settings."""

import configparser
import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

DIRECTORY = Path(__file__).resolve().parents[2] / "deploy" / "postgres"
SPEC = importlib.util.spec_from_file_location("snapshot", DIRECTORY / "snapshot.py")
assert SPEC is not None and SPEC.loader is not None
snapshot = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(snapshot)


class TargetTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.file = Path(temp.name) / "test"
        self.file.touch()
        self.env = {"PGHOSTADDR": "192.0.2.1", "PGSERVICE": "unrelated", "PGOPTIONS": "unrelated",
                    "PGDATABASE": "other", "DATACRAFT_API_TOKEN": "unused", "PATH": "tools"}
        for target in ("LOCAL", "PROD"):
            prefix = "DATACRAFT_PG_" + target + "_"
            self.env[prefix + "USER"] = target.lower()
            self.env[prefix + "PASSFILE"] = str(self.file)
        self.env["DATACRAFT_PG_PROD_HOST"] = "db.example.org"
        self.env["DATACRAFT_PG_PROD_SSLROOTCERT"] = str(self.file)

    def test_example_matches_both_standard_services_but_cannot_connect_as_is(self):
        services = configparser.ConfigParser()
        services.read(DIRECTORY / "pg_service.conf.example", encoding="utf-8")
        lines = (DIRECTORY / ".env.example").read_text(encoding="utf-8").splitlines()
        env = dict(line.split("=", 1) for line in lines if line and not line.startswith("#"))
        for target, service in (("local", "datacraft-local"), ("prod", "datacraft-cloud")):
            prefix = "DATACRAFT_PG_" + target.upper() + "_"
            for key in ("host", "port", "dbname", "sslmode"):
                self.assertEqual(services[service][key], env[prefix + key.upper()])
            self.assertEqual("", env[prefix + "USER"])
            self.assertEqual("", env[prefix + "PASSFILE"])
            with self.assertRaises(ValueError):
                snapshot.connection(target, env)

    def test_only_the_selected_target_reaches_the_client(self):
        self.env["DATACRAFT_PG_LOCAL_PORT"] = "5433"
        for target in ("local", "prod"):
            result = snapshot.connection(target, self.env)
            self.assertEqual("datacraft", result["PGDATABASE"])
            self.assertEqual(target, result["PGUSER"])
            self.assertEqual("tools", result["PATH"])
            self.assertEqual(str(self.file), result["PGPASSFILE"])
            for key in ("PGHOSTADDR", "PGSERVICE", "PGOPTIONS", "DATACRAFT_API_TOKEN"):
                self.assertNotIn(key, result)
            self.assertFalse(any(key.startswith("DATACRAFT_PG_") for key in result))
            if target == "prod":
                self.assertEqual("verify-full", result["PGSSLMODE"])
                self.assertEqual("disable", result["PGGSSENCMODE"])
                self.assertEqual("db.example.org", result["PGHOST"])
                self.assertEqual(str(self.file), result["PGSSLROOTCERT"])
                self.assertEqual("5432", result["PGPORT"])
            else:
                self.assertNotIn("PGSSLROOTCERT", result)
                self.assertEqual("127.0.0.1", result["PGHOST"])
                self.assertEqual("5433", result["PGPORT"])

    def test_invalid_endpoints_and_missing_prod_configuration_fail_closed(self):
        for field, value in (("HOST", "localhost"), ("HOST", "127.0.0.1"), ("HOST", "postgres.example.invalid"),
                             ("HOST", "one.example.com,two.example.com"), ("HOST", ""), ("USER", ""),
                             ("DBNAME", "airflow"), ("PORT", "65536"), ("PORT", "0"), ("PORT", "1,2"),
                             ("SSLMODE", "require"), ("SSLROOTCERT", ""), ("PASSFILE", "relative")):
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                snapshot.connection("prod", self.env | {"DATACRAFT_PG_PROD_" + field: value})
        with self.assertRaises(ValueError):
            snapshot.connection("local", self.env | {"DATACRAFT_PG_LOCAL_HOST": "db.example.org"})
        with self.assertRaises(ValueError):
            snapshot.connection("other", self.env)

    def test_record_has_a_fixed_script_and_validates_source_before_spawning(self):
        with patch.object(snapshot.subprocess, "run") as run:
            run.return_value.returncode = 8
            with patch.dict(snapshot.os.environ, self.env, clear=True):
                self.assertEqual(8, snapshot.main(["local", "record", "--source", "engine-a"]))
                command = run.call_args.args[0]
                self.assertIn("-w", command)
                self.assertIn("-X", command)
                self.assertEqual(str(DIRECTORY / "record.sql"), command[-1])
                self.assertIn("source=engine-a", command)
                self.assertNotIn(str(self.file), command)
                with self.assertRaises(SystemExit), patch("sys.stderr"):
                    snapshot.main(["prod", "record", "--source", "/unsafe"])
                run.assert_called_once()


if __name__ == "__main__":
    unittest.main()
