#!/usr/bin/env python3
"""Builds the website from site/, docs/guide/, docs/develop/, docs/assets/ and the help texts of the tool.

Usage: scripts/build-site.py [<directory>]        default: dist/site
Needs: pip install -r site/requirements.txt
"""
import html
import os
import re
import shutil
import sys
from pathlib import Path
from string import Template

from markdown_it import MarkdownIt

ROOT = Path(__file__).resolve().parent.parent
SITE = "https://worxbend.github.io/bambu-a1-mini-ctl/"
SOURCES = "https://github.com/worxbend/bambu-a1-mini-ctl"
HELP = ROOT / "cli/test/resources/fixtures/golden/help"

# By heading of the menu: Markdown file, address, name in the menu, description. In the order of the menu.
MENU = {
    "Start": [
        ("docs/guide/quick-start.md", "docs/quick-start/", "Quick start",
         "Build bambu and look at everything with a simulated printer, in a few minutes."),
        ("docs/guide/install.md", "docs/install/", "Installing",
         "Install bambu on Linux, with Java or as a native binary, and remove it again."),
        ("docs/guide/printer.md", "docs/printer/", "Your printer",
         "The first connection to a Bambu Lab A1 mini, and what LAN Only Mode and Developer Mode cost."),
    ],
    "Use": [
        ("docs/guide/watching.md", "docs/watching/", "Watching",
         "See what the printer does: once, or line by line while it prints."),
        ("docs/guide/controlling.md", "docs/controlling/", "Controlling",
         "Pause, stop, speed, temperatures and light, and what bambu asks before."),
        ("docs/guide/printing.md", "docs/printing/", "Files and printing",
         "Look into a sliced file, choose spools, upload it and start it; files on the SD card."),
        ("docs/guide/scripting.md", "docs/scripting/", "Scripts",
         "JSON, single values, exit codes, and scripts to copy."),
    ],
    "Look up": [
        ("docs/guide/commands.md", "docs/commands/", "Commands",
         "All commands of bambu in one table, and the options that go with every one."),
        (None, "docs/reference/", "All options",
         "The help of every bambu command, with all options and exit codes."),
        ("docs/guide/keys.md", "docs/keys/", "Keys",
         "Every key of the dashboard, screen by screen."),
        ("docs/guide/configuration.md", "docs/configuration/", "Settings",
         "The settings file of bambu, environment variables, several printers and the access code."),
        ("docs/guide/safety.md", "docs/safety/", "Safety",
         "When bambu asks, what it always refuses, and what it cannot know."),
        ("docs/guide/troubleshooting.md", "docs/troubleshooting/", "Troubleshooting",
         "What to do when bambu cannot reach the printer, or the printer refuses."),
    ],
    "Look inside": [
        ("docs/guide/architecture.md", "docs/architecture/", "How it works",
         "How bambu is built: one core with the safety checks, two faces, and a simulated printer."),
        ("docs/develop/architecture.md", "docs/develop/", "Tour of the code",
         "The modules of bambu, the way of a report and of a command, threads and tests."),
        ("docs/develop/simulator.md", "docs/develop/simulator/", "The simulator",
         "The simulated printer behind --demo and behind the tests."),
        ("docs/develop/extending.md", "docs/develop/extending/", "Adding things",
         "How to add a command, a screen, a scenario or a fixture."),
        ("docs/develop/updating.md", "docs/develop/updating/", "New versions",
         "How to take a new version of a library, a tool or an action."),
        ("docs/develop/release.md", "docs/develop/release/", "Releasing",
         "How a release of bambu will be made."),
    ],
}
GUIDES = [guide for guides in MENU.values() for guide in guides]
SCREENS = ("docs/guide/dashboard.md", "screens/", "Screens",
           "Pictures of every screen of the bambu dashboard, and which terminal it needs.")
ADDRESSES = {source: address for source, address, _, _ in [*GUIDES, SCREENS] if source}

