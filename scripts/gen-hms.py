#!/usr/bin/env python3
"""Regenerate core/resources/io/worxbend/bambu/core/hms/hms_en.json, the fault texts shown by the tool.

Development time only. The texts come from the public endpoint that Bambu Studio uses. Nothing about a real printer is
sent: `d` is the three-character serial prefix that all printers of one model share. The tool itself never calls it.

usage: scripts/gen-hms.py [--from DIR] [--out FILE]
  --from DIR   read DIR/<prefix>.json (saved replies) instead of the network
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import urllib.request
from collections import Counter
from pathlib import Path

ENDPOINT = "https://e.bambulab.com/query.php?lang=en&d={prefix}"
OUT = Path(__file__).resolve().parent.parent / "core/resources/io/worxbend/bambu/core/hms/hms_en.json"

A1_MINI = "030"
# X1C, X1E, A1, P1P, P1S, P2S, H2S, H2D: the models whose texts decide what "generic" means
OTHERS = ["00M", "03W", "039", "01S", "01P", "22E", "093", "094"]

# output section -> (key in the reply, length of a code)
SECTIONS = {"hms": ("device_hms", 16), "error": ("device_error", 8)}


def fetch(prefix: str, saved: Path | None) -> dict:
    if saved:
        reply = json.loads((saved / f"{prefix}.json").read_text(encoding="utf-8"))
    else:
        request = urllib.request.Request(ENDPOINT.format(prefix=prefix), headers={"User-Agent": "gen-hms"})
        with urllib.request.urlopen(request, timeout=60) as response:
            reply = json.load(response)
    if reply.get("result") != 0:
        sys.exit(f"{prefix}: the endpoint answered result={reply.get('result')}")
    return reply["data"]


def texts(data: dict, section: str) -> dict[str, str]:
    key, length = SECTIONS[section]
    found = {}
    for entry in data[key]["en"]:
        code, text = entry["ecode"].upper(), re.sub(r"\s+", " ", entry["intro"]).strip()
        if not re.fullmatch(rf"[0-9A-F]{{{length}}}", code):
            sys.exit(f"{key}: unexpected code {code!r}")
        if text:
            found[code] = text
    return found


def generic(models: list[dict[str, str]]) -> dict[str, str]:
    """The most common text of every code; on a tie the first model wins, and that is the A1 mini."""
    return {
        code: Counter(m[code] for m in models if code in m).most_common(1)[0][0]
        for code in sorted(set().union(*models))
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Regenerate the bundled fault texts.")
    parser.add_argument("--from", dest="saved", type=Path, help="directory with saved replies, <prefix>.json")
    parser.add_argument("--out", type=Path, default=OUT)
    args = parser.parse_args()

    replies = [fetch(prefix, args.saved) for prefix in [A1_MINI, *OTHERS]]
    result: dict = {
        "source": "scripts/gen-hms.py, from https://e.bambulab.com/query.php; texts by Bambu Lab",
        "version": replies[0]["device_hms"]["ver"],
        "generic": {},
        "A1MINI": {},
    }
    for section in SECTIONS:
        models = [texts(reply, section) for reply in replies]
        common = generic(models)
        result["generic"][section] = common
        result["A1MINI"][section] = {c: t for c, t in sorted(models[0].items()) if common[c] != t}
        print(f"{section}: {len(common)} codes, {len(result['A1MINI'][section])} A1 mini texts", file=sys.stderr)

    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
