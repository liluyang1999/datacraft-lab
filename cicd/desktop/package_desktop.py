"""Packages 数艺工坊 as a self-contained app image with its own Java runtime and an AOT cache.

Run it after `./mvnw -f desktop/pom.xml package`, with the JDK the app was built with (25.0.5 or
newer) on PATH or in JAVA_HOME:

1. jdeps lists the JDK modules the app and its libraries use; jlink builds a trimmed runtime
   from them plus the JavaFX modules of this platform (desktop/target/javafx).
2. jpackage builds the app image `desktop/target/dist/DatacraftLab` around that runtime, with the
   app jar and its libraries on the class path and the icon drawn here (no image file is kept).
   JavaFX native libraries are installed at its JRT loader location and verified after copying;
   packaged starts must never fall back to extracting them into a user cache.
3. A disposable `--smoke` training run visits every view in both themes while the JVM records
   an AOT cache (JEP 483/514). The launcher is then told to use the cache.
4. Twelve fresh-profile and twelve reused-profile starts must confirm AOT use, exit without runtime
   diagnostics and reach the first completed layout pulse. Every time is saved in
   `desktop/target/package/startup.json`; starts over STARTUP_TARGET_MS are reported, and only a
   median above STARTUP_LIMIT_MS fails the check.

All starts use a temporary data directory (DATACRAFT_DESKTOP_HOME), never the user's
~/.datacraft. The app opens a window, so a display is needed: Xvfb on a Linux runner.
Standard library only.

Usage: python3 -B cicd/desktop/package_desktop.py [--skip-aot] [--root REPOSITORY_ROOT]
Exit status: 0 when the image passes the selected checks, 1 on failure, 2 on missing input.
"""

import argparse
import hashlib
import json
import locale
import os
from pathlib import Path
import platform
import re
import shutil
import sqlite3
import stat
import struct
import subprocess
import sys
import tempfile
import threading
import time
import statistics
import xml.etree.ElementTree as ET
import zipfile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "release"))
import version as version_source  # noqa: E402  (the single version source, cicd/release)

NAME = "DatacraftLab"
SAVED_VIEWS = ("overview", "jobs", "pipelines", "monitor", "activity", "settings")
STARTUP_SAMPLES = 2 * len(SAVED_VIEWS)
# A busy machine can only add time to a start, so a single slow one says nothing about the app: a
# missed target is reported and fails nothing. The median stays put until half of the starts are
# slow; above the limit it means the app itself, or a machine nothing can be measured on. What makes
# a start slow in the app is checked by itself, on every start: the AOT cache and the native files.
STARTUP_TARGET_MS = 1500
STARTUP_LIMIT_MS = 5000
# What a person sees: the launcher's file description and company in its version resource.
PRODUCT = "数艺工坊"
MAIN_CLASS = "com.example.datacraft.desktop.Launcher"
# The console holds bounded lists and logs, not datasets. Do not size its initial heap from the
# host's RAM: on a developer workstation that can commit hundreds of unused megabytes at startup.
JVM_OPTIONS = ["-Xms32m", "-Xmx256m", "--enable-native-access=javafx.graphics,ALL-UNNAMED"]
JAVAFX_MODULES = ("javafx.base", "javafx.graphics", "javafx.controls")
AOT_FILE = "datacraft.aot"
# A host clock adjustment can make the OS age negative. Only the marker establishes
# readiness. The parent's independent monotonic observation is the only measured time.
STARTUP_LINE = re.compile(r"Start-up: first frame at (-?\d+) ms\b")
BAD_DIAGNOSTIC = re.compile(r"Exception in thread|\b(?:WARNING|SEVERE|ERROR)[: ]|\[warning\]|"
                            r"(?:^|\n)\s*(?:[\w$]+\.)+[\w$]*(?:Exception|Error)(?::|\n|$)")
# HotSpot deliberately excludes JFR event classes and generated JDK proxies from AOT archives.
# Accept only these complete training diagnostics; retain them in output, and reject every
# warning (including these) during normal cached starts. See systemDictionaryShared.cpp in JDK 25.
AOT_EXCLUSION = re.compile(
    r"^\[\d+\.\d+s\]\[warning\]\[aot\] Skipping "
    r"(?:(?P<event>jdk/internal/event/[\w$]+): JFR event class|jdk/proxy\d+/\$Proxy\d+: Unsupported location)$")
