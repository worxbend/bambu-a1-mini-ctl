#!/usr/bin/env python3
"""Runs the examples of the README, the guide, the pages for developers and the first page of the website.

Usage: scripts/check-examples.py --jar <bambu.jar> | --bin <bambu>

- A block with a prompt ('$ bambu status --demo') is run line by line, and must print what is shown. A line '...' stands
  for any lines; times of day, seconds and tenths of a degree may differ.
- A block that begins with '#!' is run as a script beside a simulated printer, and must end with 0.
- Of all other commands the options and arguments are checked, by adding '--help'.

Nothing here can reach a printer: the settings are empty, and the examples name a simulated one.
"""
import html
import os
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PAGES = [ROOT / "README.md", *sorted((ROOT / "docs/guide").glob("*.md")), *sorted((ROOT / "docs/develop").glob("*.md")),
         ROOT / "site/home.html"]
# in a transcript, a value may have moved on between two runs
ATTEMPTS = 3
# what an example calls beside bambu, and what must not happen for real
STUBS = ("notify-send",)
MARK = "\x01"


def before_noon():
    """A time zone where it is about ten: a print that ends after midnight is shown with the day, unlike in the guide."""
    ahead = max(10 - time.gmtime().tm_hour, -12)
    # the names count the other way
    return f"Etc/GMT{-ahead:+d}" if ahead else "Etc/GMT"


def blocks(page):
    """The blocks of code of a page, and its text without them."""
    text = page.read_text(encoding="utf-8")
    if page.suffix == ".html":
        text = text.replace("$$", "$")
        found = re.findall(r"(?s)<pre[^>]*><code>(.*?)</code></pre>", text)
        rest = re.sub(r"(?s)<pre.*?</pre>", "", text)
        spans = re.findall(r"<code>(.*?)</code>", rest)
        clean = [html.unescape(re.sub(r"<[^>]+>", "", block)) for block in found]
        return clean, [html.unescape(span) for span in spans]
    found = re.findall(r"(?ms)^```[^\n]*\n(.*?)^```", text)
    rest = re.sub(r"(?ms)^```.*?^```", "", text)
    return found, [re.sub(r"\s+", " ", span) for span in re.findall(r"`([^`]+)`", rest)]


def calls(line):
    """The arguments of every call of bambu in a line of shell."""
    try:
        lexer = shlex.shlex(line, posix=True, punctuation_chars=True)
        lexer.whitespace_split = True
        words = list(lexer)
    except ValueError:
        return []
    found, call = [], []
    for word in [*words, ";"]:
        if not re.fullmatch(r"[();<>|&]+", word):
            call.append(word)
            continue
        while call and re.match(r"[A-Z_]+=", call[0]):
            call.pop(0)
        if call[:2] == ["java", "-jar"]:
            call = ["bambu", *call[3:]]
        if call[:1] == ["bambu"] and len(call) > 1:
            found.append(call[1:])
        # what follows is the name of a file
        call = ["file"] if re.search("[<>]", word) else []
    return found


def transcript(block):
    """Commands with the output that is shown for them."""
    steps = []
    for line in block.rstrip("\n").split("\n"):
        if line.startswith("$ "):
            steps.append((line[2:], []))
        elif steps and steps[-1][0].endswith("\\") and not steps[-1][1]:
            steps[-1] = (f"{steps[-1][0]}\n{line}", [])
        elif steps:
            steps[-1][1].append(line)
        else:
            return []
    return [(command, "\n".join(lines).strip("\n")) for command, lines in steps]


def pattern(shown):
    """What the output has to match."""
    parts = []
    for line in shown.split("\n"):
        if line.strip() == "...":
            parts.append(r"(?:.*\n)*?")
            continue
        quoted = re.escape(line.rstrip())
        quoted = re.sub(r"\d\d:\d\d", r"\\d\\d:\\d\\d", quoted)
        quoted = re.sub(r"(\d+)\\\.\d(?=\\ (?:/|°C))", r"\\d+\\.\\d", quoted)
        quoted = re.sub(r"\d+\\\.\d\\ s(?!\w)", r"\\d+\\.\\d\\ s", quoted)
        parts.append(quoted + r"[ \t]*\n")
    return "".join(parts)