# The files with the help texts, by heading; a file that is in neither list stops the build.
REFERENCE = {
    "Options of every command": ["options"],
    "Set up": ["setup", "doctor", "profile", "profile-add", "profile-list", "profile-use", "profile-show",
               "profile-set-code", "profile-trust", "profile-remove"],
    "Watch": ["tui", "status"],
    "Print": ["print", "inspect", "pause", "resume", "stop", "speed"],
    "Heat and light": ["temp", "temp-show", "temp-set", "temp-off", "light"],
    "Files": ["files", "files-ls", "files-upload", "files-download", "files-rm"],
    "The tool itself": ["config", "config-path", "config-view", "config-validate", "completion", "version", "help"],
    "For bug reports and tests": ["mqtt", "mqtt-dump", "mqtt-pushall", "sim", "sim-serve"],
    "Exit codes": ["topic-exit-codes"],
}
NOT_IN_REFERENCE = {"root", "root-72", "banner-256", "topics", "topic-setup", "topic-safety"}
SUBCOMMANDS = ("profile", "temp", "files", "config", "mqtt", "sim")


def slug(text):
    """The anchor that GitHub gives a heading."""
    return re.sub(r"[^\w\- ]", "", text.strip().lower()).replace(" ", "-")


def commented(code):
    """Escapes code and marks its comments."""
    return re.sub(r"(?m)(^|\s)(#\s.*)$", r"\1<span>\2</span>", html.escape(code, quote=False))


def block(code):
    # what begins with a prompt shows output as well, so there is nothing to copy
    copy = "" if re.search(r"(?m)(?:^\$ )|[│┌]", code) else " data-copy"
    return f'<pre tabindex="0"{copy}><code>{commented(code.rstrip())}</code></pre>\n'


def heading(level, anchor, inner, name):
    return (f'<h{level} id="{anchor}">{inner} <a class="anchor" href="#{anchor}" '
            f'aria-label="Link to: {html.escape(name)}">#</a></h{level}>\n')


class Page:
    """One Markdown file as HTML, with the links of the repository turned into those of the site."""

    def __init__(self, source, address):
        self.source, self.address = source, address
        self.root = "../" * address.count("/")
        self.contents = []
        self.anchors = set()
        text = (ROOT / source).read_text(encoding="utf-8")
        text = re.sub(r"<!-- site: include (\S+) -->", self.included, text)
        # notes for whoever edits the file
        text = re.sub(r"<!--.*?-->\n?", "", text, flags=re.S)
        parser = MarkdownIt("commonmark", {"html": False}).enable("table")
        self.tokens = parser.parse(text)
        self.title = self.tokens[1].content
        self.markdown = parser
        self.html = self.render()

    def included(self, match):
        return f"```\n{self.target(match[1]).read_text(encoding='utf-8')}```"

    def target(self, path):
        return Path(os.path.normpath(ROOT / self.source / ".." / path))

    def link(self, address):
        if address.startswith(SITE):
            return self.root + address.removeprefix(SITE)
        if re.match(r"[a-z]+:|#", address):
            return address
        path, _, anchor = address.partition("#")
        target = self.target(path)
        name = target.relative_to(ROOT).as_posix()
        anchor = f"#{anchor}" if anchor else ""
        if name in ADDRESSES:
            return self.root + ADDRESSES[name] + anchor
        if name.startswith("docs/assets/"):
            return f"{self.root}assets/{target.name}"
        return f"{SOURCES}/{'tree' if target.is_dir() else 'blob'}/main/{name}{anchor}"

    def picture(self, token):
        address = self.link(token.attrs["src"])
        width, height = re.search(r'viewBox="0 0 (\d+) (\d+)"',
                                  self.target(token.attrs["src"]).read_text(encoding="utf-8")).groups()
        return (f'<figure><a href="{address}"><img src="{address}" width="{width}" height="{height}" loading="lazy" '
                f'alt="{html.escape(token.content)}"></a></figure>\n')

    def inline(self, token):
        for child in token.children:
            if child.type == "link_open":
                child.attrs["href"] = self.link(child.attrs["href"])
            if child.type == "code_inline":
                # a line must not end between the dashes of an option and its name; a sentence may be broken in a table,
                # and a path on a small screen
                kind = (' class="long"' if child.content.count(" ") > 2
                        else ' class="path"' if len(child.content) > 26 else "")
                child.type, child.content = "html_inline", f"<code{kind}>" + re.sub(
                    r"(?<!\S)(-[^\s]+)", r'<span class="whole">\1</span>', html.escape(child.content, quote=False)) + "</code>"
        return self.markdown.renderer.render([token], self.markdown.options, {})

    def render(self):
        out, last, index = [], self.title, 0
        while index < len(self.tokens):
            token = self.tokens[index]
            following = self.tokens[index + 1] if index + 1 < len(self.tokens) else None
            if token.type == "heading_open":
                level, last = int(token.tag[1]), re.sub("`", "", following.content)
                anchor = slug(last)
                if anchor in self.anchors:
                    sys.exit(f"{self.source}: two headings are called '{last}'")
                self.anchors.add(anchor)
                if level == 1:
                    out.append(f"<h1>{self.inline(following)}</h1>\n")
                else:
                    out.append(heading(level, anchor, self.inline(following), last))
                if level == 2:
                    self.contents.append((anchor, last))
                index += 3
                continue
            if token.type == "paragraph_open" and [child.type for child in following.children] == ["image"]:
                out.append(self.picture(following.children[0]))
                index += 3
                continue
            if token.type == "fence":
                out.append(block(token.content))
            elif token.type == "table_open":
                out.append(f'<div class="table" tabindex="0" role="region" aria-label="Table: {html.escape(last)}">'
                           "<table>\n")
            elif token.type == "table_close":
                out.append("</table></div>\n")
            elif token.type == "inline":
                out.append(self.inline(token))
            else:
                out.append(self.markdown.renderer.render([token], self.markdown.options, {}))
            index += 1
        return "".join(out)