# JDK 25 can also report these events as incomplete while assembling the cache.
# Accept that reason only when this same training output confirms the same class is a JFR
# exclusion; arbitrary incomplete classes, error states and normal-start warnings still fail.
AOT_INCOMPLETE_EVENT = re.compile(
    r"^\[\d+\.\d+s\]\[warning\]\[aot\] Skipping "
    r"(jdk/internal/event/VirtualThread(?:Start|End)Event): Not in loaded state$")
PATCH_MARKER = "META-INF/datacraft-javafx-patch.properties"


class Failed(Exception):
    """A step failed; the message says which and why."""


class Missing(Exception):
    """An input of the packaging is not there."""


class FirstFrameTimer:
    """Conservative launcher-to-frame timing on the parent's monotonic clock.

    Linux ProcessHandle.startInstant adds a whole-second /proc/stat boot time to process ticks;
    that estimate is unsuitable for a time in milliseconds. Observe the existing readiness log
    instead. Launcher creation, JVM initialization, log flush and observation delay all count.
    """

    def __init__(self, log):
        self.log = log
        self.elapsed_ms: int | None = None
        self.read_error: OSError | None = None
        self.ready = threading.Event()
        self.stopped = threading.Event()
        self.worker = threading.Thread(target=self._watch, name="first-frame-observer", daemon=True)
        self.started_ns = 0

    def __enter__(self):
        self.started_ns = time.perf_counter_ns()
        self.worker.start()
        return self

    def _observe(self):
        try:
            # A writer may be between UTF-8 bytes. Only readiness uses replacement; smoke
            # reads and validates the complete log strictly after the process exits.
            text = self.log.read_text(encoding="utf-8", errors="replace")
        except FileNotFoundError:
            return False
        except OSError as error:
            self.read_error = error
        else:
            if not STARTUP_LINE.search(text):
                return False
            elapsed_ns = time.perf_counter_ns() - self.started_ns
            self.elapsed_ms = (elapsed_ns + 999_999) // 1_000_000
        self.ready.set()
        return True

    def _watch(self):
        while not self.stopped.is_set():
            if self._observe():
                return
            self.stopped.wait(0.005)

    def __exit__(self, exception_type, exception, traceback):
        self.stopped.set()
        self.worker.join(timeout=5)
        if self.worker.is_alive():
            raise Failed("the first-frame observer did not stop")
        if exception_type is None:
            # A very short probe may exit before the observer runs; counting that delay is
            # conservative. Never substitute the inaccurate elapsed value inside the log.
            if not self.ready.is_set():
                self._observe()
            if self.read_error is not None:
                raise self.read_error


def jvm_options():
    """Windows favors startup latency; Linux's software renderer retains C2 throughput.

    The desktop Maven tests and development launcher use the same platform policy. Neither
    setting affects the backend execution engine, which runs in a different JVM.
    """
    level = 1 if platform.system() == "Windows" else 4
    return [*JVM_OPTIONS, f"-XX:TieredStopAtLevel={level}"]


def tool(name):
    """A JDK tool from JAVA_HOME, else from PATH."""
    suffix = ".exe" if os.name == "nt" else ""
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / (name + suffix)
        if candidate.is_file():
            return str(candidate)
    found = shutil.which(name)
    if not found:
        raise Missing(f"{name} is not on PATH and JAVA_HOME does not provide it")
    return found


def run(command, env=None, timeout=600, diagnostics=False, aot_training=False, cwd=None):
    """Runs a command; fails with its output when it exits with another status than 0."""
    # Windows native tools can still emit the OS encoding when Python has UTF-8 mode enabled.
    # Keep the command's error and exit status even if one tool emits malformed text.
    completed = subprocess.run(command, capture_output=True, text=True, encoding=locale.getencoding(),
                               errors="replace", env=env, timeout=timeout, cwd=cwd, check=False)
    if completed.returncode != 0:
        raise Failed(f"{Path(command[0]).name} exited with {completed.returncode}:\n"
                     f"{completed.stdout}{completed.stderr}".rstrip())
    output = completed.stdout + completed.stderr
    checked = output
    if diagnostics and aot_training:
        lines = output.splitlines()
        excluded_events = {match.group("event") for line in lines
                           if (match := AOT_EXCLUSION.fullmatch(line)) and match.group("event")}
        exclusions = []
        unexpected = []
        for line in lines:
            incomplete = AOT_INCOMPLETE_EVENT.fullmatch(line)
            if (AOT_EXCLUSION.fullmatch(line)
                    or (incomplete and incomplete.group(1) in excluded_events)):
                exclusions.append(line)
            else:
                unexpected.append(line)
        if exclusions:
            print("JVM AOT training exclusions (these classes remain uncached):\n"
                  + "\n".join(exclusions), flush=True)
        checked = "\n".join(unexpected)
    if diagnostics and BAD_DIAGNOSTIC.search(checked):
        raise Failed(f"{Path(command[0]).name} logged an error or warning:\n{output}")
    return output if diagnostics else completed.stdout


