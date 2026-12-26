#!/usr/bin/env python3
"""Makes the manual page bambu.1 from the help texts, which the tests hold to the tool.

Usage: scripts/build-man.py [<file>]        default: dist/bambu.1
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
HELP = ROOT / "cli/test/resources/fixtures/golden/help"
SITE = "https://worxbend.github.io/bambu-a1-mini-ctl/"


def read(name):
    return (HELP / f"{name}.txt").read_text(encoding="utf-8")


def plain(text):
    """Text that means nothing to roff. A plain '-' would become a hyphen, which nobody can copy into a shell."""
    text = text.replace("\\", "\\e").replace("-", "\\-")
    return f"\\&{text}" if text[:1] in (".", "'") else text


def commands():
    """All commands by their full names, in the order of the help."""
    entries = re.split(r"\n\n", read("root"))
    first = [name for block in entries if re.match(r"[A-Z& ]+\n", block)
             for name in re.findall(r"(?:^| {2,})([a-z]+) {2,}[A-Z]", block, re.M)]
    everything = {file.stem for file in HELP.glob("*.txt")}
    ordered = [name for top in first for name in [top, *sorted(sub for sub in everything if sub.startswith(f"{top}-"))]]
    other = {"root", "root-72", "banner-256", "options", "topics", "topic-setup", "topic-safety", "topic-exit-codes"}
    if set(ordered) | other != everything:
        sys.exit(f"build-man.py: does not know what to do with {sorted(everything ^ (set(ordered) | other))}")
    return ordered


def entries(lines):
    """Rows of `  name   what it is`, where the second part may go on in the next lines."""
    rows = []
    for line in lines:
        row = re.match(r" {2,6}(\S.*?)(?: {3,}(\S.*)| {2}(\S.*))?$", line)
        if line.startswith(" " * 14) and rows:
            # `2,-,ext` is one word, which the help may break
            rows[-1][1] += ("" if rows[-1][1].endswith("-,") else " ") + line.strip()
        elif row:
            rows.append([row[1], row[2] or row[3] or ""])
    return "".join(f".TP\n.B {plain(name)}\n{plain(what)}\n" for name, what in rows)


def section(block):
    """A paragraph of a help text, or a list below its heading."""
    lines = block.split("\n")
    head = re.fullmatch(r"([A-Z][A-Za-z' ]+):", lines[0])
    if head:
        return f".PP\n.I {head[1]}\n{entries(lines[1:])}"
    if re.match(r"(Safety|Exit codes): ", lines[0]):
        # one below the other; a line ends where there would be a dot between two facts
        parts = re.split(r"\n(?=\S)", block)
        return "".join(f".PP\n.IR {name.replace(' ', chr(92) + ' ')} :\n{plain(' · '.join(map(str.strip, text.splitlines())))}\n"
                       for name, text in (part.split(":", 1) for part in parts))
    return f".PP\n{plain(' '.join(block.split()))}\n"


def command(name):
    usage, *blocks = re.sub(r"\n+Global options such as .*\n$", "", read(name)).split("\n\n")
    synopsis = usage.removeprefix("Usage: ")
    title = re.match(r"bambu [a-z -]*[a-z](?= |$)", synopsis)[0]
    return f".SS {plain(title)}\n.B {plain(synopsis)}\n" + "".join(map(section, blocks))


def main():
    version = re.search(r'val project *= *"(.*)"', (ROOT / "build.mill").read_text(encoding="utf-8"))[1]
    options = read("options").split("\n\n", 1)[1].rstrip("\n").split("\n\n")
    codes, note = read("topic-exit-codes").rstrip("\n").split("\n\n")
    statuses = "".join(f".TP\n.B {code}\n{plain(what)}\n"
                       for code, what in re.findall(r"(?m)^ *(\d+)  \S+ +(.*)$", codes))
    page = f""".\\" Made by scripts/build-man.py from the help texts.
.TH BAMBU 1 "" "bambu {version}" "User commands"
.SH NAME
bambu \\- local control for the Bambu Lab A1 mini
.SH SYNOPSIS
.B bambu
[\\fIOPTIONS\\fR] \\fIcommand\\fR [\\fIARGS\\fR]
.SH DESCRIPTION
.B bambu
watches and controls a Bambu Lab A1 mini over the local network, without the cloud.
It has been tested only with a simulated printer so far.
.PP
.B bambu \\-\\-demo
with any command uses that simulated printer.
.B bambu setup
sets up a real one.
.SH COMMANDS
{"".join(map(command, commands()))}.SH GLOBAL OPTIONS
They are accepted before or after the command.
{"".join(map(section, options))}.SH EXIT STATUS
{statuses}.PP
{plain(' '.join(note.split()))}
.SH SEE ALSO
{SITE}docs/
"""
    target = Path(sys.argv[1] if len(sys.argv) > 1 else ROOT / "dist/bambu.1")
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(page, encoding="utf-8")
    print(target)


if __name__ == "__main__":
    main()
