"""Verify one pinned Central ZIP, then exercise the real Wrapper on two empty homes."""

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


def property_value(contents: str, key: str) -> str:
    values = re.findall(rf"^{key}=(.*)$", contents, re.MULTILINE)
    if len(values) != 1:
        raise SystemExit(f"{PROPERTIES} must contain exactly one {key}")
    return values[0]


def fetch(url: str, pin: str, archive: Path) -> None:
    # Use a regular file for stdout so curl can discard a partial transfer before retrying.
    with archive.open("wb") as target:
        result = subprocess.run(
            ["curl", "--disable", "--fail", "--show-error", "--silent", "--proto", "=https",
             "--connect-timeout", "10", "--max-time", "90", "--max-filesize", "33554432",
             "--retry", "2", "--retry-max-time", "120", "--retry-delay", "5", url],
            stdout=target, timeout=220, check=False,
        )
    if result.returncode:
        raise SystemExit(f"distribution download failed (curl exit {result.returncode})")
    with archive.open("rb") as source:
        if file_digest(source, "sha256").hexdigest() != pin:
            raise SystemExit("distribution does not match the pinned SHA-256")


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
        fetch(url, pin, archive)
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