def app_version(app_jar, expected=None):
    """The release version in the app jar's name, MAJOR.MINOR.PATCH as jpackage and Windows want.

    With `expected` (the single version source, cicd/release/version.py) a jar of another version
    is refused: it is a stale build output, not what the repository describes.
    """
    match = re.fullmatch(r"datacraft-desktop-(\d+\.\d+\.\d+)\.jar", app_jar.name)
    if match is None:
        raise Missing(f"{app_jar.name} does not carry a MAJOR.MINOR.PATCH release version")
    if expected is not None and match.group(1) != expected:
        raise Failed(f"{app_jar.name} is not version {expected} of the version source: "
                     "run ./mvnw -f desktop/pom.xml package again")
    return match.group(1)


def build_inputs(target):
    """The app jar, its libraries and this platform's JavaFX jars, as built by `package`."""
    jars = sorted(target.glob("datacraft-desktop-*.jar"))
    if len(jars) != 1:
        raise Missing(f"expected one app jar in {target}, found {len(jars)}: run "
                      "./mvnw -f desktop/pom.xml package first")
    libraries = sorted((target / "lib").glob("*.jar"))
    # The platform jars carry a classifier (javafx-base-25.0.5-win.jar); the jars without one
    # are empty placeholders that jlink cannot use.
    javafx = sorted(path for path in (target / "javafx").glob("javafx-*-*-*.jar"))
    names = {re.sub(r"-[\d.]+-[\w-]+\.jar$", "", path.name).replace("-", ".") for path in javafx}
    if not set(JAVAFX_MODULES) <= names:
        raise Missing(f"the JavaFX platform jars are missing from {target / 'javafx'}")
    return jars[0], libraries, javafx


def jdk_modules(jdeps, app_jar, libraries, javafx):
    """The JDK modules the app and, recursively, its libraries need, by jdeps."""
    module_path = os.pathsep.join(str(path) for path in javafx)
    class_path = os.pathsep.join(str(path) for path in libraries)
    output = run([jdeps, "--print-module-deps", "--ignore-missing-deps", "--recursive",
                  "--multi-release", "25", "--module-path", module_path, "--class-path", class_path,
                  str(app_jar)])
    # The module list is the last line; jdeps may print notes above it.
    lines = [line.strip() for line in output.splitlines() if line.strip()]
    if not lines or not re.fullmatch(r"[\w.]+(,[\w.]+)*", lines[-1]):
        raise Failed(f"jdeps printed no module list:\n{output}")
    return sorted(set(lines[-1].split(",")) | set(JAVAFX_MODULES))


def verify_javafx_patch(javafx):
    """Refuse an unguarded package even if a stale/manual build supplied the input jars."""
    graphics = [path for path in javafx if path.name.startswith("javafx-graphics-")]
    if len(graphics) != 1:
        raise Failed("expected exactly one JavaFX graphics module")
    with zipfile.ZipFile(graphics[0]) as jar:
        if (PATCH_MARKER not in jar.namelist()
                or b"patch=accessible-contracts-v2\n" not in jar.read(PATCH_MARKER)):
            raise Failed("JavaFX accessibility patch missing: run the desktop Maven build first")
        digest = hashlib.sha256(jar.read("com/sun/glass/ui/Accessible.class")).hexdigest()
        if f"patched.sha256={digest}\n".encode() not in jar.read(PATCH_MARKER):
            raise Failed("JavaFX disposal guard checksum mismatch: rebuild the desktop modules")
        if re.search(r"-win(?:-aarch64)?\.jar$", graphics[0].name):
            entry = "com/sun/glass/ui/win/WinAccessible.class"
            if entry not in jar.namelist():
                raise Failed("JavaFX Windows property patch missing: rebuild the desktop modules")
            digest = hashlib.sha256(jar.read(entry)).hexdigest()
            if f"windows.patched.sha256={digest}\n".encode() not in jar.read(PATCH_MARKER):
                raise Failed("JavaFX Windows property checksum mismatch: rebuild the desktop modules")


def jlink_module_path(jlink, javafx):
    """The JavaFX jars, after the JDK's jmods when it ships them.

    A JDK without jmods links from its own run-time image (JEP 493) and needs no entry for them;
    one that ships them needs them named, or jlink finds no java.base.
    """
    jmods = Path(jlink).resolve().parent.parent / "jmods"
    entries = [str(jmods)] if jmods.is_dir() else []
    return os.pathsep.join(entries + [str(path) for path in javafx])


