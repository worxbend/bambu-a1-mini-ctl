#!/usr/bin/env python3
"""Runs the packaged tool with a pseudo-terminal and checks who gets to see what (docs/design/20-cli.md section 3.3).

Standard output carries data only; questions, answers and secrets stay on the terminal; whatever ends the tool, the
terminal is as it was before.

Usage: scripts/pty-contract.py [--jar <bambu.jar> | --bin <bambu>]
Without an argument it builds dist/bambu.jar first.
"""

import json
import os
import re
import shutil
import signal
import sys
import tempfile
import time
from pathlib import Path

from pty_run import HIDES, LEAVES, LIMIT, expect, main


def one_document(run):
    lines = run.out.decode().splitlines()
    expect(len(lines) == 1, f"{len(lines)} lines on stdout, expected one document; {run}")
    return json.loads(lines[0])


def data_only(start):
    with start("status", "--demo=benchy", "--json") as run:
        run.end(0)
        expect(one_document(run)["state"] == "RUNNING", f"not the simulated state; {run}")
        expect(run.screen == b"" and run.err == b"", f"something besides the document; {run}")


STOP = ("stop", "--demo=benchy", "--json")


def stop(start):
    with start(*STOP) as run:
        run.until(b'Stop "benchy" at ').until(b"Type stop to confirm:").type("stop\n").end(0)
        result = one_document(run)
        expect(result["command"] == "stop" and result["observed"]["reached"], f"not stopped; {run}")
        expect(run.err == b"", f"something on stderr; {run}")


def confirm(style, *answers):
    def check(start):
        with start("__probe", "confirm", style, "--json") as run:
            run.until(b"Do nothing? This has no consequence.")
            for prompt, answer in answers:
                run.until(prompt).type(answer + "\n")
            run.end(0)
            expect(one_document(run) == {"confirmed": True}, f"wrong document; {run}")
            expect(run.err == b"", f"something on stderr; {run}")

    return check


def declined(start):
    for answer in ("n\n", "\n", "\x04"):
        with start(*STOP) as run:
            run.until(b"Type stop to confirm:").type(answer).end(7)
            expect(run.out == b"", f"data without consent; {run}")
            expect(json.loads(run.err)["code"] == "cancelled", f"wrong error; {run}")


def nobody_to_ask(start):
    cases = {
        "no terminal": dict(terminal=False, stdin="pipe"),
        "input from a pipe": dict(stdin="pipe"),
        "CI": dict(extra={"CI": "true"}),
        "--no-input": dict(arguments=["--no-input"]),
    }
    for name, case in cases.items():
        arguments = case.pop("arguments", [])
        with start(*STOP, *arguments, **case) as run:
            run.end(7)
            expect(run.out == b"" and run.screen == b"", f"{name}: it asked; {run}")
            expect(json.loads(run.err)["code"] == "needs_confirmation", f"{name}: wrong error; {run}")
            expect(run.left_on_stdin() == b"y\nstop\n", f"{name}: it has read standard input")
    with start(*add("nobody"), terminal=False, stdin="pipe") as run:
        run.end(7)
        expect(run.left_on_stdin() == b"y\nstop\n", "--access-code: it has read standard input")


def add(name):
    printer = ("--host=printer.example", "--serial=03SIM0000000000", "--no-verify")
    return ("profile", "add", name, *printer, "--store=file", "--access-code", "--json")


CODE = b"Access code of "


def secret(start):
    word = "open sesame"
    with start(*add("typed")) as run:
        run.until(CODE)
        expect(not run.echo(), "the terminal echoes while the access code is typed")
        run.type(word + "\n").end(0)
        expect(one_document(run)["codeSource"] == "file" and run.err == b"", f"not only the document; {run}")
        expect(word.encode() not in run.screen + run.out, f"the access code was shown; {run}")
        expect(word in (run.config / "credentials.conf").read_text(), "it stored another access code")


def secret_interrupted(start):
    with start(*add("interrupted")) as run:
        run.until(CODE).type("half\x03").end(130)
        expect(b"half" not in run.screen + run.err + run.out, f"the access code was shown; {run}")
        expect(not (run.config / "profiles.d/interrupted.conf").exists(), "it saved a profile")
    with start(*add("late"), "--timeout=1500ms") as run:
        # from the question on: how long the start takes says nothing. A command that hangs is given up after 6 s.
        run.until(CODE)
        begin = time.monotonic()
        run.end(124)
        took = time.monotonic() - begin
        expect(took < 5, f"--timeout waited for the answer: {took:.1f} s")