def reference():
    """The page with the help of all commands."""
    known = {name for names in REFERENCE.values() for name in names}
    found = {file.stem for file in HELP.glob("*.txt")} - NOT_IN_REFERENCE
    if known != found:
        sys.exit(f"build-site.py: REFERENCE does not fit {HELP.relative_to(ROOT)}: {sorted(known ^ found)}")
    start = ("<h1>All options</h1>\n<p>What <code>bambu &lt;command&gt; --help</code> prints, for every command. "
           'The page <a href="../commands/">Commands</a> is shorter and explains more.</p>\n')
    out, contents = [], []
    for title, names in REFERENCE.items():
        if len(names) == 1:
            contents.append((slug(title), title))
        out.append(heading(2, slug(title), html.escape(title), title))
        for name in names:
            text = (HELP / f"{name}.txt").read_text(encoding="utf-8")
            text = re.sub(r"\n+Global options such as .*\n$", "\n", text)
            if len(names) > 1:
                group = name.split("-")[0]
                command = "bambu " + (name.replace("-", " ", 1) if group in SUBCOMMANDS else name)
                contents.append((slug(command), command))
                out.append(heading(3, slug(command), f"<code>{command}</code>", command))
            out.append(f'<pre tabindex="0"><code>{html.escape(text.strip(chr(10)), quote=False)}</code></pre>\n')
    index = "".join(f'<li><a href="#{anchor}">{name}</a></li>\n' for anchor, name in contents)
    return f'{start}<nav aria-label="On this page"><ul class="index">\n{index}</ul></nav>\n{"".join(out)}'