def install_javafx_natives(javafx, runtime):
    """Modular jars keep natives as resources; jlink does not install them as native files.

    Match OpenJFX NativeLibLoader.libDirForJRT: Windows bin/javafx, Linux/macOS lib.
    Take bytes only from this build's platform jars, preserve JDK files, and record provenance.
    This avoids decompressing and hashing the same resource against a user cache on every start.
    """
    system = platform.system()
    suffix = {"Windows": ".dll", "Linux": ".so", "Darwin": ".dylib"}.get(system)
    if suffix is None:
        raise Missing(f"unsupported JavaFX native platform: {system}")
    folder = Path("bin/javafx" if system == "Windows" else "lib")
    pending = []
    names = set()
    for archive in javafx:
        with zipfile.ZipFile(archive) as jar:
            for entry in jar.infolist():
                name = entry.filename
                if not name.endswith(suffix):
                    continue
                if (not re.fullmatch(r"[A-Za-z0-9_.-]+", name)
                        or re.match(r"(?i)(?:con|prn|aux|nul|com[0-9]|lpt[0-9])\.", name)
                        or stat.S_ISLNK(entry.external_attr >> 16)):
                    raise Failed(f"invalid JavaFX native library name: {name}")
                if name.casefold() in names:
                    raise Failed(f"duplicate native library: {name}")
                names.add(name.casefold())
                destination = runtime / folder / name
                if not destination.resolve().is_relative_to(runtime.resolve()):
                    raise Failed(f"native library path leaves the runtime: {name}")
                if destination.exists() or destination.is_symlink():
                    raise Failed(f"native library already exists: {destination}")
                pending.append((folder / name, jar.read(entry), archive.name))
    if not pending:
        raise Failed(f"no JavaFX native libraries for {system}")
    manifest = []
    for relative, data, source in pending:
        destination = runtime / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
        manifest.append({"path": relative.as_posix(), "source": source,
                         "sha256": hashlib.sha256(data).hexdigest()})
    return manifest


def verify_native_manifest(runtime, manifest):
    """Verify the final jpackage copy against bytes from the resolved JavaFX platform jars."""
    for entry in manifest:
        library = runtime / entry["path"]
        if not library.resolve().is_relative_to(runtime.resolve()) or not library.is_file():
            raise Failed(f"JavaFX native library missing: {entry['path']}")
        if hashlib.sha256(library.read_bytes()).hexdigest() != entry["sha256"]:
            raise Failed(f"JavaFX native checksum mismatch: {entry['path']}")


def png(size, pixels):
    """A PNG of RGBA rows, standard library only."""
    raw = b"".join(b"\x00" + bytes(row) for row in pixels)

    def chunk(kind, data):
        body = kind + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    header = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(raw, 9))
            + chunk(b"IEND", b""))


