#!/usr/bin/env python3
"""Uses the dashboard of the packaged tool in a pseudo-terminal, with a simulated printer (docs/design/30-tui.md 6.9).

It is read as a person would: a terminal emulator turns the output into rows of text. Whatever ends the dashboard, the
terminal is as it was before.

Usage: scripts/smoke-pty.py [--jar <bambu.jar> | --bin <bambu>]
Without an argument it builds dist/bambu.jar first. Needs the packages of scripts/requirements.txt.
"""

import fcntl
import json
import re
import signal
import struct
import sys
import tempfile
import termios
import time
from pathlib import Path

import pyte

from pty_run import HIDES, LEAVES, LIMIT, Run, expect, main

ENTERS_SCREEN = b"\x1b[?1049h"
LEAVES_SCREEN = b"\x1b[?1049l"
WHAT_ARE_YOU = b"\x1b[c"

# questions to the terminal and keyboard modes, which pyte 0.8.2 fails on; what draws is none of these
UNKNOWN = re.compile(rb"\x1b\[[<=>][0-9;:]*[@-~]|\x1b\[\?[0-9;]*(?:\$p|[@-gi-km-~])")
UNFINISHED = re.compile(rb"\x1b(?:\[[0-9;:<=>?$]*)?$")


class Dashboard(Run):
    """`bambu tui` in a terminal of `size`, rows first."""

    def __init__(self, command, env, size=(36, 120), cwd=None):
        env = env | {"TERM": "xterm-256color"}
        super().__init__(command, env, size=size, stdout="terminal", stderr="terminal", cwd=cwd)
        self.emulator = pyte.Screen(size[1], size[0])
        self.stream = pyte.ByteStream(self.emulator)
        self.read = 0

    def text(self):
        """The rows of the screen; once the dashboard has left it, as they were last."""
        new = UNFINISHED.sub(b"", self.screen.partition(LEAVES_SCREEN)[0][self.read :])
        self.read += len(new)
        self.stream.feed(UNKNOWN.sub(b"", new))
        return "\n".join(self.emulator.display)

    def shows(self, *texts):
        """Waits until all of `texts` are on the screen at the same time."""
        return self.once(lambda text: all(wanted in text for wanted in texts), f"{texts} on the screen")

    def once(self, holds, what):
        while not holds(self.text()):
            expect(time.monotonic() < self.deadline, f"no {what} within {LIMIT} s; {self}")
            expect(self.process.poll() is None or self._pump(0), f"it ended without {what}; {self}")
            self._pump(0.1)
        return self

    def layer(self):
        found = re.search(r"Layer +(\d+) */ *\d+", self.text())
        return int(found.group(1)) if found else 0

    def resize(self, rows, columns):
        self.emulator.resize(rows, columns)
        fcntl.ioctl(self.master, termios.TIOCSWINSZ, struct.pack("HHHH", rows, columns, 0, 0))

    def left(self, code):
        """Waits for the end and checks that the terminal is out of every mode that the dashboard has used."""
        self.end(code)
        expect(ENTERS_SCREEN in self.screen, f"it did not use a screen of its own; {self}")
        expect(self.screen.rfind(LEAVES_SCREEN) > self.screen.rfind(ENTERS_SCREEN), f"its screen is still there; {self}")
        expect(self.screen.rfind(LEAVES) > self.screen.rfind(HIDES), f"the cursor stays hidden; {self}")
        # JLine asks as well unless `Wiring` stops it, and now and then that closes the dashboard at once
        expect(self.screen.count(WHAT_ARE_YOU) == 1, f"the terminal was not asked once what it can do; {self}")
        for mode in (1000, 1002, 1003, 1006, 2004):
            on, off = f"\x1b[?{mode}h".encode(), f"\x1b[?{mode}l".encode()
            expect(self.screen.rfind(off) >= self.screen.rfind(on), f"mode {mode} stays on; {self}")

    def __str__(self):
        rows = "\n".join(row.rstrip() for row in self.text().splitlines()).rstrip()
        return f"exit code {self.process.poll()}, screen\n{rows}\n{self.screen[-200:]!r}"


