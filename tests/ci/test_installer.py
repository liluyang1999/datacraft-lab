"""The Windows installer's sources and helpers: deploy/windows/installer.iss and the scripts that
build it (cicd/desktop/build_installer.py, prepare_inno.py) and walk its lifecycle
(cicd/desktop/verify_install.py). The lifecycle itself runs in CI's build stage and, with a
per-user fixture, on a workstation (docs/desktop/README.md)."""

from contextlib import closing
import importlib.util
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
from types import SimpleNamespace
import sys
import tempfile
import unittest
from unittest.mock import patch

REPOSITORY = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPOSITORY / "cicd" / "release"))


def load(name):
    path = REPOSITORY / "cicd" / "desktop" / f"{name}.py"
    spec = importlib.util.spec_from_file_location(name, path)
    assert spec is not None and spec.loader is not None, path
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


builder = load("build_installer")
lifecycle = load("verify_install")
inno = load("prepare_inno")
INSTALLER = (REPOSITORY / "deploy" / "windows" / "installer.iss").read_text(encoding="utf-8")
SINGLE_INSTANCE = (REPOSITORY / "desktop/src/main/java/com/example/datacraft/desktop/app/"
                   "SingleInstance.java").read_text(encoding="utf-8")


class InstallerSourceTests(unittest.TestCase):
    def test_redirected_windows_console_reports_chinese_paths_in_utf8(self):
        # The hosted Windows step reads UTF-8 from a pipe whose default codec is cp1252.
        program = """
import sys
from pathlib import Path
sys.path.insert(0, str(Path('cicd/desktop').resolve()))
import verify_install as lifecycle
def fail(*args, **kwargs):
    raise lifecycle.Failed('自选测试目录')
lifecycle.verify = fail
sys.exit(lifecycle.main([]))
"""
        result = subprocess.run([sys.executable, "-B", "-c", program], cwd=REPOSITORY,
                                env=dict(os.environ, PYTHONIOENCODING="cp1252"), capture_output=True,
                                timeout=60)
        self.assertEqual(1, result.returncode)
        self.assertEqual("", result.stderr.decode("utf-8", errors="replace"))
        self.assertEqual("::error::自选测试目录", result.stdout.decode("utf-8").strip())

    def test_unsupported_java_classpath_directories_are_rejected_before_install(self):
        self.assertIn("Pos(';', Directory)", INSTALLER)
        self.assertIn("Ord(Directory[Index])", INSTALLER)
        self.assertIn("启动路径", INSTALLER)

    def test_no_application_log_still_reports_the_runtime_load_failure_without_private_output(self):
        result = subprocess.CompletedProcess([], 2, stderr=b"Error: could not find java.dll\nprivate data")
        with tempfile.TemporaryDirectory() as temp, patch.object(lifecycle.subprocess, "run", return_value=result):
            with self.assertRaisesRegex(lifecycle.Failed, "java.dll") as error:
                lifecycle.smoke(lifecycle.Layout(), Path("app.exe"), Path(temp))
            self.assertNotIn("private data", str(error.exception))

    def test_a_restarted_launcher_must_be_our_direct_child_at_the_installed_path(self):
        launcher = Path("installed/DatacraftLab.exe")
        for pid, parent, image, expected in (
            (100, 99, launcher, True),
            (101, 100, launcher, True),
            (102, 99, launcher, False),
            (103, 100, Path("other/DatacraftLab.exe"), False),
            (100, 99, None, False),
        ):
            with self.subTest(pid=pid, parent=parent, image=image):
                self.assertEqual(expected, lifecycle.owns_window(100, launcher, pid, parent, image))

    def test_refusal_must_have_the_expected_reason(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(lifecycle, "run_setup", return_value=1):
            work = Path(temp)
            log = work / "test.log"
            log.write_text("download error", encoding="utf-8")
            with self.assertRaises(lifecycle.Failed):
                lifecycle.refused(None, work, "test", reason="不会降级")
            log.write_text("不会降级" + "x" * 6000, encoding="utf-8-sig")
            self.assertEqual(1, lifecycle.refused(None, work, "test", reason="不会降级"))

    def test_running_uninstall_requires_its_own_nonzero_exit_and_message(self):
        with tempfile.TemporaryDirectory() as temp:
            work = Path(temp)
            for code, message in ((0, "数艺工坊正在运行"), (1, "文件损坏"), (1, "数艺工坊正在运行")):
                def run(args, **kwargs):
                    self.assertEqual(str(work / "unins000.exe"), args[0])
                    log = next(arg[5:] for arg in args if arg.startswith("/LOG="))
                    Path(log).write_text(message, encoding="utf-8")
                    return subprocess.CompletedProcess(args, code)

                with patch.object(lifecycle.subprocess, "run", side_effect=run):
                    if code and message == "数艺工坊正在运行":
                        self.assertEqual(1, lifecycle.refuse_running_uninstall(work, work))
                    else:
                        with self.assertRaises(lifecycle.Failed):
                            lifecycle.refuse_running_uninstall(work, work)

    def test_upgrade_requires_a_distinct_older_build_and_hosted_windows(self):
        env = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "Windows"}
        with self.assertRaises(lifecycle.Failed):
            lifecycle.require_upgrade({}, "2.3.9", "2.3.10")
        for version in ("2.3.10", "2.4.0"):
            with self.assertRaises(lifecycle.Failed):
                lifecycle.require_upgrade(env, version, "2.3.10")
        lifecycle.require_upgrade(env, "2.3.9", "2.3.10")

    def test_migration_is_exclusive_and_never_uses_a_local_fixture(self):
        with self.assertRaisesRegex(lifecycle.Failed, "not both"):
            lifecycle.verify("Setup.exe", previous_root="older", retired_root="retired")
        for mode in ("previous_root", "retired_root"):
            with self.subTest(mode=mode), self.assertRaisesRegex(lifecycle.Failed, "fixture"):
                lifecycle.verify("Setup.exe", fixture="demo", **{mode: "baseline"})

    def test_migration_refuses_overlap_and_reopens_the_same_profile_after_removal(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            program = folder / "DatacraftLab.exe"
            program.write_bytes(b"launcher")
            (folder / "app").mkdir()
            (folder / "app/DatacraftLab.cfg").write_bytes(b"config")
            (folder / "app/datacraft-desktop-2.3.9.jar").write_bytes(b"app")
            database = folder / "datacraft.db"
            database.touch()
            events = []

            def step(package, *args, **kwargs):
                events.append(package)
                return 1

            layout = SimpleNamespace(default_dir=folder)
            with (patch.object(lifecycle, "check_installed", return_value=program),
                  patch.object(lifecycle, "smoke"),
                  patch.object(lifecycle, "install", side_effect=step),
                  patch.object(lifecycle, "refused", side_effect=step) as refusal,
                  patch.object(lifecycle, "capture_retired", side_effect=lambda *_: events.append("backup")),
                  patch.object(lifecycle, "restore_retired", side_effect=lambda *_: events.append("restore")),
                  patch.object(lifecycle, "uninstall", side_effect=lambda *_: events.append("remove"))):
                proof = lifecycle.check_upgrade(layout, "retired", "2.3.9", "candidate",
                                                "0.3.8", folder, folder, reinstall_lower=True)
                self.assertEqual(["candidate", "retired", "candidate", "backup", "remove",
                                  "candidate", "restore", "remove"],
                                 events)
                self.assertIn("不会降级", refusal.call_args.kwargs["reason"])
                self.assertEqual("0.3.8", proof["reinstalled_version"])
                self.assertTrue(proof["profile_preserved"])
                self.assertTrue(proof["retired_settings_and_activity_restored"])
            with self.assertRaises(lifecycle.Failed):
                lifecycle.check_profile(database, "replaced")
            with self.assertRaises(sqlite3.Error):
                lifecycle.check_profile(folder / "absent.db", "absent")

    def test_retired_archive_requires_the_actual_settings_connection_and_activity_without_secrets(self):
        with tempfile.TemporaryDirectory() as temp:
            home = Path(temp)
            database = home / "datacraft.db"
            with self.assertRaises(sqlite3.Error):
                lifecycle.retired_state(home)
            self.assertFalse(database.exists())
            with closing(sqlite3.connect(database)) as db:
                db.executescript("""
                    CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT);
                    INSERT INTO settings VALUES ('ui.theme', 'DARK'), ('ui.lastView', 'settings'),
                                                ('connection.activeProfile', '9');
                    CREATE TABLE profiles (id, name, engine_url, airflow_url, airflow_user,
                                           engine_token, airflow_password, remember_secrets, created_at, updated_at);
                    INSERT INTO profiles VALUES (9, '本机部署', 'http://127.0.0.1:8088',
                                                 'http://127.0.0.1:8080', 'admin', NULL, NULL, 1, 42, 42);
                    CREATE TABLE activity (id, at, level, source, text, detail);
                    INSERT INTO activity VALUES (7, 43, 'INFO', 'APP', '已保存连接 本机部署', '');
                """)
            original = database.read_bytes()
            expected = lifecycle.retired_state(home)
            for mutation in ("DELETE FROM activity", "UPDATE activity SET at=72",
                             "UPDATE activity SET source='ENGINE'", "UPDATE profiles SET id=2",
                             "UPDATE profiles SET engine_token=zeroblob(1)",
                             "UPDATE profiles SET airflow_password=zeroblob(1)",
                             "UPDATE profiles SET name='different'", "UPDATE settings SET value='LIGHT'"):
                with self.subTest(mutation=mutation):
                    database.write_bytes(original)
                    with closing(sqlite3.connect(database)) as db, db:
                        db.execute(mutation)
                    with self.assertRaises(lifecycle.Failed):
                        lifecycle.retired_state(home, expected)

    def test_retired_copy_checks_every_file_and_refuses_existing_destinations(self):
        with tempfile.TemporaryDirectory() as temp:
            home = Path(temp) / "new"
            backup = Path(temp) / "backup"
            (home / "logs").mkdir(parents=True)
            (home / "datacraft.db").write_bytes(b"db")
            (home / "logs/entry").write_bytes(b"log")
            content = lifecycle.home_manifest(home)
            lifecycle.copy_home(home, backup, content)
            self.assertEqual(content, lifecycle.home_manifest(backup))
            with self.assertRaises(FileExistsError):
                lifecycle.copy_home(home, backup, content)
            (backup / "logs/entry").write_bytes(b"bad")
            with self.assertRaises(lifecycle.Failed):
                lifecycle.copy_home(backup, Path(temp) / "restored", content)
            self.assertFalse((Path(temp) / "restored").exists())

    def test_a_changed_installer_cannot_be_used_in_the_upgrade(self):
        with tempfile.TemporaryDirectory() as temp:
            setup = Path(temp) / "Setup.exe"
            setup.write_bytes(b"original")
            digest = builder.sha256(setup)
            setup.with_suffix(".exe.sha256").write_text(f"{digest}  Setup.exe\n", encoding="ascii")
            self.assertEqual(digest, lifecycle.checked_digest(setup))
            setup.write_bytes(b"changed")
            with self.assertRaises(lifecycle.Failed):
                lifecycle.checked_digest(setup)

    def test_a_stale_first_frame_does_not_validate_a_second_launch(self):
        with tempfile.TemporaryDirectory() as temp:
            home = Path(temp)
            layout = lifecycle.Layout()
            (home / "logs").mkdir()
            (home / "logs/desktop-0.log").write_text(
                f"first frame\nWindows shell identity: {layout.identity}\n", encoding="utf-8")
            success = subprocess.CompletedProcess([], 0)
            with patch.object(lifecycle.subprocess, "run", return_value=success):
                with self.assertRaises(lifecycle.Failed):
                    lifecycle.smoke(layout, home / "test.exe", home)

    def test_the_installer_takes_its_version_and_payload_from_the_build_only(self):
        for name in ("AppVersion", "AppImage", "SetupIcon", "OutDir", "ChineseMessages"):
            with self.subTest(define=name):
                self.assertIn(f"#ifndef {name}\n  #error {name} is required", INSTALLER)
        self.assertNotRegex(INSTALLER, r"#define AppVersion\b")

    def test_one_machine_identity_with_a_chinese_wizard_and_the_product_name(self):
        self.assertIn('#define Product "数艺工坊"', INSTALLER)
        self.assertIn('#define Identity "com.datacraft.lab"', INSTALLER)
        self.assertIn("PrivilegesRequired=admin", INSTALLER)
        self.assertIn("DefaultDirName={autopf}\\{#Folder}", INSTALLER)
        self.assertIn('MessagesFile: "{#ChineseMessages}"', INSTALLER)
        self.assertIn("UninstallDisplayName={#Product}", INSTALLER)
        self.assertIn("ArchitecturesInstallIn64BitMode=x64os", INSTALLER)

    def test_the_running_app_holds_the_mutex_the_installer_waits_for(self):
        mutex = re.search(r'MUTEX = "([^"]+)"', SINGLE_INSTANCE)
        self.assertIsNotNone(mutex)
        assert mutex is not None
        self.assertIn(f"AppMutex={mutex.group(1)}", INSTALLER)
        self.assertEqual(mutex.group(1), lifecycle.MUTEX)

    def test_a_downgrade_and_a_foreign_folder_are_refused_and_repairs_replace_the_program(self):
        self.assertIn("(Theirs > Mine)", INSTALLER)
        self.assertIn("不会降级", INSTALLER)
        self.assertIn("function FolderProblem(Directory: String): String;", INSTALLER)
        self.assertIn("Result := FolderProblem(ExpandConstant('{app}'));", INSTALLER)
        self.assertNotIn("[InstallDelete]", INSTALLER)
        self.assertIn("UnsafeDirectory(Directory) or ContainsReparsePoint(Directory)", INSTALLER)
        self.assertIn("not SamePath(Existing, Directory)", INSTALLER)
        # Nothing outside {app} and the shortcuts: the data folder in the profile is never named.
        self.assertNotIn(".datacraft\"", INSTALLER)
        self.assertNotRegex(INSTALLER, r"(?mi)^Type: .*\{(?:userprofile|localappdata|appdata)\}")

    def test_the_fixture_installs_per_user_under_its_own_identity(self):
        fixture = INSTALLER[INSTALLER.index("#ifdef Fixture\nPrivilegesRequired"):]
        self.assertIn("PrivilegesRequired=lowest", fixture)
        layout = lifecycle.Layout("abc")
        self.assertEqual("com.datacraft.lab.fixture.abc", layout.identity)
        self.assertFalse(layout.machine)
        self.assertTrue(layout.key.endswith("\\com.datacraft.lab.fixture.abc_is1"))
        self.assertTrue(lifecycle.Layout().machine)
        with self.assertRaises(lifecycle.Failed):
            lifecycle.Layout("../outside")

    def test_shell_identity_is_shared_by_process_and_shortcuts(self):
        self.assertIn('AppUserModelID: "{#Identity}"', INSTALLER)
        self.assertIn('IconFilename: "{app}\\{#ProgramFile}"', INSTALLER)
        self.assertIn('SetCurrentProcessExplicitAppUserModelID', SINGLE_INSTANCE)
        self.assertIn('return MUTEX + ".fixture." + value;', SINGLE_INSTANCE)


    @unittest.skipUnless(sys.platform == "win32", "native Windows shell link")
    def test_native_probe_reads_a_real_unicode_shortcut(self):
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory).resolve()
            program = Path(sys.executable).resolve()
            plain = work / "ascii.lnk"
            localized = work / "数艺工坊 验收.lnk"
            script = r"""
$ErrorActionPreference = 'Stop'
$shell = New-Object -ComObject WScript.Shell
$link = $shell.CreateShortcut($env:SETUP_TEST_LINK)
$link.TargetPath = $env:SETUP_TEST_PROGRAM
$link.WorkingDirectory = $env:SETUP_TEST_WORK
$link.IconLocation = $env:SETUP_TEST_PROGRAM + ',2'
$link.Arguments = '--synthetic'
$link.Save()
"""
            env = dict(os.environ, SETUP_TEST_LINK=str(plain), SETUP_TEST_PROGRAM=str(program),
                       SETUP_TEST_WORK=str(work))
            subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                           env=env, capture_output=True, check=True, timeout=30)
            plain.rename(localized)
            metadata = lifecycle.read_shortcut(localized)
            self.assertTrue(lifecycle.same_path(metadata["target"], program), metadata)
            self.assertTrue(lifecycle.same_path(metadata["work"], work), metadata)
            self.assertTrue(lifecycle.same_path(metadata["icon"], program), metadata)
            self.assertEqual(2, metadata["icon_index"])
            self.assertEqual("--synthetic", metadata["arguments"])
            self.assertIsNone(metadata["identity"])


