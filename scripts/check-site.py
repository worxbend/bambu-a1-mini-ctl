#!/usr/bin/env python3
"""Checks a built website: links, anchors, files, and what every page must have. It asks no other server.

Usage: scripts/check-site.py [<directory>]        default: dist/site
"""
import re
import sys
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urljoin, urlsplit

SITE = "https://worxbend.github.io/bambu-a1-mini-ctl/"
VOID = {"meta", "link", "img", "source", "br", "hr", "input", "base"}


class Document(HTMLParser):
    def __init__(self, text):
        super().__init__()
        self.links, self.loads, self.ids, self.problems = [], [], [], []
        self.levels, self.meta, self.open = [], {}, []
        self.title = ""
        self.feed(text)
        self.close()
        if self.open:
            self.problems.append(f"not closed: {self.open}")

    def handle_starttag(self, tag, attributes):
        values = dict(attributes)
        if tag not in VOID and self.svg() is None:
            self.open.append(tag)
        if "id" in values:
            self.ids.append(values["id"])
        if tag == "a":
            self.links.append(values.get("href"))
        if tag in ("img", "script", "iframe", "video", "audio") and values.get("src"):
            self.loads.append(values["src"])
        if tag == "link":
            self.loads.append(values["href"])
        if "srcset" in values:
            self.loads += [part.split()[0] for part in values["srcset"].split(",")]
        if tag == "img" and not values.get("alt"):
            self.problems.append(f"picture without a description: {values.get('src')}")
        if tag == "img" and not (values.get("width") and values.get("height")):
            self.problems.append(f"picture without a size: {values.get('src')}")
        if tag == "html" and not values.get("lang"):
            self.problems.append("no language")
        if tag == "meta":
            self.meta[values.get("name") or values.get("property")] = values.get("content")
        if "style" in values:
            self.problems.append(f"style attribute, which the content policy forbids: <{tag}>")
        if re.fullmatch("h[1-6]", tag):
            self.levels.append(int(tag[1]))

    def handle_startendtag(self, tag, attributes):
        self.handle_starttag(tag, attributes)
        if tag not in VOID and self.svg() is None:
            self.open.pop()

    def handle_endtag(self, tag):
        if self.svg() is not None and tag != "svg":
            return
        if not self.open or self.open.pop() != tag:
            self.problems.append(f"</{tag}> closes something else, in line {self.getpos()[0]}")

    def handle_data(self, data):
        if self.open and self.open[-1] == "title":
            self.title += data

    def svg(self):
        """Inside a drawing there is nothing to check."""
        return True if "svg" in self.open else None


def main():
    root = Path(sys.argv[1] if len(sys.argv) > 1 else Path(__file__).resolve().parent.parent / "dist/site").resolve()
    pages = {file: Document(file.read_text(encoding="utf-8")) for file in sorted(root.rglob("*.html"))}
    problems, links, used = [], 0, set()

    def find(base, address):
        """The file that the address leads to, or None if it is not one of the site."""
        url = urljoin(base, address)
        if not url.startswith(SITE):
            return None
        path = unquote(urlsplit(url).path).removeprefix(urlsplit(SITE).path)
        return root / path / "index.html" if path == "" or path.endswith("/") else root / path

    if root / "index.html" not in pages or root / "404.html" not in pages:
        problems.append(f"{root}: no index.html or no 404.html")
    titles = {}
    for file, page in pages.items():
        name = file.relative_to(root).as_posix()
        base = SITE + name.removesuffix("index.html")
        found = list(page.problems)
        for address in page.loads:
            target = find(base, address)
            if target is None:
                found.append(f"loads from another server: {address}")
            elif not target.is_file():
                found.append(f"missing file: {address}")
            else:
                used.add(target)
        for address in page.links:
            links += 1
            if not address:
                found.append("link without an address")
                continue
            target = find(base, address)
            if target is None:
                if not address.startswith("https://"):
                    found.append(f"not an address of this site, nor https: {address}")
                continue
            anchor = unquote(urlsplit(address).fragment)
            if not target.is_file():
                found.append(f"link that leads nowhere: {address}")
            elif anchor and anchor not in pages[target].ids:
                found.append(f"link to a heading that is not there: {address}")
            used.add(target)
        found += [f"id used twice: {id}" for id in sorted({id for id in page.ids if page.ids.count(id) > 1})]
        if page.levels.count(1) != 1:
            found.append(f"{page.levels.count(1)} headings of the first level")
        found += [f"heading level {after} follows {before}" for before, after in zip(page.levels, page.levels[1:])
                  if after > before + 1]
        found += [f"no {key}" for key in ("description", "viewport", "og:title", "og:description", "og:image", "og:url")
                  if not page.meta.get(key)]
        picture = find(base, page.meta.get("og:image") or "none")
        if picture is None or not picture.is_file():
            found.append("the picture for previews is missing")
        used.add(picture)
        if not page.title.strip():
            found.append("no title")
        elif page.title in titles:
            found.append(f"the same title as {titles[page.title]}")
        titles[page.title] = name
        problems += [f"{name}: {problem}" for problem in found]
    for sheet in root.rglob("*.css"):
        for address in re.findall(r"url\(\s*['\"]?([^)'\"]+)|@import\s+['\"]([^'\"]+)", sheet.read_text(encoding="utf-8")):
            problems.append(f"{sheet.name}: loads something: {address}")
    alone = {file for file in root.rglob("*") if file.is_file()} - used - {root / "404.html", root / "index.html"}
    problems += [f"nothing leads to {file.relative_to(root)}" for file in sorted(alone)]
    if problems:
        sys.exit("site:\n  " + "\n  ".join(problems))
    print(f"site ok ({len(pages)} pages, {links} links)")


if __name__ == "__main__":
    main()