def follow(start):
    with start("tui", "--demo=benchy", "--demo-speed=60", "--no-splash") as run:
        run.shows("RUNNING", "benchy", "220 °C")
        first = run.layer()
        expect(first > 0, f"no layer; {run}")
        run.once(lambda _: run.layer() > first, f"layer after {first}")

        run.type("p").shows("PAUSED", "p resume")
        run.type("p").shows("RUNNING", "p pause")

        run.type("X").shows('Stop "benchy"', "Type stop to confirm:")
        run.type("sto\r").shows("to confirm: sto")
        run.type("\x1b").once(lambda text: "to confirm" not in text, "way back from the question")
        expect("RUNNING" in run.text(), f"a no has stopped the print; {run}")
        run.type("X").shows("to confirm:").type("stop\r").shows("FAILED")
        expect("to confirm" not in run.text(), f"the question is still there; {run}")

        run.type("?").shows("Sent from here", "bambu pause", "bambu resume", "bambu stop -y")
        run.type("?").once(lambda text: "Sent from here" not in text, "way back from the help")
        run.type("q").left(0)


def quit_while_printing(start):
    with start("tui", "--demo=benchy") as run:
        run.shows("RUNNING").type("q").shows("the print goes on").left(0)


def monitor(start):
    with start("tui", "--demo=monitor-only", "--motion=off", size=(24, 80)) as run:
        run.shows("monitor only: Developer Mode is off", "read-only")
        run.type("X").shows("cannot stop: Developer Mode is off")
        run.type("\x03").left(0)


def resized(start):
    with start("tui", "--demo=idle") as run:
        # wide enough for the names of all tabs
        run.shows("IDLE", "3 Temps")
        run.resize(24, 80)
        run.once(lambda text: "3 Temps" not in text and "IDLE" in text and "q quit" in text, "small layout")
        run.type("q").left(0)


def printed(start):
    """The file is unzipped and its picture decoded, which a native image could fail at."""
    right = "\x1b[C"
    with start("tui", "--demo=idle", "--no-splash", "--screen=files") as run:
        # the files can be listed before the first report is there, and nothing starts without one
        run.shows("IDLE", "benchy.gcode.3mf", "bracket.3mf")
        run.type("\r").shows("choose a spool for filament 1", "The build plate is empty")
        run.type(right).shows("choose a spool for filament 3").type("\r" + right).shows("things to make sure of")
        # enter leads to what is still to be ticked
        run.type("\r").shows("space ticks").type(" ").shows("one more thing").type("\r").shows("space ticks")
        run.type(" ").shows("ready: enter starts the print").type("\r").shows("PREPARING", "benchy")
        run.type("?").shows("bambu print sd:/benchy.gcode.3mf --ams-map").type("?").type("q").left(0)


def logged(start):
    """The time zone and the names of days come from tables that a native image could lack."""
    with tempfile.TemporaryDirectory() as folder:
        with start("tui", "--demo=idle", "--no-splash", "--screen=log", size=(24, 80), cwd=folder) as run:
            run.shows("connected", "newest first")
            run.type("/").shows("enter keep").type("connected\r").shows('with "connected"')
            run.type("e").shows("saved 1 entry").type("q").left(0)
        saved = [json.loads(line) for file in Path(folder).iterdir() for line in file.read_text().splitlines()]
        expect([entry["text"] for entry in saved] == ["connected"], f"saved: {saved}")


def terminated(start):
    # Glyphora takes SIGINT for the key Ctrl+C
    for number, code in (signal.SIGTERM, 143), (signal.SIGINT, 0):
        with start("tui", "--demo=idle") as run:
            run.shows("IDLE").process.send_signal(number)
            run.left(code)


CHECKS = {
    "it follows a print, p pauses, X asks for the word stop, q leaves": follow,
    "q while it prints says that the print goes on": quit_while_printing,
    "monitor-only at 80x24, Ctrl+C leaves": monitor,
    "a terminal that changes its size": resized,
    "enter prints a file of the card": printed,
    "the log is searched and saved": logged,
    "SIGTERM and SIGINT leave the terminal as it was": terminated,
}


if __name__ == "__main__":
    sys.exit(main(__doc__.splitlines()[0], CHECKS, Dashboard))