def secret_interrupted_at_once(start):
    """Ctrl+C at the moment in which the echo is switched off."""
    with tempfile.TemporaryDirectory() as directory:
        slow = Path(directory) / "stty"
        real = shutil.which("stty")
        # the tool leads the session here, unlike in a shell: that the end of it hangs up must not hide anything
        slow.write_text(f'#!/bin/sh\ntrap "" HUP\n[ "$1" != -echo ] || {{ kill -INT $PPID; sleep 0.5; }}\nexec {real} "$@"\n')
        slow.chmod(0o755)
        with start(*add("early"), extra={"PATH": f"{directory}:{os.environ['PATH']}"}) as run:
            run.end(130)
            # whatever the tool has left behind
            time.sleep(1)
            run.end(130)


def watch_left(how):
    def check(start):
        with start("status", "--watch", "--demo=benchy", stdout="terminal", extra={"TERM": "xterm-256color"}) as run:
            run.until(b"layer").until(b"Filament")
            how(run)
            run.end(0)
            expect(run.err == b"", f"something on stderr; {run}")
            expect(HIDES not in run.screen or run.screen.rfind(LEAVES) > run.screen.rfind(HIDES), "the cursor stays hidden")
            for mode in (b"\x1b[?1049h", b"\x1b[?1000h", b"\x1b[?1003h"):
                expect(mode not in run.screen, f"it switches on {mode!r}")
            expect(run.screen.endswith(b"\n"), f"the shell prompt would not start on a new line; {run}")

    return check


def watch_piped(start):
    with start("status", "--watch=200ms", "--demo=benchy", "--demo-speed=20", "--json") as run:
        while run.out.count(b"\n") < 3:
            run.until(b"\n" if not run.out else run.out[-1:], "out")
            expect(time.monotonic() < run.deadline, f"fewer than 3 lines within {LIMIT} s; {run}")
            run._pump(0.1)
        run.type("\x03").end(130)
        for line in run.out.decode().splitlines():
            expect(json.loads(line)["kind"] == "Status", f"wrong document {line[:80]}")
        # the terminal itself echoes the key
        expect(re.fullmatch(rb"(\^C)?", run.screen) and run.err == b"", f"something besides the documents; {run}")


def progress(start):
    video = ("files", "download", "/timelapse/video_2025-12-30_18-04-11.mp4", "--to", "-", "--demo=idle")
    with start(*video, stderr="terminal") as run:
        run.end(0)
        expect(len(run.out) == 900_000, f"{len(run.out)} bytes on stdout; {run}")
        expect(b" of 900.0 kB" in run.screen and run.screen.endswith(b"\r\x1b[K"), f"no progress, or it stays; {run}")
    with start(*video) as run:
        run.end(0)
        expect(len(run.out) == 900_000 and run.err == b"" and run.screen == b"", f"something besides the file; {run}")


def recording_left(start):
    with tempfile.TemporaryDirectory() as directory:
        file = Path(directory) / "all.jsonl"
        with start("mqtt", "dump", "--record", str(file), "--demo=idle") as run:
            run.until(b"recording to", where="err")
            while file.read_text().count("\n") < 5:
                expect(time.monotonic() < run.deadline, f"nothing is recorded; {run}")
                run._pump(0.1)
            run.type("\x03").end(130)
            expect(run.out == b"", f"something on stdout; {run}")
        lines = [json.loads(line) for line in file.read_text().splitlines()]
        expect(lines[0]["dir"] == "meta" and lines[0]["redacted"], "not a recording that is redacted")


def setup_left(start):
    with start("setup", stdout="terminal") as run:
        run.until(b"Address of the printer").type("\x03").end(130)
        expect(run.err == b"" and not run.config.exists(), f"it saved something, or an error; {run}")


CHECKS = {
    "stdout holds one document and nothing else": data_only,
    "yes or no is asked on the terminal": confirm("yes-no", (b"[y/N]", "y")),
    "a typed word is asked on the terminal": stop,
    "a checklist is asked on the terminal": confirm(
        "checklist", (b"1/2 The plate is empty", "y"), (b"2/2 The door is closed", "y"), (b"Do nothing? [y/N]", "y")
    ),
    "a no, an empty line and Ctrl+D decline": declined,
    "nobody to ask: exit 7, stdin untouched": nobody_to_ask,
    "an access code is not shown": secret,
    "the echo is back after Ctrl+C and --timeout": secret_interrupted,
    "the echo is back after a Ctrl+C right before the question": secret_interrupted_at_once,
    "setup asks on the terminal, and Ctrl+C leaves nothing behind": setup_left,
    "mqtt dump --record: Ctrl+C leaves a whole file": recording_left,
    "status --watch: q leaves, the terminal is restored": watch_left(lambda run: run.type("q")),
    "status --watch: Ctrl+C leaves, the terminal is restored": watch_left(lambda run: run.type("\x03")),
    "status --watch: SIGINT leaves, the terminal is restored": watch_left(lambda run: run.process.send_signal(signal.SIGINT)),
    "status --watch --json in a pipe": watch_piped,
    "the progress of a download is on stderr, if that is a terminal": progress,
}


if __name__ == "__main__":
    sys.exit(main(__doc__.splitlines()[0], CHECKS))
