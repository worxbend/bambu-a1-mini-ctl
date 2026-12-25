#!/usr/bin/env python3
"""Compare the scala blocks of docs/design/10-architecture.md section 5 with the sources they were pasted into.

A `### 5.x` heading names one or more files in backticks; the scala blocks below it belong to those files in the same
order. A file name without a directory lives beside the first file of its heading.
"""

import argparse
import difflib
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
DOCUMENT = "docs/design/10-architecture.md"


def contract_blocks(text: str) -> list[tuple[str, str]]:
    """(source path, block) pairs in document order. Raises ValueError when headings and blocks do not line up."""
    section = re.search(r"^## 5\. .*?(?=^## )", text, re.MULTILINE | re.DOTALL)
    if section is None:
        raise ValueError("no section 5 found")
    pairs: list[tuple[str, str]] = []
    for part in re.split(r"^(?=### )", section.group(), flags=re.MULTILINE)[1:]:
        heading = part.splitlines()[0]
        names = re.findall(r"`([^`]+\.scala)`", heading)
        blocks = re.findall(r"^```scala\n(.*?)^```$", part, re.MULTILINE | re.DOTALL)
        if not names or len(names) != len(blocks):
            raise ValueError(f"'{heading}' names {len(names)} files but has {len(blocks)} scala blocks")
        directory = pathlib.PurePosixPath(names[0]).parent
        paths = [name if "/" in name else str(directory / name) for name in names]
        pairs.extend(zip(paths, blocks))
    if not pairs:
        raise ValueError("section 5 has no `### ` headings with scala blocks")
    return pairs


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--write", action="store_true", help="overwrite the sources with the blocks instead of comparing")
    arguments = parser.parse_args()

    try:
        pairs = contract_blocks((ROOT / DOCUMENT).read_text(encoding="utf-8"))
    except ValueError as error:
        print(f"{DOCUMENT}: {error}", file=sys.stderr)
        return 1

    different = 0
    for path, block in pairs:
        source = ROOT / path
        if arguments.write:
            source.parent.mkdir(parents=True, exist_ok=True)
            source.write_text(block, encoding="utf-8")
            continue
        code = source.read_text(encoding="utf-8") if source.is_file() else ""
        if code != block:
            different += 1
            sys.stderr.writelines(
                difflib.unified_diff(
                    block.splitlines(keepends=True),
                    code.splitlines(keepends=True),
                    fromfile=f"{DOCUMENT} section 5",
                    tofile=path if source.is_file() else f"{path} (missing)",
                )
            )
    print(f"{len(pairs)} contract files, {different} differ from {DOCUMENT} section 5")
    return 1 if different else 0


if __name__ == "__main__":
    sys.exit(main())
