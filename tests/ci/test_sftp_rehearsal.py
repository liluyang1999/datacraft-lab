"""Prove the real SFTP rehearsal cannot count an unrelated failure as a trust check."""

import importlib.util
from pathlib import Path
import tempfile
import threading
from types import SimpleNamespace
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "smoke/airflow_runtime_smoke.py"
spec = importlib.util.spec_from_file_location("runtime_smoke", SCRIPT)
assert spec is not None and spec.loader is not None
runtime = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runtime)


class SftpRehearsalTests(unittest.TestCase):
    def test_refusal_must_stop_before_authentication_and_leave_no_data(self):
        for handshake, authentication, written, state, expected in (
            (True, False, None, "failed", True),
            (False, False, None, "failed", False),
            (True, True, None, "failed", False),
            (True, False, "local_path", "failed", False),
            (True, False, "output", "failed", False),
            (True, False, None, "success", False),
        ):
            with self.subTest(handshake=handshake, auth=authentication, written=written, state=state), \
                    tempfile.TemporaryDirectory() as folder:
                contact, auth = threading.Event(), threading.Event()
                contact.set()
                auth.set()

                def run(*, run_conf):
                    if handshake:
                        contact.set()
                    if authentication:
                        auth.set()
                    if written:
                        path = Path(run_conf[written])
                        path.parent.mkdir(parents=True, exist_ok=True)
                        path.touch()
                    return SimpleNamespace(state=state)

                def probe():
                    runtime.expect_refusal(SimpleNamespace(test=run), Path(folder), contact, auth, mismatch=True)

                if expected:
                    probe()
                else:
                    with self.assertRaises(AssertionError):
                        probe()

    def test_unverified_connection_must_not_contact_the_server_at_all(self):
        with tempfile.TemporaryDirectory() as folder:
            contact, auth = threading.Event(), threading.Event()

            def run(*, run_conf):
                contact.set()
                return SimpleNamespace(state="failed")

            with self.assertRaises(AssertionError):
                runtime.expect_refusal(SimpleNamespace(test=run), Path(folder), contact, auth, mismatch=False)