def icon_pixels(size):
    """The app icon, as the app draws it (AppIcon.java): a Prussian-blue plate and a run ribbon."""
    top, bottom = (0x12, 0x30, 0x4A), (0x0E, 0x4D, 0x5E)
    segments = [(0x4C, 0xC2, 0xB2), (0x4C, 0xC2, 0xB2), (0x5D, 0xB2, 0xE6), (0x4C, 0xC2, 0xB2),
                (0xE6, 0xEE, 0xF5)]
    radius, gap = size * 0.22, size * 0.05
    width = (size * 0.64 - gap * (len(segments) - 1)) / len(segments)
    height, left = size * 0.40, size * 0.18
    y0 = (size - height) / 2
    samples = 4  # 4 x 4 supersampling for smooth edges
    rows = []
    for y in range(size):
        row = []
        for x in range(size):
            rgb_sum, alpha_sum = [0.0, 0.0, 0.0], 0.0
            for sy in range(samples):
                for sx in range(samples):
                    px, py = x + (sx + 0.5) / samples, y + (sy + 0.5) / samples
                    if not inside_rounded(px, py, 0, 0, size, size, radius):
                        continue
                    t = py / size
                    color = tuple(top[i] + (bottom[i] - top[i]) * t for i in range(3))
                    index = int((px - left) // (width + gap))
                    if (0 <= index < len(segments) and px - left - index * (width + gap) <= width
                            and y0 <= py <= y0 + height):
                        color = segments[index]
                    for i in range(3):
                        rgb_sum[i] += color[i]
                    alpha_sum += 1
            if alpha_sum:
                row.extend(int(round(c / alpha_sum)) for c in rgb_sum)
                row.append(int(round(255 * alpha_sum / samples ** 2)))
            else:
                row.extend((0, 0, 0, 0))
        rows.append(row)
    return rows


def inside_rounded(px, py, x, y, w, h, r):
    cx = min(max(px, x + r), x + w - r)
    cy = min(max(py, y + r), y + h - r)
    return (px - cx) ** 2 + (py - cy) ** 2 <= r * r


def write_icon(directory, windows=None):
    """An .ico (Windows, several sizes as PNG entries) or a .png (Linux, macOS uses the default)."""
    if windows is None:
        windows = os.name == "nt"
    if windows:
        sizes = (16, 24, 32, 48, 64, 128, 256)
        images = [png(size, icon_pixels(size)) for size in sizes]
        header = struct.pack("<HHH", 0, 1, len(sizes))
        offset = 6 + 16 * len(sizes)
        entries = b""
        for size, image in zip(sizes, images):
            entries += struct.pack("<BBBBHHII", size % 256, size % 256, 0, 0, 1, 32, len(image), offset)
            offset += len(image)
        path = directory / f"{NAME}.ico"
        path.write_bytes(header + entries + b"".join(images))
        return path
    path = directory / f"{NAME}.png"
    path.write_bytes(png(256, icon_pixels(256)))
    return path


def utf8_manifest(original: bytes) -> bytes:
    """Add per-process UTF-8 to the JDK's manifest without rewriting its DPI or trust settings."""
    setting = "{urn:schemas-microsoft-com:asm.v3}windowsSettings"
    code_page = "{http://schemas.microsoft.com/SMI/2019/WindowsSettings}activeCodePage"
    try:
        root = ET.fromstring(original)
    except ET.ParseError as error:
        raise Failed("Invalid Windows launcher manifest") from error
    settings = root.findall(".//" + setting)
    if len(settings) != 1:
        raise Failed("Expected one Windows launcher settings block")
    pages = [node for node in root.iter() if node.tag.split("}")[-1] == "activeCodePage"]
    if pages:
        if len(pages) == 1 and settings[0].find(code_page) is pages[0] and pages[0].text == "UTF-8":
            return original
        raise Failed("Conflicting Windows launcher code page")
    # Keep existing namespace prefixes and every other byte intact.
    addition = b'<activeCodePage xmlns="http://schemas.microsoft.com/SMI/2019/WindowsSettings">UTF-8</activeCodePage>'
    updated, count = re.subn(rb"(?=</(?:[\w.-]+:)?windowsSettings\s*>)", addition, original)
    if count != 1 or ET.fromstring(updated).find(f".//{setting}/{code_page}") is None:
        raise Failed("Cannot safely update the Windows launcher manifest")
    return updated


def configure_windows_launcher(launcher: Path) -> None:
    """Update RT_MANIFEST #1 on the freshly generated launcher before AOT training or signing."""
    assert sys.platform == "win32"
    import ctypes as c
    from ctypes import wintypes as w

    kernel = c.WinDLL("kernel32", use_last_error=True)
    manifest, resource_id = 24, 1
    callback = c.WINFUNCTYPE(w.BOOL, w.HMODULE, c.c_void_p, c.c_void_p, w.WORD, w.LPARAM)

    def api(name, result, *args):
        fn = getattr(kernel, name)
        fn.argtypes, fn.restype = args, result
        return fn

    def require(result):
        if not result:
            raise c.WinError(c.get_last_error())
        return result

    def read():
        load = api("LoadLibraryExW", w.HMODULE, w.LPCWSTR, w.HANDLE, w.DWORD)
        unload = api("FreeLibrary", w.BOOL, w.HMODULE)
        languages = api("EnumResourceLanguagesW", w.BOOL, w.HMODULE, c.c_void_p, c.c_void_p, callback, w.LPARAM)
        find = api("FindResourceExW", w.HANDLE, w.HMODULE, c.c_void_p, c.c_void_p, w.WORD)
        size = api("SizeofResource", w.DWORD, w.HMODULE, w.HANDLE)
        resource = api("LoadResource", w.HANDLE, w.HMODULE, w.HANDLE)
        lock = api("LockResource", c.c_void_p, w.HANDLE)
        ids = []

        @callback
        def collect(_module, _kind, _name, language, _parameter):
            ids.append(language)
            return True

        module = require(load(str(launcher.resolve()), None, 2))  # LOAD_LIBRARY_AS_DATAFILE
        try:
            require(languages(module, manifest, resource_id, collect, 0))
            if len(ids) != 1:
                raise Failed("Expected one launcher manifest language")
            entry = require(find(module, manifest, resource_id, ids[0]))
            data = require(lock(require(resource(module, entry))))
            return ids[0], c.string_at(data, require(size(module, entry)))
        finally:
            require(unload(module))

    language, original = read()
    updated = utf8_manifest(original)
    if updated == original:
        return
    begin = api("BeginUpdateResourceW", w.HANDLE, w.LPCWSTR, w.BOOL)
    write = api("UpdateResourceW", w.BOOL, w.HANDLE, c.c_void_p, c.c_void_p, w.WORD, c.c_char_p, w.DWORD)
    end = api("EndUpdateResourceW", w.BOOL, w.HANDLE, w.BOOL)
    handle = require(begin(str(launcher), False))
    commit = False
    try:
        require(write(handle, manifest, resource_id, language, updated, len(updated)))
        commit = True
    finally:
        require(end(handle, not commit))
    if read() != (language, updated):
        raise Failed("Windows launcher manifest verification failed")


def layout(image):
    """(launcher, cfg file) of a jpackage app image on this platform."""
    if os.name == "nt":
        return image / f"{NAME}.exe", image / "app" / f"{NAME}.cfg"
    if sys.platform == "darwin":
        return (image / "Contents" / "MacOS" / NAME, image / "Contents" / "app" / f"{NAME}.cfg")
    return image / "bin" / NAME, image / "lib" / "app" / f"{NAME}.cfg"


def use_cache(cfg):
    """Adds the AOT cache to the launcher's JVM options ($APPDIR is the launcher's app directory)."""
    text = cfg.read_text(encoding="utf-8")
    option = f"java-options=-XX:AOTCache=$APPDIR/{AOT_FILE}"
    updated, count = re.subn(r"^\[JavaOptions\]\r?\n", lambda match: match.group(0) + option + "\n",
                             text, count=1, flags=re.MULTILINE)
    if count != 1:
        raise Failed(f"{cfg} has no [JavaOptions] section")
    cfg.write_text(updated, encoding="utf-8")


def smoke(launcher, work, extra_options=None, *, home=None, require_aot=False):
    """Starts the image with --smoke in a fresh data directory; returns its start-up time.

    The directory is under the build's own work directory, not the system TEMP: on some Windows
    hosts the AF_UNIX socket files the JDK creates for its NIO pipes cannot be deleted there.
    """
    work.mkdir(parents=True, exist_ok=True)
    if home is None:
        with tempfile.TemporaryDirectory(prefix="home-", dir=work, ignore_cleanup_errors=True) as fresh:
            return smoke(launcher, work, extra_options, home=Path(fresh), require_aot=require_aot)
    home.mkdir(parents=True, exist_ok=True)
    # FileHandler appends when this profile is reused. Remove only this disposable profile's
    # previous current log, so an old first-frame line can never satisfy a later start.
    log = home / "logs" / "desktop-0.log"
    log.unlink(missing_ok=True)
    env = dict(os.environ, DATACRAFT_DESKTOP_HOME=str(home))
    env.pop("JAVA_TOOL_OPTIONS", None)
    native_cache = home / "javafx-cache"
    options = [*list(extra_options or []), f"-Djavafx.cachedir={native_cache}"]
    if require_aot:
        options += ["-XX:AOTMode=on", "-Xlog:aot=info"]
    if options:
        # The JVM tokenizes this value, independently of subprocess/shell quoting. Protect
        # paths with spaces (including the AOT output in a checkout such as "My Projects").
        env["JAVA_TOOL_OPTIONS"] = " ".join(quote_jvm_option(option) for option in options)
    training = "-Ddatacraft.desktop.aotTraining=true" in options
    with FirstFrameTimer(log) as timer:
        output = run([str(launcher), "--smoke"], env=env, timeout=180, diagnostics=True,
                     aot_training=training)
    if native_cache.exists():
        raise Failed("JavaFX fell back to its native cache; the packaged runtime is incomplete")
    if require_aot and "Using AOT-linked classes: true" not in output:
        raise Failed(f"the JVM did not confirm that AOT-linked classes were used:\n{output}")
    text = log.read_text(encoding="utf-8") if log.is_file() else ""
    if BAD_DIAGNOSTIC.search(text):
        raise Failed(f"the app logged a start-up error or warning:\n{text}")
    if training and "AOT training completed: all six views in both themes" not in text:
        raise Failed("the AOT training did not visit all six views in both themes")
    match = STARTUP_LINE.search(text)
    if match is None:
        raise Failed(f"the app ran but logged no first frame:\n{text}")
    phases = [line.split("Start-up: ", 1)[1] for line in text.splitlines() if "Start-up: " in line]
    print("Start-up phases (OS process-age estimates): " + "; ".join(phases), flush=True)
    if timer.elapsed_ms is None or timer.elapsed_ms < 0:
        raise Failed("the first frame has no valid monotonic observation")
    return timer.elapsed_ms


def check_startup(launcher, work, samples, require_aot):
    """Every sample counts, including the first; keep a machine-readable report on failure too."""
    results = []
    with tempfile.TemporaryDirectory(prefix="reused-", dir=work,
                                     ignore_cleanup_errors=True) as reused:
        for mode in ("fresh", "reused"):
            for index in range(samples):
                view, theme = "overview", "SYSTEM"
                if mode == "reused":
                    view, theme = restore_startup_view(Path(reused), index)
                # The first fresh sample seeds this profile. All reused samples then use an
                # existing DB, including overview/LIGHT, regardless of the host's system theme.
                home = Path(reused) if mode == "reused" or index == 0 else None
                elapsed = smoke(launcher, work, home=home,
                                require_aot=require_aot)
                results.append({"profile": mode, "sample": index + 1, "view": view, "theme": theme,
                                "first_frame_ms": elapsed})
                print(f"Start-up {mode} {index + 1}/{samples} {view}/{theme}: {elapsed} ms", flush=True)
    times = [result["first_frame_ms"] for result in results]
    median, slow = statistics.median(times), sum(1 for taken in times if taken > STARTUP_TARGET_MS)
    report = {"platform": platform.platform(), "aot_verified": require_aot,
              "measurement": "parent monotonic clock: launcher invocation to first-frame log observation",
              "poll_interval_ms": 5, "rounding": "ceil",
              "target_ms": STARTUP_TARGET_MS, "median_limit_ms": STARTUP_LIMIT_MS, "samples": results,
              "median_ms": median, "max_ms": max(times), "over_target": slow}
    (work / "startup.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    if median > STARTUP_LIMIT_MS:
        raise Failed(f"the median of {len(times)} starts is {median:g} ms, above {STARTUP_LIMIT_MS} ms; "
                     f"all of them are in {work / 'startup.json'}")
    if slow:
        print(f"::warning title=Start-up target missed::{slow} of {len(times)} starts took longer than "
              f"{STARTUP_TARGET_MS} ms: median {median:g} ms, max {max(times)} ms. This fails nothing: a "
              "busy machine adds time. Compare the median with other runs.", flush=True)
    return report


def restore_startup_view(home, index):
    """Only the disposable benchmark DB, created by a completed app start, is edited."""
    database = home / "datacraft.db"
    if not database.is_file():
        raise Failed("the first start did not create its benchmark database")
    view = SAVED_VIEWS[index % len(SAVED_VIEWS)]
    theme = "LIGHT" if (index // len(SAVED_VIEWS)) % 2 == 0 else "DARK"
    connection = sqlite3.connect(database)
    try:
        with connection:
            connection.executemany(
                "INSERT INTO settings(key, value, updated_at) VALUES(?, ?, 0) "
                "ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                [("ui.lastView", view), ("ui.theme", theme)])
    finally:
        connection.close()
    return view, theme


def quote_jvm_option(option):
    """One JAVA_TOOL_OPTIONS argument: its quote delimiter must not occur in the value."""
    for quote in ('"', "'"):
        if quote not in option:
            return quote + option + quote
    raise Failed("a JVM option cannot contain both single and double quotes")


def run_jpackage(executable, arguments, work):
    """Keep Unicode and wildcard metadata out of the Windows launcher's ANSI argv conversion.

    jpackage reads this UTF-8 argument file itself. Only its ASCII filename crosses the launcher;
    quoted paths in the file retain spaces, backslashes, quotes and non-ASCII characters.
    """
    filename = "jpackage.args"
    (work / filename).write_text(
        "\n".join(json.dumps(argument, ensure_ascii=False) for argument in arguments) + "\n",
        encoding="utf-8")
    return run([executable, "@" + filename], cwd=work)


def remove(directory):
    """Deletes a previous build's directory; jlink leaves some runtime files read-only."""

    def writable_and_retry(function, path, _error):
        os.chmod(path, stat.S_IWRITE)
        function(path)

    if directory.exists():
        shutil.rmtree(directory, onexc=writable_and_retry)


def make_writable(directory):
    """Gives the owner write access to every file under directory. jpackage copies the launcher
    read-only, and on Windows a read-only file stops `mvn clean` from deleting the image."""
    for path in directory.rglob("*"):
        if path.is_file():
            mode = path.stat().st_mode
            if not mode & stat.S_IWUSR:
                os.chmod(path, mode | stat.S_IWUSR)


def package(root, skip_aot, startup_samples=STARTUP_SAMPLES):
    desktop = root / "desktop"
    target = desktop / "target"
    app_jar, libraries, javafx = build_inputs(target)
    verify_javafx_patch(javafx)
    jdeps, jlink, jpackage = tool("jdeps"), tool("jlink"), tool("jpackage")
    version = app_version(app_jar, version_source.product_version(root))
    work = target / "package"
    dist = target / "dist"
    remove(work)
    remove(dist)
    (work / "input" / "lib").mkdir(parents=True)
    shutil.copy2(app_jar, work / "input")
    for library in libraries:
        shutil.copy2(library, work / "input" / "lib")

    modules = jdk_modules(jdeps, app_jar, libraries, javafx)
    print(f"Runtime modules: {', '.join(modules)}")
    run([jlink, "--module-path", jlink_module_path(jlink, javafx),
         "--add-modules", ",".join(modules), "--strip-debug", "--no-header-files", "--no-man-pages",
         "--compress=zip-6", "--output", str(work / "runtime")])
    natives = install_javafx_natives(javafx, work / "runtime")

    icon = write_icon(work)
    command = [jpackage, "--type", "app-image", "--name", NAME, "--app-version", version,
               "--vendor", PRODUCT, "--description", PRODUCT, "--copyright", "datacraft-lab",
               "--input", str(work / "input"), "--main-jar", app_jar.name, "--main-class", MAIN_CLASS,
               "--runtime-image", str(work / "runtime"), "--icon", str(icon), "--dest", str(dist)]
    for option in jvm_options():
        command += ["--java-options", option]
    run_jpackage(command[0], command[1:], work)
    image = dist / (f"{NAME}.app" if sys.platform == "darwin" else NAME)
    launcher, cfg = layout(image)
    if not launcher.is_file() or not cfg.is_file():
        raise Failed(f"jpackage did not produce {launcher} and {cfg}")
    if sys.platform == "win32":
        launcher.chmod(launcher.stat().st_mode | stat.S_IWUSR)
        configure_windows_launcher(launcher)
    runtime = image / ("runtime" if os.name == "nt" else "lib/runtime")
    if sys.platform == "darwin":
        runtime = image / "Contents/runtime/Contents/Home"
    verify_native_manifest(runtime, natives)
    (work / "javafx-natives.json").write_text(json.dumps(natives, indent=2) + "\n", encoding="utf-8")
    print(f"Verified {len(natives)} bundled JavaFX native libraries against the platform jars")

    if not skip_aot:
        cache = cfg.parent / AOT_FILE
        trained = smoke(launcher, work / "smoke", [f"-XX:AOTCacheOutput={cache}",
                                                  "-Ddatacraft.desktop.aotTraining=true"])
        if not cache.is_file():
            raise Failed("the training start did not write the AOT cache")
        print(f"Trained the AOT cache ({cache.stat().st_size // (1024 * 1024)} MB); "
              f"that start reached its first frame at {trained} ms")
        use_cache(cfg)
    make_writable(image)
    make_writable(work)
    report = check_startup(launcher, work, startup_samples, require_aot=not skip_aot)
    print(f"{image} starts: median {report['median_ms']:g} ms, max {report['max_ms']} ms"
          + ("" if skip_aot else " with verified AOT-linked classes"))
    make_writable(image)
    make_writable(work)
    return image


def main(argv=None):
    parser = argparse.ArgumentParser(description=(__doc__ or "").split("\n", 1)[0])
    parser.add_argument("--root", default=".", help="repository root (default: .)")
    parser.add_argument("--skip-aot", action="store_true", help="build the image without an AOT cache")
    parser.add_argument("--startup-samples", type=int, default=STARTUP_SAMPLES,
                        help="starts per fresh/reused profile group (default: %(default)s, all saved views)")
    args = parser.parse_args(argv)
    if args.startup_samples < 1:
        parser.error("startup samples must be positive")
    try:
        package(Path(args.root).resolve(), args.skip_aot, args.startup_samples)
    except Missing as error:
        print(f"::error::{error}")
        return 2
    except (Failed, OSError, subprocess.TimeoutExpired) as error:
        print(f"::error::{error}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
