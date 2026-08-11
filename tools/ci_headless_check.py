#!/usr/bin/env python3
"""Run the headless distribution and judge the result for CI.

One runner for all three operating systems, because what counts as success
differs between them and the difference is worth stating in one place rather
than three times in YAML.

  Linux   a Vulkan loader and the validation layer are installable, so a device
          must be found, the compute self-test must match, and validation must
          be active and silent. This is the run that actually guards the code.

  macOS   MoltenVK arrives with LWJGL, so a device must be found and compute
          must match. Validation cannot run: layers are hosted by the loader
          and macOS has none.

  Windows CI runners have no Vulkan driver. What is being checked is that the
          mod degrades rather than crashing -- a clean "no device" answer with
          a well-formed report, not an exception.

Exit status is 0 when the policy is satisfied.
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
from pathlib import Path

# Exit codes from HeadlessMain.
EXIT_OK = 0
EXIT_NO_DEVICE = 2
EXIT_COMPUTE_MISMATCH = 3
EXIT_LEAK = 4
EXIT_VALIDATION = 5

MEANINGS = {
    EXIT_OK: "all checks passed",
    1: "startup failure",
    EXIT_NO_DEVICE: "no Vulkan device",
    EXIT_COMPUTE_MISMATCH: "compute results did not match the CPU reference",
    EXIT_LEAK: "device memory was leaked",
    EXIT_VALIDATION: "validation reported errors",
}


def find_java() -> str:
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
        if candidate.exists():
            return str(candidate)
    return "java"


def run(dist: Path, results: Path, jvm_args: list[str]) -> int:
    classpath = str(dist / "lib" / "*")
    command = [
        find_java(),
        "-Dorg.slf4j.simpleLogger.showThreadName=false",
        "-Dorg.slf4j.simpleLogger.logFile=System.out",
        *jvm_args,
        "-cp", classpath,
        "com.novacraftshader.headless.HeadlessMain",
        str(results),
    ]
    print("$ " + " ".join(command), flush=True)
    return subprocess.run(command).returncode


def load(path: Path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as e:
        print(f"::error::cannot read {path}: {e}")
        return None


def api_version(value) -> str:
    """Render the decoded version record as a version string."""
    if isinstance(value, dict):
        return f"{value.get('major')}.{value.get('minor')}.{value.get('patch')}"
    return str(value)


def describe(report: dict) -> None:
    """Print the facts a failing CI log needs to be actionable."""
    platform = report.get("platform", {})
    instance = report.get("instance", {})
    selection = report.get("selection", {})
    selected = selection.get("selected")

    print(f"  platform:   {platform.get('name')} {platform.get('state')}")
    print(f"  detail:     {platform.get('detail')}")
    print(f"  library:    {platform.get('libraries', {}).get('resolvedLibrary')}")
    print(f"  instance:   {instance.get('state')} - {instance.get('detail')}")
    print(f"  validation: {report.get('validation', {}).get('state')}")
    if selected:
        print(f"  device:     {selected.get('name')} ({selected.get('type')}, "
              f"API {api_version(selected.get('apiVersion'))})")
    else:
        print(f"  device:     none - {selection.get('reason')}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--dist", type=Path, default=Path("build/headless"))
    parser.add_argument("--results", type=Path, default=Path("build/headless/results"))
    parser.add_argument("--policy", choices=["require-device", "allow-no-device"],
                        default="require-device")
    parser.add_argument("--require-validation", action="store_true",
                        help="fail unless the validation layer was actually active")
    parser.add_argument("--jvm-arg", action="append", default=[], metavar="ARG",
                        help="extra JVM argument; repeatable. Use "
                             "-Dorg.lwjgl.vulkan.libname=none to simulate a machine "
                             "with no Vulkan and exercise the degradation path")
    options = parser.parse_args()

    if not (options.dist / "lib").is_dir():
        print(f"::error::{options.dist}/lib is missing; run 'gradlew headlessDist' first")
        return 1

    options.results.mkdir(parents=True, exist_ok=True)
    status = run(options.dist, options.results, options.jvm_arg)
    print(f"\nheadless exit status {status} ({MEANINGS.get(status, 'unknown')})")

    report = load(options.results / "capabilities.json")
    if report is None:
        # Even a machine with no Vulkan must leave a readable report behind.
        print("::error::no capability report was written")
        return 1
    describe(report)

    if options.policy == "allow-no-device" and status == EXIT_NO_DEVICE:
        print("\nPASS: no Vulkan driver here, and the mod degraded cleanly.")
        return 0

    if status != EXIT_OK:
        print(f"::error::headless run failed: {MEANINGS.get(status, status)}")
        return 1

    validation = report.get("validation", {})
    if options.require_validation and validation.get("state") != "ENABLED":
        print(f"::error::validation was {validation.get('state')}, not ENABLED. "
              f"{validation.get('detail')}")
        print("::error::this job exists to run the validation layer; "
              "without it the run proves much less")
        return 1

    compute = load(options.results / "compute-selftest.json")
    if compute:
        print(f"  compute:    {compute.get('detail')}")
        print(f"  worst error {compute.get('maxRelativeError')}, "
              f"{compute.get('durationMs')} ms")

    print("\nPASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