class Runner:
    def __init__(self, tool, work):
        self.work = work
        programs = work / "bin"
        programs.mkdir()
        self.script(programs / "bambu", f'exec {shlex.join(tool)} "$@"')
        for stub in STUBS:
            self.script(programs / stub, "exit 0")
        self.environment = {
            "PATH": f"{programs}:{os.environ['PATH']}", "LANG": "C.UTF-8", "DBUS_SESSION_BUS_ADDRESS": "",
            "TZ": before_noon(),
            **{name: os.environ[name] for name in ("JAVA_HOME",) if name in os.environ},
        }

    @staticmethod
    def script(path, line):
        path.write_text(f"#!/bin/sh\n{line}\n")
        path.chmod(0o755)

    def run(self, command, home, **more):
        # Java takes the home directory from the system and not from HOME, so all four are needed
        own = {"HOME": str(home), "XDG_CONFIG_HOME": f"{home}/.config", "XDG_STATE_HOME": f"{home}/.local/state",
               "XDG_DATA_HOME": f"{home}/.local/share", "XDG_CACHE_HOME": f"{home}/.cache"}
        return subprocess.run(command, cwd=home, env={**self.environment, **own, **more}, text=True,
                              stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=300)

    def home(self):
        return Path(tempfile.mkdtemp(dir=self.work))

    def play(self, steps, home):
        """What is wrong with a transcript, or None."""
        text = "\n".join(f"{{ {command}\n}} 2>&1; code=$?; printf '\\n{MARK}\\n'; (exit $code)" for command, _ in steps)
        outputs = self.run(["bash", "-c", text], home).stdout.split(f"\n{MARK}\n")
        for (command, shown), printed in zip(steps, outputs):
            printed = printed.strip("\n")
            if not re.fullmatch(pattern(shown) if shown else "", printed + "\n" if printed else ""):
                return f"$ {command}\n--- shown\n{shown}\n--- printed\n{printed}"
        return None

    def page(self, page):
        """The transcripts and scripts of a page, in order and in one directory, as a reader would try them."""
        problems, count, home = [], 0, self.home()
        for block in blocks(page)[0]:
            if block.startswith("#!"):
                count += 1
                file = home / "example"
                file.write_text(block)
                file.chmod(0o755)
                result = self.run([str(file)], home, BAMBU_DEMO="benchy")
                if result.returncode != 0:
                    problems.append(f"the script ends with {result.returncode}:\n{block}--- printed\n{result.stdout}")
            elif steps := transcript(block):
                count += len(steps)
                for _ in range(ATTEMPTS):
                    problem = self.play(steps, home)
                    if problem is None:
                        break
                else:
                    problems.append(problem)
        return count, [f"{page.relative_to(ROOT)}: {problem}" for problem in problems]

    def parse(self, call):
        """Whether the tool knows these options and arguments. `help` needs no printer, so it runs as it is."""
        options = call.index("--") if "--" in call else len(call)
        asked = call if call[0] == "help" or "--help" in call else [*call[:options], "--help", *call[options:]]
        result = self.run(["bambu", *asked], self.work)
        return None if result.returncode == 0 else f"bambu {shlex.join(call)}\n{result.stdout}"


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ("--jar", "--bin"):
        sys.exit(__doc__.split("\n\n")[1])
    tool = Path(sys.argv[2]).resolve()
    if not tool.is_file():
        sys.exit(f"no such file: {tool}")
    single = {}
    for page in PAGES:
        code, spans = blocks(page)
        lines = [line for block in code if not transcript(block) and not block.startswith("#!")
                 and not re.search("[│┌╭]", block) for line in block.split("\n")]
        for line in lines + [span for span in spans if not re.search(r"<\w|…|\[", span)]:
            for call in calls(line):
                single.setdefault(tuple(call), page.relative_to(ROOT))
    work = Path(tempfile.mkdtemp())
    try:
        runner = Runner(["java", "-jar", str(tool)] if sys.argv[1] == "--jar" else [str(tool)], work)
        with ThreadPoolExecutor(min(4, len(os.sched_getaffinity(0)))) as pool:
            played = list(pool.map(runner.page, PAGES))
            parsed = list(pool.map(runner.parse, single))
    finally:
        shutil.rmtree(work, ignore_errors=True)
    problems = [problem for _, found in played for problem in found]
    problems += [f"{page}: {problem}" for page, problem in zip(single.values(), parsed) if problem]
    if problems:
        sys.exit("examples that do not work:\n\n" + "\n\n".join(problems))
    print(f"examples ok ({sum(count for count, _ in played)} run, {len(single)} more checked)")


if __name__ == "__main__":
    main()
