"""The tool in a pseudo-terminal: what `pty-contract.py` and `smoke-pty.py` have in common."""

import argparse
import fcntl
import itertools
import multiprocessing
import os
import pty
import select
import signal
import struct
import subprocess
import tempfile
import termios
import time
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIMIT = 60
# as many as a CI runner has cores
AT_A_TIME = 4
LEAVES = b"\x1b[?25h"
HIDES = b"\x1b[?25l"


class Failed(Exception):
    pass


def expect(condition, message):
    if not condition:
        raise Failed(message)


class Run:
    """One process whose controlling terminal, if it has one, is a new pseudo-terminal."""

    def __init__(self, command, env, size=(30, 100), terminal=True, stdin="terminal", stdout="pipe", stderr="pipe",
                 cwd=None):
        self.screen, self.out, self.err = b"", b"", b""
        self.master, self.slave = pty.openpty()
        fcntl.ioctl(self.slave, termios.TIOCSWINSZ, struct.pack("HHHH", *size, 0, 0))
        self.settings = termios.tcgetattr(self.slave)
        self.config = Path(env["XDG_CONFIG_HOME"]) / "bambu-a1-mini-ctl"
        # both ends of the pipe stay open here, so what the process leaves unread can be read afterwards
        self.unread, feed = os.pipe()
        os.write(feed, b"y\nstop\n")
        os.close(feed)
        slave = self.slave

        def attach():
            # a background job of a shell ignores SIGINT, and the JVM would inherit that
            signal.signal(signal.SIGINT, signal.SIG_DFL)
            if terminal:
                fcntl.ioctl(slave, termios.TIOCSCTTY, 0)

        self.process = subprocess.Popen(
            command,
            stdin=slave if stdin == "terminal" else self.unread,
            stdout=slave if stdout == "terminal" else subprocess.PIPE,
            stderr=slave if stderr == "terminal" else subprocess.PIPE,
            env=env,
            cwd=cwd,
            start_new_session=True,
            preexec_fn=attach,
        )
        self.deadline = time.monotonic() + LIMIT

    def _pump(self, wait):
        pipes = {self.master: "screen"}
        for name in ("stdout", "stderr"):
            stream = getattr(self.process, name)
            if stream and not stream.closed:
                pipes[stream.fileno()] = "out" if name == "stdout" else "err"
        ready, _, _ = select.select(list(pipes), [], [], wait)
        for fd in ready:
            data = os.read(fd, 65536)
            if data:
                setattr(self, pipes[fd], getattr(self, pipes[fd]) + data)
            else:
                (self.process.stdout if pipes[fd] == "out" else self.process.stderr).close()
        return bool(ready)

    def until(self, text, where="screen"):
        while text not in getattr(self, where):
            expect(time.monotonic() < self.deadline, f"no {text!r} on {where} within {LIMIT} s; {self}")
            expect(self.process.poll() is None or self._pump(0), f"it ended without {text!r} on {where}; {self}")
            self._pump(0.1)
        return self

    def type(self, text):
        os.write(self.master, text.encode())
        return self

    def echo(self):
        return bool(termios.tcgetattr(self.slave)[3] & termios.ECHO)

    def end(self, code):
        """Waits for the exit code and checks that the terminal has the settings it had."""
        while self.process.poll() is None:
            expect(time.monotonic() < self.deadline, f"still running after {LIMIT} s; {self}")
            self._pump(0.1)
        while self._pump(0.1):
            pass
        actual = self.process.returncode
        # a JVM that ends by a signal exits with 128 + its number, a native binary may be killed by it
        actual = 128 - actual if actual < 0 else actual
        expect(actual == code, f"exit code {actual}, expected {code}; {self}")
        expect(termios.tcgetattr(self.slave) == self.settings, "the terminal settings are not restored")
        return self

    def left_on_stdin(self):
        return os.read(self.unread, 100)

    def close(self):
        if self.process.poll() is None:
            os.killpg(self.process.pid, signal.SIGKILL)
        self.process.wait()
        for stream in (self.process.stdout, self.process.stderr):
            if stream:
                stream.close()
        for fd in (self.master, self.slave, self.unread):
            os.close(fd)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def __str__(self):
        return f"screen {self.screen[-300:]!r}, stdout {self.out[-300:]!r}, stderr {self.err[-300:]!r}"


def attempt(check, tool, kind):
    """Runs one check in a home of its own and returns what is wrong, if anything is."""
    with tempfile.TemporaryDirectory() as home:
        env = {key: value for key, value in os.environ.items() if key != "CI" and not key.startswith("BAMBU_")}
        # never the user's own settings or keyring
        env |= {f"XDG_{kind}_HOME": f"{home}/{kind.lower()}" for kind in ("CONFIG", "STATE", "DATA", "CACHE")}
        env["DBUS_SESSION_BUS_ADDRESS"] = ""
        # on a busy machine Glyphora takes an arrow for esc after 50 ms (30-tui section 7); that is not what is checked
        env["GLYPHORA_ESCAPE_DELAY"] = "1000"

        def start(*arguments, extra=None, **options):
            return kind([*tool, *arguments], env | (extra or {}), **options)

        try:
            check(start)
            return None
        except Failed as error:
            return str(error)


def main(description, checks, kind=Run):
    """Runs `checks`, functions by what they check, which get a function that starts the tool as a `kind`."""
    parser = argparse.ArgumentParser(description=description)
    which = parser.add_mutually_exclusive_group()
    which.add_argument("--jar", type=Path)
    which.add_argument("--bin", type=Path)
    options = parser.parse_args()
    if options.bin:
        tool = [str(options.bin.resolve())]
    else:
        jar = options.jar or ROOT / "dist/bambu.jar"
        if not options.jar:
            subprocess.run(["./mill", "desktop.writeAssembly"], cwd=ROOT, check=True, stdout=subprocess.DEVNULL)
        tool = ["java", "--enable-native-access=ALL-UNNAMED", "-jar", str(jar.resolve())]

    failed = 0
    # processes, not threads: Popen runs `attach` in a copy of the process that starts it. They are forked, so they
    # know the checks already; those are too much for `pickle`.
    global _checks
    _checks = checks
    with ProcessPoolExecutor(AT_A_TIME, mp_context=multiprocessing.get_context("fork")) as pool:
        results = pool.map(_named, checks, itertools.repeat(tool), itertools.repeat(kind))
        for name, problem in zip(checks, results):
            if problem is None:
                print(f"ok   {name}", flush=True)
            else:
                failed += 1
                print(f"FAIL {name}\n     {problem}", flush=True)
    return 1 if failed else 0


_checks = {}


def _named(name, tool, kind):
    return attempt(_checks[name], tool, kind)
