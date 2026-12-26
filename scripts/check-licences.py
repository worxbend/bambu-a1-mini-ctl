#!/usr/bin/env python3
"""Compare THIRD-PARTY-LICENSES/README.md with what the build puts into a release archive.

usage: scripts/check-licences.py --jvm | --native

It fails if a library on the run classpath has no row, if a row names another version or a library that is gone, if a
text is missing or named nowhere, and if a licence or notice that lies in a jar differs from the copy here. It also
fails if a jar is not the one whose SHA-256 is in scripts/library-checksums.txt: a repository vouches for its files only
with checksums that come from the same place. --native also compares the texts of GraalVM with those of the distribution
that builds the binary (Mill downloads it).
"""

from __future__ import annotations

import hashlib
import json
import pathlib
import re
import subprocess
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
TEXTS = ROOT / "THIRD-PARTY-LICENSES"
INDEX = TEXTS / "README.md"
CHECKSUMS = ROOT / "scripts" / "library-checksums.txt"
GRAALVM = "GraalVM Community Edition"
# where jars keep the terms of what they contain
TERMS = re.compile(r"(META-INF/)?((LICEN[CS]E|NOTICE|COPYING)([._-][^/]*)?|about\.html)", re.IGNORECASE)

problems: list[str] = []


def show(task: str):
    command = ["./mill", "--ticker", "false", "show", task]
    return json.loads(subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, check=True).stdout)


def path_of(ref: str) -> pathlib.Path:
    return pathlib.Path(re.sub(r"^q?ref:v\d+:[0-9a-f]+:", "", ref))


def rows() -> dict[str, tuple[str, list[pathlib.Path]]]:
    """Component -> version and texts, from the tables whose first cell is in backquotes."""
    found = {}
    for line in INDEX.read_text().splitlines():
        cells = [cell.strip() for cell in line.strip("|").split("|")]
        name = re.match(r"`([^`]+)`", cells[0]) if line.startswith("|") else None
        if name:
            if name[1] in found:
                problems.append(f"{name[1]} has two rows")
            found[name[1]] = (cells[1], [TEXTS / link for link in re.findall(r"\]\(([^)]+)\)", cells[3])])
    return found


def check_files() -> None:
    linked = {TEXTS / link for link in re.findall(r"\]\((?!https:)([^)]+)\)", INDEX.read_text())}
    for path in sorted(linked):
        if not (any(path.iterdir()) if path.is_dir() else path.is_file() and path.stat().st_size):
            problems.append(f"the index names {path.relative_to(TEXTS)}, which is missing or empty")
    for path in sorted(TEXTS.rglob("*")):
        if path.is_file() and path != INDEX and not linked & {path, *path.parents}:
            problems.append(f"the index does not name {path.relative_to(TEXTS)}")


def check_libraries(module: str, index: dict[str, tuple[str, list[pathlib.Path]]]) -> int:
    jars = {}
    lines = [line.split() for line in CHECKSUMS.read_text().splitlines() if not line.startswith("#")]
    known = {name: digest for digest, name in lines}
    for path in map(path_of, show(f"{module}.runClasspath")):
        if path.suffix == ".jar":
            # <repository>/maven2/<group>/<artifact>/<version>/<file>
            if "maven2" not in path.parts:
                sys.exit(f"check-licences.py: {path} is not from a Maven repository, so nobody knows what it is")
            *group, artifact, version, _ = path.parts[path.parts.index("maven2") + 1 :]
            jars[f"{'.'.join(group)}:{artifact}"] = (version, path)
    if not jars:
        sys.exit(f"check-licences.py: there are no jars on the classpath of {module}")
    for name in sorted({name for name in index if ":" in name} - jars.keys()):
        problems.append(f"{name} has a row, but it is not on the classpath of {module}")
    for name in sorted(known.keys() - {path.name for _, path in jars.values()}):
        problems.append(f"{name} has a checksum, but it is not on the classpath of {module}")
    for name, (version, path) in sorted(jars.items()):
        if name not in index:
            problems.append(f"{name} {version} has no row")
            continue
        listed, texts = index[name]
        if listed != version:
            problems.append(f"{name} is {version}, but its row says {listed}")
        if not texts:
            problems.append(f"the row of {name} names no text")
        copies = [text.read_bytes() for text in texts if text.is_file()]
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if digest != known.get(path.name):
            problems.append(f"{digest}  {path.name} is not in {CHECKSUMS.relative_to(ROOT)}")
        with zipfile.ZipFile(path) as jar:
            for entry in filter(TERMS.fullmatch, jar.namelist()):
                if jar.read(entry) not in copies:
                    problems.append(f"{entry} in the jar of {name} is not among its texts")
    return len(jars)


def check_graalvm(index: dict[str, tuple[str, list[pathlib.Path]]]) -> None:
    home = path_of(show("native.javaHome"))
    version = re.search(r'^GRAALVM_VERSION="(.*)"$', (home / "release").read_text(), re.MULTILINE)
    listed = index[GRAALVM][0] if GRAALVM in index else "nothing"
    if version is None or version[1] != listed:
        problems.append(f"GraalVM is {version[1] if version else 'unknown'}, but its row says {listed}")
    ours = TEXTS / "graalvm"
    theirs = {ours / path.name: path for path in home.iterdir() if path.is_file() and "LICENSE" in path.name}
    # Every module has a directory; files of one name are the same there, else one of them differs from the copy.
    legal = [(ours / "legal" / path.name, path) for path in home.glob("legal/*/*")]
    for copy, path in [*theirs.items(), *legal]:
        if not copy.is_file() or copy.read_bytes() != path.read_bytes():
            problems.append(f"{copy.relative_to(TEXTS)} is not the same as {path.relative_to(home)} of GraalVM")
    for copy in sorted({path for path in ours.rglob("*") if path.is_file()} - theirs.keys() - dict(legal).keys()):
        problems.append(f"{copy.relative_to(TEXTS)} is not in GraalVM")
    if not theirs or not legal:
        problems.append(f"no licence texts found in {home.name}")


def main() -> None:
    if sys.argv[1:] not in (["--jvm"], ["--native"]):
        sys.exit("usage: scripts/check-licences.py --jvm | --native")
    native = sys.argv[1] == "--native"
    index = rows()
    check_files()
    count = check_libraries("native" if native else "desktop", index)
    if native:
        check_graalvm(index)
    for problem in problems:
        print(f"licences: {problem}", file=sys.stderr)
    if problems:
        sys.exit("licences: THIRD-PARTY-LICENSES/README.md says what to do")
    print(f"licences ok ({count} libraries{', GraalVM' if native else ''})")


if __name__ == "__main__":
    main()
