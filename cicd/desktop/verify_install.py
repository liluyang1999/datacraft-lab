"""Walks 数艺工坊's Windows installer through its whole lifecycle and checks every step.

Machine mode (the default; CI's elevated Windows runner) uses dist/Setup.exe from build.bat.
Fixture mode (--fixture NAME) uses the per-user installer that build_installer.py --fixture NAME
builds, with its own identity, folder and uninstall key, so a workstation can run the same journey
without administrator rights and without touching a real installation.

1.  Nothing of the product is installed: no uninstall key, no default folder.
2.  A silent install into the default folder exits 0 and leaves the launcher, the app jar, the
    runtime, one Start menu shortcut and one uninstall key whose name, publisher, version (the
    single version source) and location are right.
3.  The installed app starts (--smoke) with a temporary data folder and reaches its first frame.
4.  While the installed app runs, both Setup and Uninstall refuse. The program stays as it was.
5.  Setup refuses relocation; running it again repairs a missing launcher in place.
6.  A malformed DisplayVersion and a simulated higher version are refused separately.
7.  The uninstaller removes the folder, the shortcut and the key, and leaves the data folder the app
    used (settings and caches in the profile survive an uninstall).
8.  A silent install into a chosen folder (/DIR) registers that folder, and 9. uninstalls cleanly.
10. On clean hosted Windows only, exercise two real packages in numeric order, refuse a
    downgrade, verify and uninstall. With --retired-root, the higher build is a historical
    rehearsal: the current package must then reinstall and reopen its retained profile.
11. Also restore a separate, closed home created by the retired UI into an empty folder,
    reopen it with the current build and check the actual preference, connection and activity.

Every data folder is a new temporary directory, never the user's ~/.datacraft. A JSON report of the
steps is written to desktop/target/installer/lifecycle.json (or --report). Standard library only.

Usage: python -B cicd/desktop/verify_install.py [--installer SETUP] [--fixture NAME] [--report FILE]
Exit status: 0 when every step passed, 1 on the first failed step.
"""

import argparse
from contextlib import closing
import ctypes
import io
import json
import os
import re
from pathlib import Path
import shutil
import sqlite3
import stat
import subprocess
import sys
import tempfile
import time
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "release"))
import version as version_source  # noqa: E402  (the single version source, cicd/release)
sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_installer as builder  # noqa: E402

PRODUCT = "数艺工坊"
PROGRAM = "DatacraftLab.exe"
SHORTCUT_READER = "cicd/desktop/SetupShellLink.cs"
PROFILE_PROBE = "cicd/desktop/verify_profile.ps1"
MUTEX = "com.datacraft.lab"
QUIET = ["/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/SP-"]
SETUP_TIMEOUT = 600
REMOVAL_TIMEOUT = 180
SMOKE_TIMEOUT = 180
SYNCHRONIZE = 0x00100000
UNINSTALL_ROOT = r"Software\Microsoft\Windows\CurrentVersion\Uninstall"


class Failed(Exception):
    """A lifecycle step did not hold; the message names it."""


class Layout:
    """Where one installer variant puts things."""

    def __init__(self, fixture=None):
        if fixture is not None and not re.fullmatch(r"[a-z0-9]{1,24}", fixture):
            raise Failed("a fixture name is 1 to 24 lowercase letters and digits")
        self.fixture = fixture
        if fixture:
            self.identity = f"com.datacraft.lab.fixture.{fixture}"
            self.machine = False
            self.default_dir = (Path(os.environ.get("LOCALAPPDATA", "")) / "Temp"
                                / f"datacraft-install-{fixture}" / "DatacraftLab")
            programs = Path(os.environ.get("APPDATA", "")) / "Microsoft/Windows/Start Menu/Programs"
            self.shortcut = programs / f"{PRODUCT} {fixture}.lnk"
        else:
            self.identity = "com.datacraft.lab"
            self.machine = True
            self.default_dir = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "DatacraftLab"
            programs = (Path(os.environ.get("ProgramData", r"C:\ProgramData"))
                        / "Microsoft/Windows/Start Menu/Programs")
            self.shortcut = programs / f"{PRODUCT}.lnk"
        self.key = f"{UNINSTALL_ROOT}\\{self.identity}_is1"


