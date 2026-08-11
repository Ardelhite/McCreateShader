#!/usr/bin/env python3
"""Command-line client for the NovaCraftShader TestController.

Drives a running dev-run Minecraft over its loopback control socket, so a CI
job or a coding agent can set up a scene, take a screenshot and read back
validation messages without synthesising keyboard or mouse input.

The game publishes its port and per-launch token in a handshake file when it
starts; this reads that file rather than taking a port on the command line.

Examples:

    tools/testctl.py wait-ready
    tools/testctl.py dump-capabilities --pretty
    tools/testctl.py load-world --arg world=test-scene
    tools/testctl.py time --arg ticks=6000
    tools/testctl.py wait-frames --arg count=30
    tools/testctl.py capture --arg id=terrain-noon
    tools/testctl.py shutdown

    # Several commands in order, stopping at the first failure:
    tools/testctl.py --script scenes/terrain.txt

Exit status is 0 when every command returned OK, 1 otherwise, so it can be used
directly as a test step.
"""

from __future__ import annotations

import argparse
import json
import os
import shlex
import socket
import sys
import time
import uuid
from pathlib import Path

PROTOCOL_VERSION = 1
HANDSHAKE_FILE = "testcontroller.json"
DEFAULT_ARTIFACT_DIR = Path("run") / "novacraftshader"


class ControllerError(Exception):
    """Something went wrong before a command could even be sent."""


def read_handshake(artifact_dir: Path, wait_seconds: float) -> dict:
    """Wait for the handshake file and return its contents.

    The file appears during client setup, which is a good way to block until
    the game is far enough along to talk to.
    """
    path = artifact_dir / HANDSHAKE_FILE
    deadline = time.monotonic() + wait_seconds

    while True:
        try:
            handshake = json.loads(path.read_text(encoding="utf-8"))
        except (FileNotFoundError, json.JSONDecodeError):
            handshake = None

        if handshake is not None:
            if handshake.get("protocol") != PROTOCOL_VERSION:
                raise ControllerError(
                    f"{path} declares protocol {handshake.get('protocol')}, "
                    f"but this client speaks {PROTOCOL_VERSION}"
                )
            if _process_alive(handshake.get("pid")):
                return handshake
            # A file left behind by a crashed run. Keep waiting: a new game may
            # still be starting and about to overwrite it.

        if time.monotonic() >= deadline:
            raise ControllerError(
                f"No live TestController found at {path} after {wait_seconds:.0f}s. "
                "Is the game running with -Dnovacraftshader.dev=true?"
            )
        time.sleep(0.25)


def _process_alive(pid) -> bool:
    if not isinstance(pid, int) or pid <= 0:
        return False
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        # Owned by another user, but it exists.
        return True
    return True


class Controller:
    """One connection to the game, reused across commands."""

    def __init__(self, handshake: dict, timeout: float):
        self.token = handshake["token"]
        self.timeout = timeout
        # Take the host from the handshake: a JVM that prefers IPv6 binds
        # loopback to ::1, and 127.0.0.1 is then refused.
        host = handshake.get("host") or "127.0.0.1"
        self.socket = socket.create_connection(
            (host, handshake["port"]), timeout=timeout
        )
        self.reader = self.socket.makefile("r", encoding="utf-8")

    def close(self) -> None:
        try:
            self.reader.close()
            self.socket.close()
        except OSError:
            pass

    def send(self, command: str, args: dict, timeout_ms: int) -> dict:
        request = {
            "protocol": PROTOCOL_VERSION,
            "id": str(uuid.uuid4()),
            "token": self.token,
            "command": command,
            "args": args,
            "timeoutMs": timeout_ms,
        }
        # The socket timeout has to outlast the command's own budget, or the
        # client gives up on a reply the server is still working towards.
        self.socket.settimeout(max(self.timeout, timeout_ms / 1000 + 5))
        self.socket.sendall((json.dumps(request) + "\n").encode("utf-8"))

        line = self.reader.readline()
        if not line:
            raise ControllerError(
                f"Connection closed while waiting for '{command}'. "
                "The game may have crashed; check its log."
            )
        return json.loads(line)


def parse_args(pairs: list[str]) -> dict:
    """Turn `key=value` pairs into an argument dict, keeping numbers numeric."""
    args: dict[str, object] = {}
    for pair in pairs:
        if "=" not in pair:
            raise ControllerError(f"Argument '{pair}' is not in key=value form")
        key, value = pair.split("=", 1)
        try:
            args[key] = int(value)
        except ValueError:
            try:
                args[key] = float(value)
            except ValueError:
                args[key] = value
    return args


def read_script(path: Path) -> list[tuple[str, dict]]:
    """Read a script file: one command per line, `#` starts a comment."""
    commands = []
    for number, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        parts = shlex.split(line)
        try:
            commands.append((parts[0], parse_args(parts[1:])))
        except ControllerError as e:
            raise ControllerError(f"{path}:{number}: {e}") from e
    return commands


def report(response: dict, pretty: bool) -> bool:
    """Print one response. Returns whether it counts as success."""
    status = response.get("status", "ERROR")
    command = response.get("command", "?")

    print(
        f"[{status}] {command} "
        f"(tick={response.get('tick')}, frame={response.get('frame')}): "
        f"{response.get('detail')}"
    )

    data = response.get("data")
    if data is not None and pretty:
        print(json.dumps(data, indent=2, ensure_ascii=False))

    return status == "OK"


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__,
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("command", nargs="?", help="command to run")
    parser.add_argument(
        "--arg", action="append", default=[], metavar="KEY=VALUE",
        help="command argument; repeatable",
    )
    parser.add_argument(
        "--script", type=Path,
        help="run a file of commands in order, stopping at the first failure",
    )
    parser.add_argument(
        "--artifact-dir", type=Path, default=DEFAULT_ARTIFACT_DIR,
        help=f"where the handshake file lives (default: {DEFAULT_ARTIFACT_DIR})",
    )
    parser.add_argument(
        "--wait-handshake", type=float, default=120.0, metavar="SECONDS",
        help="how long to wait for the game to publish its handshake file",
    )
    parser.add_argument(
        "--timeout-ms", type=int, default=30000,
        help="per-command budget sent to the server",
    )
    parser.add_argument(
        "--pretty", action="store_true", help="print response payloads as JSON",
    )
    options = parser.parse_args()

    if bool(options.command) == bool(options.script):
        parser.error("give exactly one of a command or --script")

    try:
        if options.script:
            commands = read_script(options.script)
        else:
            commands = [(options.command, parse_args(options.arg))]

        handshake = read_handshake(options.artifact_dir, options.wait_handshake)
        controller = Controller(handshake, timeout=30.0)
    except ControllerError as e:
        print(f"error: {e}", file=sys.stderr)
        return 1
    except OSError as e:
        print(f"error: cannot reach the TestController: {e}", file=sys.stderr)
        return 1

    try:
        for command, args in commands:
            # timeoutMs reads naturally as a per-command argument in a script,
            # so accept it there and lift it into the request's own budget.
            timeout_ms = int(args.pop("timeoutMs", options.timeout_ms))
            try:
                response = controller.send(command, args, timeout_ms)
            except ControllerError as e:
                print(f"error: {e}", file=sys.stderr)
                return 1
            except OSError as e:
                print(f"error: {command} failed in transit: {e}", file=sys.stderr)
                return 1

            if not report(response, options.pretty):
                return 1

            if command == "shutdown":
                # The game is on its way down; nothing after this can be sent.
                break
    finally:
        controller.close()

    return 0


if __name__ == "__main__":
    sys.exit(main())