def documentation(address, content, contents, source):
    """The frame of a page of the documentation: menu, text, headings, neighbours."""
    root = "../" * address.count("/")
    menu = "\n".join(
        f"<div><p>{group}</p>\n" + "\n".join(
            f'<a href="{root}{other}"{" aria-current=" + chr(34) + "page" + chr(34) if other == address else ""}>'
            f"{name}</a>" for _, other, name, _ in guides) + "\n</div>"
        for group, guides in MENU.items())
    here = next(index for index, guide in enumerate(GUIDES) if guide[1] == address)
    before = GUIDES[here - 1] if here else None
    after = GUIDES[here + 1] if here + 1 < len(GUIDES) else None
    ways = "".join(f'<a class="{side}" href="{root}{guide[1]}"><small>{word}</small> {guide[2]}</a>'
                   for side, word, guide in (("before", "Before", before), ("after", "Next", after)) if guide)
    headings = "\n".join(f'<li><a href="#{anchor}">{html.escape(name)}</a></li>' for anchor, name in contents)
    edit = f'<p class="edit"><a href="{SOURCES}/blob/main/{source}">This page on GitHub</a></p>' if source else ""
    aside = f"""<nav class="contents" aria-label="On this page">
<h2>On this page</h2>
<ul>
{headings}
</ul>
</nav>""" if contents else ""
    return f"""<div class="docs">
<nav class="menu" aria-label="Documentation">
<details>
<summary>All pages</summary>
{menu}
</details>
</nav>
<main id="main"{'' if contents else ' class="wide"'}>
{content}{edit}
<nav class="ways" aria-label="Neighbouring pages">{ways}</nav>
</main>
{aside}
</div>"""


def overview():
    entries = "\n".join(
        f"<h2>{group}</h2>\n<ul>\n" + "\n".join(
            f'<li><a href="../{address}">{name}</a> <span>{html.escape(description)}</span></li>'
            for _, address, name, description in guides) + "\n</ul>"
        for group, guides in MENU.items())
    return f"""<main id="main" class="overview">
<h1>Documentation</h1>
{entries}
<p>Pictures are on the page <a href="../screens/">Screens</a>. Every design decision, and what is known about the
protocol of the printer, is
<a href="{SOURCES}/blob/main/docs/README.md">in the repository</a>.</p>
</main>"""


def main():
    out = Path(sys.argv[1] if len(sys.argv) > 1 else ROOT / "dist/site").resolve()
    if out.exists() and any(out.iterdir()) and not (out / "style.css").exists():
        sys.exit(f"{out} is not empty and not a site; it stays as it is")
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    shell = Template((ROOT / "site/shell.html").read_text(encoding="utf-8"))

    def write(address, title, description, body, tab="", root=None, robots=""):
        file = out / (address if address.endswith(".html") else f"{address}index.html")
        root = root or "../" * address.count("/") or "./"
        tabs = "\n      ".join(
            f'<a href="{root}{to}"{" class=" + chr(34) + "here" + chr(34) if to == tab else ""}>{name}</a>'
            for to, name in (("docs/", "Docs"), ("screens/", "Screens")))
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(shell.substitute(
            title=html.escape(title), description=html.escape(description), url=SITE + address, site=SITE, root=root,
            tabs=tabs, body=body, robots=robots), encoding="utf-8")

    def part(name, root):
        return Template((ROOT / "site" / name).read_text(encoding="utf-8")).substitute(root=root)

    write("", "bambu: a Bambu Lab A1 mini in the terminal",
          "Command line and live dashboard for a Bambu Lab A1 mini, over your own network and without the cloud. "
          "Tested only with a simulated printer so far.", part("home.html", "./"))
    # it is shown at any address, so its links cannot be relative
    absolute = "/" + SITE.split("/", 3)[3]
    write("404.html", "Page not found · bambu", "This page does not exist.", part("not-found.html", absolute),
          root=absolute, robots='<meta name="robots" content="noindex">')
    write("docs/", "Documentation · bambu", "All pages about installing and using bambu.", overview(), "docs/")
    for source, address, name, description in GUIDES:
        if source:
            page = Page(source, address)
            content, contents, title = page.html, page.contents, page.title
        else:
            content, contents, title = reference(), [], name
        write(address, f"{title} · bambu", description, documentation(address, content, contents, source), "docs/")
    source, address, _, description = SCREENS
    page = Page(source, address)
    write(address, f"{page.title} · bambu", description, f'<main id="main" class="screens">{page.html}</main>', address)

    for name in ("style.css", "site.js", "favicon.svg", "card.png"):
        shutil.copy(ROOT / "site" / name, out / name)
    (out / "assets").mkdir()
    for picture in (ROOT / "docs/assets").glob("*.svg"):
        shutil.copy(picture, out / "assets" / picture.name)
    print(f"site in {out} ({len(list(out.rglob('*.html')))} pages)")


if __name__ == "__main__":
    main()