def registry(layout, *, same_hive=True, native_view=True):
    """The uninstall key's values, or None when the key does not exist."""
    assert sys.platform == "win32"
    import winreg

    hive = winreg.HKEY_LOCAL_MACHINE if layout.machine == same_hive else winreg.HKEY_CURRENT_USER
    view = winreg.KEY_WOW64_64KEY if native_view else winreg.KEY_WOW64_32KEY
    try:
        with winreg.OpenKey(hive, layout.key, 0,
                            winreg.KEY_READ | view) as key:
            values = {}
            index = 0
            while True:
                try:
                    name, value, _kind = winreg.EnumValue(key, index)
                except OSError:
                    return values
                values[name] = value
                index += 1
    except FileNotFoundError:
        return None


def set_registered_version(layout, value):
    assert sys.platform == "win32"
    import winreg

    hive = winreg.HKEY_LOCAL_MACHINE if layout.machine else winreg.HKEY_CURRENT_USER
    with winreg.OpenKey(hive, layout.key, 0,
                        winreg.KEY_SET_VALUE | winreg.KEY_WOW64_64KEY) as key:
        winreg.SetValueEx(key, "DisplayVersion", 0, winreg.REG_SZ, value)


def same_path(left, right):
    return os.path.normcase(os.path.normpath(str(left))) == os.path.normcase(os.path.normpath(str(right)))


def run_setup(setup, log, extra=()):
    completed = subprocess.run([str(setup), *QUIET, f"/LOG={log}", *extra],
                               capture_output=True, timeout=SETUP_TIMEOUT)
    return completed.returncode


def setup_log(log):
    try:
        raw = Path(log).read_bytes()
        return raw.decode("utf-16" if raw.startswith(b"\xff\xfe") else "utf-8-sig", errors="replace")
    except OSError:
        return "(no setup log)"


def install(setup, work, step, extra=()):
    log = work / f"{step}.log"
    code = run_setup(setup, log, extra)
    if code != 0:
        raise Failed(f"{step}: Setup exited {code}\n{setup_log(log)[-4000:]}")


def refused(setup, work, step, extra=(), *, reason):
    log = work / f"{step}.log"
    code = run_setup(setup, log, extra)
    text = setup_log(log)
    if code == 0 or reason not in text:
        raise Failed(f"{step}: expected refusal {reason!r}, got exit {code}\n{text[-2000:]}")
    return code


def read_shortcut(shortcut):
    """Read the actual .lnk via Unicode IShellLinkW, not WScript's ANSI path conversion."""
    if sys.platform != "win32":
        raise Failed("Windows shortcut inspection requires Windows")
    script = r"""
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
Add-Type -Path $env:DATACRAFT_TEST_SHORTCUT_READER
$link = $env:DATACRAFT_TEST_SHORTCUT
$metadata = [Datacraft.SetupProbe.ShellLink]::Read($link)
# Inno's AppUserModelID is exposed by the Shell item, not always by the raw link property store.
$folder = (New-Object -ComObject Shell.Application).NameSpace((Split-Path -Parent $link))
$item = $folder.ParseName((Split-Path -Leaf $link))
$identity = $item.ExtendedProperty('System.AppUserModel.ID')
$metadata["identity"] = if ([string]::IsNullOrWhiteSpace($identity)) { $null } else { $identity }
$metadata | ConvertTo-Json -Compress
"""
    env = dict(os.environ, DATACRAFT_TEST_SHORTCUT=str(shortcut),
               DATACRAFT_TEST_SHORTCUT_READER=str(Path(__file__).resolve().parents[2] / SHORTCUT_READER))
    result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                            env=env, capture_output=True, text=True, encoding="utf-8",
                            errors="replace", timeout=30)
    if result.returncode != 0:
        raise Failed(f"Windows could not inspect the shortcut: {result.stderr}")
    try:
        return json.loads(result.stdout)
    except json.JSONDecodeError as problem:
        raise Failed(f"Windows did not return shortcut metadata: {result.stdout!r}") from problem


def check_shortcut(layout, program, shortcut=None):
    """Verify target, working directory, embedded icon, arguments and shell identity."""
    if sys.platform != "win32":
        raise Failed("Windows shortcut inspection requires Windows")
    link = read_shortcut(shortcut or layout.shortcut)
    if (not same_path(link.get("target", ""), program)
            or not same_path(link.get("work", ""), program.parent)
            or not same_path(link.get("icon", ""), program) or link.get("icon_index") != 0
            or link.get("identity") != layout.identity
            or link.get("arguments", "") != ""):
        raise Failed(f"Unexpected shortcut metadata: {link}")
    # ExtractIconEx checks that the installed PE supplies a shell icon group.
    if ctypes.windll.shell32.ExtractIconExW(str(program), -1, None, None, 0) == 0:
        raise Failed(f"No embedded shell icon: {program}")