@unittest.skipUnless(sys.platform == "win32", "runs build.bat")
class BuildEntryPointTests(unittest.TestCase):
    def test_a_python_that_does_not_run_gives_way_to_the_launcher(self):
        system = Path(os.environ["SYSTEMROOT"]) / "System32"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            shutil.copy(REPOSITORY / "build.bat", root)
            tools = root / "tools"
            tools.mkdir()
            # Found on PATH but no Python, like the alias of the Microsoft Store.
            shutil.copy(system / "where.exe", tools / "python.exe")
            (tools / "py.cmd").write_text('@echo launcher %*>"%~dp0called"\n@exit /b 7\n')
            result = subprocess.run([str(system / "cmd.exe"), "/d", "/c", str(root / "build.bat"), "--help"],
                                    env=dict(os.environ, CI="true", PATH=f"{tools}{os.pathsep}{system}"),
                                    stdin=subprocess.DEVNULL, capture_output=True, timeout=60)
            called = tools / "called"
            self.assertTrue(called.exists(), result)
            self.assertRegex(called.read_text(), r'^launcher -3 -B "?.*release\.py"? build --help')
            self.assertEqual(7, result.returncode, result)


class BuilderTests(unittest.TestCase):
    def test_the_image_version_is_the_jar_its_launcher_starts(self):
        with tempfile.TemporaryDirectory() as directory:
            image = Path(directory) / "DatacraftLab"
            (image / "app").mkdir(parents=True)
            with self.assertRaises(builder.Missing):
                builder.image_version(image)
            (image / "DatacraftLab.exe").write_bytes(b"MZ")
            cfg = image / "app" / "DatacraftLab.cfg"
            cfg.write_text("[Application]\napp.classpath=$APPDIR\\datacraft-desktop-2.3.4.jar\n",
                           encoding="utf-8")
            self.assertEqual("2.3.4", builder.image_version(image))
            cfg.write_text("[Application]\napp.classpath=$APPDIR\\other.jar\n", encoding="utf-8")
            with self.assertRaises(builder.Failed):
                builder.image_version(image)

    def test_the_image_cannot_load_leftover_jars_by_wildcard_or_multiple_versions(self):
        with tempfile.TemporaryDirectory() as directory:
            image = Path(directory)
            (image / "app").mkdir()
            (image / "DatacraftLab.exe").write_bytes(b"MZ")
            cfg = image / "app" / "DatacraftLab.cfg"
            for extra in (r"$APPDIR\*", r"$APPDIR\datacraft-desktop-2.3.3.jar"):
                with self.subTest(extra=extra):
                    cfg.write_text(
                        "[Application]\napp.classpath=$APPDIR/datacraft-desktop-2.3.4.jar\n"
                        f"app.classpath={extra}\n", encoding="utf-8",
                    )
                    with self.assertRaises(builder.Failed):
                        builder.image_version(image)

    def test_publishing_replaces_the_installer_whole(self):
        with tempfile.TemporaryDirectory() as directory:
            source, destination = Path(directory) / "new.exe", Path(directory) / "dist" / "Setup.exe"
            destination.parent.mkdir()
            destination.write_bytes(b"old")
            source.write_bytes(b"new")
            builder.publish(source, destination)
            self.assertEqual(b"new", destination.read_bytes())
            self.assertEqual(["Setup.exe"], sorted(path.name for path in destination.parent.iterdir()))

    def test_the_pinned_inputs_are_full_sha256_digests(self):
        for digest in (builder.CHINESE_MESSAGES_SHA256, inno.SHA256):
            self.assertRegex(digest, r"^[0-9a-f]{64}$")
        self.assertIn(inno.VERSION.replace(".", "_"), inno.URL)
        self.assertRegex(builder.CHINESE_MESSAGES_URL, r"/issrc/[0-9a-f]{40}/")


if __name__ == "__main__":
    unittest.main()
