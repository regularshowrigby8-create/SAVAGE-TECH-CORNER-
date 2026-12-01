#!/usr/bin/env python3
"""Obtain checksum-pinned JetBrains JSON test jars without installing a kernel.

The sandbox permits PyPI, not Maven Central. The official Kotlin Jupyter wheel
contains complete upstream serialization jars. We extract only two verified jars
into an ephemeral cache; none are committed or bundled into the Android APK.
Gradle tests still use the application's declared 1.7.3 serialization dependency.
"""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import tempfile
import urllib.request
import json
import zipfile

ROOT = Path(__file__).resolve().parents[2]
DESTINATION = ROOT / ".cache/nova-finder-tools/json"
VERSION = "0.12.0.322"
WHEEL_SHA256 = "d22863403cfd4ee8764496a9c538c1a90465d90672d79feec8360fe6c9d989d1"
JARS = {
    "core": "29c821a8d4e25cbfe4f2ce96cdd4526f61f8f4e69a135f9612a34a81d93b65f1",
    "json": "d3234179bcff1886d53d67c11eca47f7f3cf7b63c349d16965f6db51b7f3dd9a",
}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        while block := source.read(1024 * 1024):
            digest.update(block)
    return digest.hexdigest()


def extract(wheel: Path) -> None:
    if sha256(wheel) != WHEEL_SHA256:
        raise ValueError("Kotlin Jupyter wheel checksum mismatch")
    DESTINATION.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(wheel) as archive:
        for name, expected in JARS.items():
            entry = f"run_kotlin_kernel/jars/kotlinx-serialization-{name}-jvm-1.6.3.jar"
            payload = archive.read(entry)
            if hashlib.sha256(payload).hexdigest() != expected:
                raise ValueError(f"serialization {name} checksum mismatch")
            target = DESTINATION / f"serialization-{name}.jar"
            temporary = target.with_suffix(".tmp")
            temporary.write_bytes(payload)
            temporary.replace(target)
            print(f"verified {target.name}: {len(payload)} bytes")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wheel", type=Path, help="use a previously downloaded, checksum-verified wheel")
    args = parser.parse_args()
    if args.wheel:
        extract(args.wheel)
        return
    if all((DESTINATION / f"serialization-{name}.jar").is_file()
           and sha256(DESTINATION / f"serialization-{name}.jar") == expected
           for name, expected in JARS.items()):
        print("pinned JSON test runtime already verified")
        return
    metadata_url = f"https://pypi.org/pypi/kotlin-jupyter-kernel/{VERSION}/json"
    with urllib.request.urlopen(metadata_url, timeout=30) as response:
        metadata = json.load(response)
    matches = [item for item in metadata["urls"] if item["digests"]["sha256"] == WHEEL_SHA256]
    if len(matches) != 1 or not matches[0]["url"].startswith("https://files.pythonhosted.org/"):
        raise ValueError("pinned upstream distribution not found")
    with tempfile.TemporaryDirectory(prefix="nova-json-runtime-") as directory:
        wheel = Path(directory) / "runtime.whl"
        with urllib.request.urlopen(matches[0]["url"], timeout=120) as source, wheel.open("wb") as output:
            while block := source.read(1024 * 1024):
                output.write(block)
        extract(wheel)


if __name__ == "__main__":
    main()