def check_scope(layout):
    # HKCU\Software is shared between the two WOW64 views for this path, unlike HKLM.
    if registry(layout, same_hive=False) is not None:
        raise Failed(f"uninstall key escaped its intended hive: {layout.key}")
    if layout.machine and registry(layout, native_view=False) is not None:
        raise Failed(f"machine uninstall key escaped its intended 64-bit view: {layout.key}")


def check_installed(layout, directory, version):
    check_scope(layout)
    values = registry(layout)
    if values is None:
        raise Failed(f"no uninstall key {layout.key}")
    expected = {"DisplayName": PRODUCT, "DisplayVersion": version, "Publisher": PRODUCT}
    for name, value in expected.items():
        if values.get(name) != value:
            raise Failed(f"uninstall key {name} is {values.get(name)!r}, expected {value!r}")
    if not same_path(values.get("InstallLocation", ""), directory):
        raise Failed(f"InstallLocation is {values.get('InstallLocation')!r}, expected {directory}")
    program = directory / PROGRAM
    icon = values.get("DisplayIcon", "").removesuffix(",0").strip('"')
    if not same_path(icon, program):
        raise Failed("uninstall DisplayIcon does not reference the installed launcher")
    if builder.image_version(directory) != version:
        raise Failed("installed launcher points to the wrong version")
    jar = directory / "app" / f"datacraft-desktop-{version}.jar"
    runtime = directory / "runtime"
    for path in (program, jar, runtime, directory / "unins000.exe"):
        if not path.exists():
            raise Failed(f"the installation lacks {path}")
    if not layout.shortcut.is_file():
        raise Failed(f"no Start menu shortcut {layout.shortcut}")
    check_shortcut(layout, program)
    return program


def check_removed(layout, directory, step):
    deadline = time.monotonic() + REMOVAL_TIMEOUT
    # The uninstaller hands over to a copy of itself in TEMP and returns at once: wait for it.
    while time.monotonic() < deadline:
        if registry(layout) is None and not directory.exists() and not layout.shortcut.exists():
            check_scope(layout)
            return
        time.sleep(1)
    raise Failed(f"{step}: after {REMOVAL_TIMEOUT} s the key exists={registry(layout) is not None}, "
                 f"folder exists={directory.exists()}, shortcut exists={layout.shortcut.exists()}")


