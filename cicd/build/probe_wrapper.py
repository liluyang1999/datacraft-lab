"""Verify a pinned distribution ZIP, then exercise the real Wrapper on two empty homes."""

from hashlib import file_digest
from http.server import BaseHTTPRequestHandler, HTTPServer
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread
from urllib.parse import urlsplit

PROPERTIES = Path(".mvn/wrapper/maven-wrapper.properties")
REJECTION = "Failed to validate Maven distribution SHA-256"
WRONG_PIN = "0" * 64
MAX_BYTES = 33554432


def property_value(contents: str, key: str) -> str:
    values = re.findall(rf"^{key}=(.*)$", contents, re.MULTILINE)
    if len(values) != 1:
        raise SystemExit(f"{PROPERTIES} must contain exactly one {key}")
    return values[0]


def download(url: str, archive: Path) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["curl", "--disable", "--fail", "--show-error", "--silent", "--proto", "=https",
         "--connect-timeout", "10", "--max-time", "90", "--max-filesize", str(MAX_BYTES),
         "--retry", "2", "--retry-max-time", "120", "--retry-delay", "5",
         "--output", str(archive), "--write-out", "%{http_code}", url],
        stdout=subprocess.PIPE, text=True, timeout=220, check=False,
    )


def fetch(url: str, version: str, pin: str, archive: Path) -> None:
    cached = None
    if os.environ.get("DATACRAFT_CI_CACHE_WRAPPER") == "true":
        cached = Path(os.environ["RUNNER_TEMP"]) / "datacraft-wrapper/distribution.zip"
    if cached is not None and (cached.exists() or cached.is_symlink()):
        if cached.is_symlink() or not cached.is_file() or cached.stat().st_size > MAX_BYTES:
            raise SystemExit("invalid cached distribution file")
        shutil.copyfile(cached, archive)
        print("Rechecking the cached distribution ZIP")
    else:
        result = download(url, archive)
        if result.returncode == 22 and result.stdout.strip() == "429":
            print("Central returned HTTP 429. Trying the pinned version at the Apache archive.")
            result = download(f"https://archive.apache.org/dist/maven/maven-3/{version}/binaries/"
                              f"apache-maven-{version}-bin.zip", archive)
        if result.returncode or result.stdout.strip() != "200":
            raise SystemExit(f"distribution download failed (curl exit {result.returncode})")
    with archive.open("rb") as source:
        if file_digest(source, "sha256").hexdigest() != pin:
            raise SystemExit("distribution does not match the pinned SHA-256")
    if cached is not None and not cached.exists():
        cached.parent.mkdir(exist_ok=True)
        with cached.open("xb") as target, archive.open("rb") as source:
            shutil.copyfileobj(source, target)


def serve(archive: Path, path: str) -> HTTPServer:
    class Distribution(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            if self.path != path:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Length", str(archive.stat().st_size))
            self.end_headers()
            with archive.open("rb") as source:
                shutil.copyfileobj(source, self.wfile)

        def log_message(self, format: str, *args: object) -> None:
            pass

    return HTTPServer(("127.0.0.1", 0), Distribution)


def probe(work: Path, port: int, version: str, reject: bool) -> None:
    home = work / ("negative" if reject else "positive")
    env = dict(os.environ, MAVEN_USER_HOME=home.as_posix(), no_proxy="127.0.0.1",
               NO_PROXY="127.0.0.1", MVNW_REPOURL=f"http://127.0.0.1:{port}/maven2")
    for key in ("MVNW_USERNAME", "MVNW_PASSWORD", "MVNW_VERBOSE"):
        env.pop(key, None)
    result = subprocess.run(
        [shutil.which("bash") or "bash", "./mvnw", "-v"], cwd=work, env=env, timeout=60, check=False,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace",
    )
    expected = f"Apache Maven {version}"
    if reject:
        if not result.returncode or REJECTION not in result.stdout or expected in result.stdout:
            raise SystemExit("Wrapper did not reject the wrong SHA-256 for the expected reason")
        print(REJECTION + " (expected)")
    elif result.returncode or expected not in result.stdout:
        raise SystemExit(f"Wrapper failed to run {expected} with the correct SHA-256 (exit {result.returncode})")
    else:
        print(f"{expected} verified and started")


def main() -> None:
    jar = PROPERTIES.with_name("maven-wrapper.jar")
    if jar.exists() or jar.is_symlink():
        raise SystemExit(f"{jar} must not be committed")
    contents = PROPERTIES.read_text(encoding="utf-8")
    url = property_value(contents, "distributionUrl")
    pin = property_value(contents, "distributionSha256Sum")
    match = re.fullmatch(r"https://repo\.maven\.apache\.org/maven2/org/apache/maven/"
                         r"apache-maven/([0-9]+\.[0-9]+\.[0-9]+)/apache-maven-\1-bin\.zip", url)
    if not match or not re.fullmatch("[0-9a-f]{64}", pin) or pin == WRONG_PIN:
        raise SystemExit("expected a pinned Maven Central ZIP and distributionSha256Sum")
    with TemporaryDirectory(prefix="mvnw-probe-") as temporary:
        work = Path(temporary)
        archive = work / "distribution.zip"
        fetch(url, match[1], pin, archive)
        shutil.copy2("mvnw", work)
        shutil.copytree(".mvn", work / ".mvn")
        with serve(archive, urlsplit(url).path) as server:
            thread = Thread(target=server.serve_forever, args=(0.1,))
            thread.start()
            try:
                (work / PROPERTIES).write_text(contents.replace(pin, WRONG_PIN), encoding="utf-8")
                probe(work, server.server_port, match[1], reject=True)
                shutil.copy2(PROPERTIES, work / PROPERTIES)
                probe(work, server.server_port, match[1], reject=False)
            finally:
                server.shutdown()
                thread.join()


if __name__ == "__main__":
    main()