def uninstall(layout, directory, step):
    uninstaller = directory / "unins000.exe"
    completed = subprocess.run([str(uninstaller), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"],
                               capture_output=True, timeout=SETUP_TIMEOUT)
    if completed.returncode != 0:
        raise Failed(f"{step}: the uninstaller exited {completed.returncode}")
    check_removed(layout, directory, step)


def app_environment(home):
    environment = dict(os.environ)
    environment["DATACRAFT_DESKTOP_HOME"] = str(home)
    return environment


def smoke(layout, program, home):
    log = home / "logs" / "desktop-0.log"
    offset = log.stat().st_size if log.is_file() else 0
    completed = subprocess.run([str(program), "--smoke"], env=app_environment(home),
                               capture_output=True, timeout=SMOKE_TIMEOUT)
    text = log.read_bytes()[offset:].decode("utf-8", errors="replace") if log.is_file() else ""
    if completed.returncode != 0 or "first frame" not in text or f"Windows shell identity: {layout.identity}" not in text:
        # Only report known diagnostic categories. JVM output may contain paths or environment data.
        reason = "no fresh first frame or shell identity"
        if b"could not find java.dll" in (completed.stderr or b""):
            reason = "launcher could not find java.dll"
        elif b"ClassNotFoundException" in (completed.stderr or b""):
            reason = "launcher could not load the application class"
        raise Failed(f"the installed app did not start cleanly (exit {completed.returncode}): {reason}")


def mutex_held(identity):
    assert sys.platform == "win32"
    from ctypes import wintypes

    open_mutex = ctypes.windll.kernel32.OpenMutexW
    open_mutex.argtypes = (wintypes.DWORD, wintypes.BOOL, wintypes.LPCWSTR)
    open_mutex.restype = wintypes.HANDLE
    handle = open_mutex(SYNCHRONIZE, False, identity)
    if handle:
        close = ctypes.windll.kernel32.CloseHandle
        close.argtypes = (wintypes.HANDLE,)
        close(handle)
        return True
    return False


def refuse_running_uninstall(directory, work):
    log = work / "4-running-uninstall.log"
    result = subprocess.run([str(directory / "unins000.exe"), "/VERYSILENT", "/SUPPRESSMSGBOXES",
                             "/NORESTART", f"/LOG={log}"], capture_output=True, timeout=SETUP_TIMEOUT)
    if not result.returncode or "数艺工坊正在运行" not in setup_log(log):
        raise Failed(f"expected running-app refusal from uninstaller, got exit {result.returncode}")
    return result.returncode


def refuses_while_running(layout, setup, program, home, work):
    if mutex_held(layout.identity):
        raise Failed(f"another process already holds {layout.identity}: close 数艺工坊 before this check")
    before = program.stat().st_mtime_ns
    app = subprocess.Popen([str(program)], env=app_environment(home),
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        deadline = time.monotonic() + SMOKE_TIMEOUT
        while not mutex_held(layout.identity):
            if app.poll() is not None:
                raise Failed(f"the installed app exited {app.returncode} before holding {layout.identity}")
            if time.monotonic() > deadline:
                raise Failed(f"the installed app did not take {layout.identity} within {SMOKE_TIMEOUT} s")
            time.sleep(0.5)
        window = check_window_icons(app, program, deadline)
        code = refused(setup, work, "4-running", reason="数艺工坊正在运行")
        uninstall_code = refuse_running_uninstall(program.parent, work)
        if app.poll() is not None or not mutex_held(layout.identity) or program.stat().st_mtime_ns != before:
            raise Failed("running application changed after an installer refusal")
        close_window(app, window)
        return code, uninstall_code
    finally:
        if app.poll() is None:
            app.terminate()
            app.wait(timeout=60)


def owns_window(launcher_pid, program, pid, parent_pid, image):
    # jpackage on Windows may restart the same launcher and wait for its JVM child.
    return bool(image and same_path(program, image) and launcher_pid in (pid, parent_pid))


def window_owner(pid):
    """Read only this HWND owner's identity, never its command line or environment."""
    script = r"""
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$owner = Get-CimInstance Win32_Process -Filter "ProcessId=$env:DATACRAFT_TEST_WINDOW_PID"
$owner | Select-Object ParentProcessId,ExecutablePath | ConvertTo-Json -Compress
"""
    result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                            env=dict(os.environ, DATACRAFT_TEST_WINDOW_PID=str(pid)),
                            capture_output=True, text=True, encoding="utf-8", timeout=20)
    if result.returncode or not result.stdout.strip():
        raise Failed("cannot read the window owner's image and parent")
    owner = json.loads(result.stdout)
    return owner["ParentProcessId"], owner["ExecutablePath"]


def close_window(app, window):
    assert sys.platform == "win32"
    from ctypes import wintypes

    handle, owner = window
    user = ctypes.windll.user32
    pid = wintypes.DWORD()
    user.GetWindowThreadProcessId(handle, ctypes.byref(pid))
    user.PostMessageW.argtypes = (wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM)
    if pid.value != owner or not user.PostMessageW(handle, 0x0010, 0, 0):  # WM_CLOSE
        raise Failed("could not close the verified test window")
    if app.wait(timeout=60) != 0:
        raise Failed("installed application did not exit cleanly")


def check_window_icons(app, program, deadline):
    """Inspect the live JavaFX window on the clean runner without moving focus or pinning it."""
    assert sys.platform == "win32"
    from ctypes import wintypes

    user = ctypes.windll.user32
    find = user.FindWindowW
    find.argtypes = (wintypes.LPCWSTR, wintypes.LPCWSTR)
    find.restype = wintypes.HWND
    send = user.SendMessageTimeoutW
    send.argtypes = (wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM,
                     wintypes.UINT, wintypes.UINT, ctypes.POINTER(ctypes.c_size_t))
    user.IsWindowVisible.argtypes = (wintypes.HWND,)
    user.GetWindowThreadProcessId.argtypes = (wintypes.HWND, ctypes.POINTER(wintypes.DWORD))
    while app.poll() is None and time.monotonic() < deadline:
        window = find(None, PRODUCT)
        pid = wintypes.DWORD()
        if window and user.IsWindowVisible(window):
            user.GetWindowThreadProcessId(window, ctypes.byref(pid))
            icon = ctypes.c_size_t()
            # WM_GETICON for ICON_SMALL and ICON_BIG, bounded if the UI thread stalls.
            if all(send(window, 0x007F, kind, 0, 2, 1000, ctypes.byref(icon)) and icon.value
                   for kind in (0, 1)):
                parent, image = window_owner(pid.value)
                if app.poll() is not None or not owns_window(app.pid, program, pid.value, parent, image):
                    raise Failed("unexpected owner of the product window")
                print("Window and both icons verified on " +
                      ("launcher" if pid.value == app.pid else "launcher child"))
                return window, pid.value
        time.sleep(0.2)
    raise Failed("no visible product window with both icon handles")


def require_upgrade(env, previous, current):
    if (env.get("GITHUB_ACTIONS") != "true" or env.get("RUNNER_ENVIRONMENT") != "github-hosted"
            or env.get("RUNNER_OS") != "Windows"):
        raise Failed("two-package verification requires clean hosted Windows")
    if tuple(map(int, previous.split("."))) >= tuple(map(int, current.split("."))):
        raise Failed("the predecessor must be strictly older than the current package")


def checked_digest(setup):
    digest = builder.sha256(setup)
    if setup.with_suffix(".exe.sha256").read_text(encoding="ascii").strip() != f"{digest}  Setup.exe":
        raise Failed("the installer does not match its checksum")
    return digest


def check_profile(database, token):
    connection = sqlite3.connect(database.as_uri() + "?mode=ro", uri=True)
    try:
        if (connection.execute("PRAGMA quick_check").fetchall() != [("ok",)]
                or connection.execute("SELECT token FROM upgrade_probe").fetchall() != [(token,)]):
            raise Failed("the original test profile was not preserved")
    finally:
        connection.close()


def exercise_settings(program, home, *, create):
    """Drive only the test launcher's window. Do not echo the UI tree or PowerShell output."""
    if mutex_held(MUTEX):
        raise Failed("another desktop app is running before the profile check")
    script = (Path(__file__).resolve().parents[2] / PROFILE_PROBE).read_text(encoding="utf-8")
    app = subprocess.Popen([str(program)], env=app_environment(home),
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        window = check_window_icons(app, program, time.monotonic() + SMOKE_TIMEOUT)
        mode = "create" if create else "restore"
        env = dict(os.environ, DATACRAFT_TEST_MODE=mode, DATACRAFT_TEST_HWND=str(window[0]),
                   DATACRAFT_TEST_PID=str(window[1]))
        result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                                env=env, capture_output=True, timeout=SMOKE_TIMEOUT)
        close_window(app, window)
        if result.returncode or result.stdout.strip() != mode.encode("ascii"):
            raise Failed(f"profile UI {mode} failed at check {result.returncode}")
    finally:
        if app.poll() is None:
            app.terminate()
            app.wait(timeout=60)


def retired_state(home, expected=None):
    """Only read the disposable profile. Never fetch credential bytes or log row contents."""
    uri = (home / "datacraft.db").as_uri() + "?mode=ro"
    with closing(sqlite3.connect(uri, uri=True, timeout=3)) as db:
        db.execute("BEGIN")
        if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
            raise Failed("damaged retired database")
        settings = dict(db.execute("SELECT key, value FROM settings WHERE key IN "
                                   "('ui.theme', 'ui.lastView', 'connection.activeProfile')"))
        profiles = db.execute("SELECT id, name, engine_url, airflow_url, airflow_user, "
                              "engine_token IS NULL, airflow_password IS NULL, remember_secrets, "
                              "created_at, updated_at FROM profiles").fetchall()
        if (len(profiles) != 1 or profiles[0][1:8] != (
                "本机部署", "http://127.0.0.1:8088", "http://127.0.0.1:8080", "admin", 1, 1, 1)):
            raise Failed("expected exactly the credential-free local connection saved by the retired UI")
        if settings != {"connection.activeProfile": str(profiles[0][0]), "ui.theme": "DARK",
                        "ui.lastView": "settings"}:
            raise Failed("missing retired theme, view or active profile")
        entries = db.execute("SELECT id, at FROM activity WHERE level='INFO' AND source='APP' "
                             "AND text='已保存连接 本机部署' AND detail='' ORDER BY id").fetchall()
        state = (profiles[0], entries)
        if len(entries) != 1 or (expected is not None and state != expected):
            raise Failed("retired connection or its save event missing or changed")
        return state


def home_manifest(home):
    """Hash the entire closed profile, including any journal files, without following links."""
    files = {}
    pending = [home]
    while pending:
        path = pending.pop()
        info = path.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise Failed("unexpected link in test profile")
        if stat.S_ISREG(info.st_mode):
            files[path.relative_to(home)] = builder.sha256(path)
        elif stat.S_ISDIR(info.st_mode):
            pending.extend(path.iterdir())
        else:
            raise Failed("unexpected file type in test profile")
    if Path("datacraft.db") not in files:
        raise Failed("no retired database to back up")
    return files


def copy_home(source, destination, expected):
    if home_manifest(source) != expected:
        raise Failed("test profile changed before copying")
    shutil.copytree(source, destination)
    if home_manifest(destination) != expected:
        raise Failed("incomplete test profile copy")


def capture_retired(program, root):
    root.mkdir()
    home = root / "created"
    home.mkdir()
    exercise_settings(program, home, create=True)
    state = retired_state(home)
    manifest = home_manifest(home)
    copy_home(home, root / "backup", manifest)
    return state, manifest


def restore_retired(program, root, archive):
    state, manifest = archive
    if home_manifest(root / "created") != manifest:
        raise Failed("uninstall changed the original retired profile")
    restored = root / "restored"
    copy_home(root / "backup", restored, manifest)
    exercise_settings(program, restored, create=False)
    retired_state(restored, state)


def check_upgrade(layout, setup, version, previous, old, work, home, *, reinstall_lower=False):
    directory = layout.default_dir
    install(previous, work, "10-predecessor")
    smoke(layout, check_installed(layout, directory, old), home)
    database = home / "datacraft.db"
    if not database.is_file():
        raise Failed("no predecessor profile")
    # Synthetic data in a test-only profile. A fresh empty replacement must not pass.
    token = uuid.uuid4().hex
    connection = sqlite3.connect(database)
    try:
        with connection:
            connection.execute("CREATE TABLE upgrade_probe (token TEXT PRIMARY KEY)")
            connection.execute("INSERT INTO upgrade_probe VALUES (?)", (token,))
    finally:
        connection.close()
    install(setup, work, "10-upgrade")
    program = check_installed(layout, directory, version)
    smoke(layout, program, home)
    files = [program, directory / "app" / "DatacraftLab.cfg",
             directory / "app" / f"datacraft-desktop-{version}.jar"]
    before = [builder.sha256(path) for path in files]
    code = refused(previous, work, "10-downgrade",
                   reason=f"已安装更新的数艺工坊 {version}，本安装程序是 {old}，不会降级")
    check_installed(layout, directory, version)
    if [builder.sha256(path) for path in files] != before:
        raise Failed("downgrade changed the installed application")
    smoke(layout, program, home)
    # The SQL marker checks continuity across numeric upgrades. Use a separate profile
    # created entirely by the higher-numbered app for the backup and restore journey.
    archive_root = work / "retired-profile"
    archive = capture_retired(program, archive_root) if reinstall_lower else None
    uninstall(layout, directory, "10-uninstall")
    check_profile(database, token)
    evidence = {"from": old, "to": version, "older_setup_exit": code, "profile_preserved": True}
    if reinstall_lower:
        # Migration is not an in-place downgrade. Reopen the very same profile after removal.
        install(previous, work, "11-reinstall")
        candidate = check_installed(layout, directory, old)
        smoke(layout, candidate, home)
        check_profile(database, token)
        restore_retired(candidate, archive_root, archive)
        uninstall(layout, directory, "11-uninstall")
        check_profile(database, token)
        evidence["reinstalled_version"] = old
        evidence["retired_settings_and_activity_restored"] = True
    return evidence


def verify(setup, fixture=None, report=None, root=None, previous_root=None, retired_root=None):
    if previous_root and retired_root:
        raise Failed("choose a predecessor or a retired build, not both")
    if (previous_root or retired_root) and fixture is not None:
        raise Failed("a fixture cannot stand in for two real packages")
    if sys.platform != "win32":
        raise Failed("the installer lifecycle runs on Windows")
    root = Path(root or Path(__file__).resolve().parents[2])
    is_admin = ctypes.windll.shell32.IsUserAnAdmin()
    layout = Layout(fixture)
    if fixture is None and not is_admin:
        raise Failed("the machine installation needs an elevated process; use --fixture locally")
    version = version_source.product_version(root)
    setup = Path(setup).resolve()
    if not setup.is_file():
        raise Failed(f"no installer at {setup}")
    report = Path(report or root / "desktop" / "target" / "installer" / "lifecycle.json")
    report.parent.mkdir(parents=True, exist_ok=True)
    evidence = {}
    desktop_link = None
    other = None
    other_version = ""
    if previous_root or retired_root:
        baseline = Path(retired_root or previous_root).resolve()
        other_version = version_source.product_version(baseline)
        lower, higher = (version, other_version) if retired_root else (other_version, version)
        require_upgrade(os.environ, lower, higher)
        other = baseline / "dist" / "Setup.exe"
        role = "retired" if retired_root else "previous"
        evidence["sha256"] = checked_digest(setup)
        evidence[f"{role}_sha256"] = checked_digest(other)
        evidence[f"{role}_commit"] = subprocess.check_output(
            ["git", "rev-parse", "--verify", "HEAD"], cwd=baseline, text=True, timeout=30).strip()
        shutil.copyfile(baseline / "desktop/target/package/startup.json",
                        report.parent / f"{role}-startup.json")
        desktop_link = Path(os.environ["PUBLIC"]) / "Desktop" / layout.shortcut.name
        if desktop_link.exists():
            raise Failed("desktop shortcut already exists")
    steps = []
    work = Path(tempfile.mkdtemp(prefix="datacraft-install-"))
    homes = Path(tempfile.mkdtemp(prefix="datacraft-install-home-"))
    custom = layout.default_dir.parent / f"Datacraft Lab 测试 {uuid.uuid4().hex[:12]}"
    owned = None
    try:
        if registry(layout) is not None or layout.default_dir.exists():
            raise Failed(f"{PRODUCT} is already installed ({layout.key} or {layout.default_dir}): "
                         "this check needs a clean machine")
        check_scope(layout)
        if layout.shortcut.exists():
            raise Failed(f"the test shortcut already exists: {layout.shortcut}")
        foreign = work / "not-our-app"
        foreign.mkdir()
        sentinel = foreign / "untouched.txt"
        sentinel.write_bytes(b"foreign")
        for suffix, name in (("a;b", "separator"), ("test-\U0001f5c3", "supplementary")):
            unsupported = work / suffix
            refused(setup, work, f"1-{name}", [f"/DIR={unsupported}"], reason="启动路径")
            if unsupported.exists() or registry(layout) is not None:
                raise Failed("an unsupported class path created an installation")
        refused(setup, work, "1-foreign-folder", [f"/DIR={foreign}"], reason="所选文件夹已有文件")
        if sentinel.read_bytes() != b"foreign" or registry(layout) is not None:
            raise Failed("refusing a foreign directory changed it or created a registration")
        # Directory junctions do not require developer mode or administrator rights.
        target = work / "junction-target"
        target.mkdir()
        link = work / "redirected"
        junction_env = dict(os.environ, DATACRAFT_TEST_LINK=str(link), DATACRAFT_TEST_TARGET=str(target))
        junction = subprocess.run(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
             "$ErrorActionPreference='Stop'; New-Item -ItemType Junction -Path "
             "$env:DATACRAFT_TEST_LINK -Target $env:DATACRAFT_TEST_TARGET | Out-Null"],
            env=junction_env, capture_output=True, timeout=30,
        )
        if junction.returncode != 0 or not link.is_junction():
            raise Failed("could not create the isolated directory junction")
        try:
            refused(setup, work, "1-redirected-folder", [f"/DIR={link}"], reason="不含链接或重定向")
            if any(target.iterdir()) or registry(layout) is not None:
                raise Failed("refusing a junction wrote across it or created a registration")
        finally:
            link.rmdir()  # On Windows removes the junction, never its target.
        steps.append("1 foreign, redirected and unsupported class path directories refused without writes")

        install(setup, work, "2-install")
        owned = layout.default_dir
        program = check_installed(layout, layout.default_dir, version)
        if desktop_link and desktop_link.exists():
            raise Failed("the unchecked desktop shortcut was created")
        steps.append(f"2 installed {version} into {layout.default_dir}")

        home = homes / "smoke"
        smoke(layout, program, home)
        steps.append("3 installed app reached its first frame with the expected Windows identity")

        code, removal = refuses_while_running(layout, setup, program, homes / "running", work)
        check_installed(layout, layout.default_dir, version)
        steps.append(f"4 checked title, icons, owner, blocked setup ({code}) and uninstall ({removal}), closed")

        refused(setup, work, "5-refuse-relocation", [f"/DIR={custom}"], reason="须使用已登记的原安装位置")
        if custom.exists():
            raise Failed("refusing relocation created the requested new directory")
        user_file = layout.default_dir / "app" / "unmanaged-test-marker.txt"
        user_file.write_bytes(b"preserve test")
        # Simulate a corrupt/missing registered launcher, not an actual mid-Setup process kill.
        program.unlink()
        install(setup, work, "5-repair")
        if user_file.read_bytes() != b"preserve test":
            raise Failed("repair modified an untracked file inside the app directory")
        user_file.unlink()
        check_installed(layout, layout.default_dir, version)
        steps.append("5 refused relocation and repaired missing launcher in place without deleting unrelated file")

        smoke(layout, program, home)
        set_registered_version(layout, "invalid")
        try:
            before = program.stat().st_mtime_ns
            refused(setup, work, "6-invalid", reason="无法核实已安装版本")
            set_registered_version(layout, "65535.0.0")
            code = refused(setup, work, "6-simulated", reason="已安装更新的数艺工坊 65535.0.0")
            if program.stat().st_mtime_ns != before:
                raise Failed("Setup refused the downgrade but replaced the program")
        finally:
            set_registered_version(layout, version)
        steps.append(f"6 refused malformed and simulated higher registrations (exit {code})")

        uninstall(layout, layout.default_dir, "7-uninstall")
        if not (home / "datacraft.db").is_file():
            raise Failed("the uninstall removed the app's data folder")
        steps.append("7 uninstalled; the data folder is kept")

        options = [f"/DIR={custom}"]
        if desktop_link:
            options.append("/TASKS=desktopicon")
        install(setup, work, "8-install-chosen", options)
        owned = custom
        program = check_installed(layout, custom, version)
        if desktop_link:
            check_shortcut(layout, program, desktop_link)
        smoke(layout, program, homes / "custom")
        steps.append(f"8 installed into the chosen folder {custom}")
        uninstall(layout, custom, "9-uninstall-chosen")
        if desktop_link and desktop_link.exists():
            raise Failed("uninstall left the desktop shortcut behind")
        steps.append("9 uninstalled from the chosen folder")
        if other and retired_root:
            evidence["retired_transition"] = check_upgrade(
                layout, other, other_version, setup, version, work, homes / "migration", reinstall_lower=True)
            steps.append(f"10 tested numeric upgrade to rehearsal {other_version}, refused {version}, "
                         "verified files, reopened and uninstalled")
            steps.append(f"11 reinstalled {version}, verified the same profile, restored the retired "
                         "UI backup into a fresh home, checked settings and activity and uninstalled")
        elif other:
            evidence["upgrade"] = check_upgrade(layout, setup, version, other, other_version, work,
                                                homes / "upgrade")
            steps.append(f"10 upgraded {other_version} to {version}, refused {other_version}, "
                         "reopened and uninstalled")
    except Failed:
        print("\n".join(f"passed: {step}" for step in steps))
        raise
    finally:
        shutil.rmtree(homes, ignore_errors=True)
        shutil.rmtree(work, ignore_errors=True)
        if fixture and owned is not None:
            # Never recursively delete a pre-existing fixture directory, even after a failed check.
            # Only attempt best-effort removal via this run's own registered uninstaller.
            values = registry(layout)
            if (values is not None and same_path(values.get("InstallLocation", ""), owned)
                    and (owned / "unins000.exe").is_file()):
                try:
                    uninstall(layout, owned, "cleanup-test-fixture")
                except (Failed, OSError, subprocess.TimeoutExpired) as cleanup:
                    print(f"Fixture left for inspection: {cleanup}")
            try:
                layout.default_dir.parent.rmdir()
            except OSError:
                pass
    result = {"installer": setup.name, "version": version, "fixture": fixture, "steps": steps, **evidence}
    report.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("\n".join(f"passed: {step}" for step in steps))
    return result


def main(argv=None):
    # GitHub's Windows step reads a UTF-8 pipe. Its system code page may lack Chinese.
    if isinstance(sys.stdout, io.TextIOWrapper) and not sys.stdout.isatty():
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Checks the installer's whole lifecycle.")
    parser.add_argument("--installer", default="dist/Setup.exe")
    parser.add_argument("--fixture", help="the per-user test installer of this identity")
    parser.add_argument("--report", help="where the JSON report goes")
    baseline = parser.add_mutually_exclusive_group()
    baseline.add_argument("--previous-root", help="hosted Windows only: separately built lower version")
    baseline.add_argument("--retired-root", help="hosted Windows only: higher-numbered historical rehearsal")
    arguments = parser.parse_args(argv)
    setup = arguments.installer
    if arguments.fixture and arguments.installer == "dist/Setup.exe":
        setup = (Path(__file__).resolve().parents[2] / "desktop" / "target" / "installer-fixture"
                 / "Setup.exe")
    try:
        verify(setup, arguments.fixture, arguments.report, previous_root=arguments.previous_root,
               retired_root=arguments.retired_root)
    except (Failed, builder.Failed, builder.Missing, sqlite3.Error, version_source.InvalidVersion,
            OSError, subprocess.SubprocessError) as problem:
        print(f"::error::{problem}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
