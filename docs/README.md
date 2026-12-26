# Documentation index

**You want to use the tool?** These short pages are for you. They are also on the
[website](https://worxbend.github.io/bambu-a1-mini-ctl/docs/), together with the help of every command.

**Start**

- [Quick start](guide/quick-start.md): build it and look around, without a printer
- [Installing](guide/install.md): with Java or as a native binary, removing it
- [Your printer](guide/printer.md): the first connection, Developer Mode and what it costs

**Use**

- [Watching](guide/watching.md): one look, or staying connected
- [Controlling](guide/controlling.md): pause, stop, speed, heat, light
- [Files and printing](guide/printing.md): the SD card, sliced files, choosing spools
- [The dashboard](guide/dashboard.md): pictures of all screens, terminals
- [Scripts](guide/scripting.md): JSON, exit codes, examples to copy

**Look up**

- [Commands](guide/commands.md) and [keys](guide/keys.md)
- [Settings](guide/configuration.md): the settings file, several printers, the access code
- [Safety](guide/safety.md): what asks, what is refused
- [When something does not work](guide/troubleshooting.md)
- [How it works](guide/architecture.md): the parts of the program in a few minutes

**You want to change the tool?** Begin with [CONTRIBUTING.md](../CONTRIBUTING.md), then:

- [A tour of the code](develop/architecture.md)
- [Adding things](develop/extending.md): a command, a screen, a scenario, a fixture
- [The simulated printer](develop/simulator.md)
- [Releasing](develop/release.md)

That is enough for most changes. Everything below is the reference behind it: `design/` says exactly how things are and
why, and also describes parts that are not built; `research/` is what was found out before the first line of code.

## How it is designed

`bambu` controls a Bambu Lab A1 mini over the local network, without the cloud. Everything of v0.1 that needs no printer
is built (`git log --oneline` names the tasks, `ROADMAP.md` what is left), and nothing has been run against a printer.

## Reading order

**To work on the roadmap** (about one hour):

1. [`../CLAUDE.md`](../CLAUDE.md) — rules of the repository in about 100 lines.
2. [`ROADMAP.md`](ROADMAP.md) — what to do next, task by task, with acceptance commands and hardware gates.
3. [`design/00-contracts.md`](design/00-contracts.md) — which document owns what, the type glossary, retired names.
4. The sections of `design/10-architecture.md` that your task's milestone names (map in its §18).

**To decide things** (owner): [`OPEN-QUESTIONS.md`](OPEN-QUESTIONS.md), then the "v0.1 scope" box of `ROADMAP.md`.

**To understand why** something is designed the way it is: the research documents, cited from the design documents
by number (`[R1]`..`[R5]`, or "research 03 §4.13").

## All documents

| File | What it is | Read it when |
|---|---|---|
| [`ROADMAP.md`](ROADMAP.md) | Milestones M0..M10 and backlog; every task with id, files, acceptance command, dependencies, parallel lanes; owner-run hardware gates G1..G6; frozen v0.1 scope | before every task |
| [`OPEN-QUESTIONS.md`](OPEN-QUESTIONS.md) | Owner decisions D1..D17 with recommended defaults; printer facts H1..H14 with read-only checks; gated write checks W1..W7 | owner: now; implementers: when a default matters |
| [`design/00-contracts.md`](design/00-contracts.md) | Ownership table, type glossary (type → module → defining section), retired names, decisions of the review pass, known gaps | first; whenever two documents seem to disagree |
| [`design/10-architecture.md`](design/10-architecture.md) | Modules and boundaries, ADRs, the **compiled** domain model and contracts (§5), report pipeline, session, safety rules (§8), error model and exit codes, TLS/FTPS/camera/discovery services, event bus, simulator (§13), configuration (§14), testing, packaging and CI, ready-to-paste build files (§17) | the reference for every type, rule, key and file name |
| [`design/20-cli.md`](design/20-cli.md) | The command contract: global options, output formats, prompts, exit-code examples, every command with flags, wire mapping and mock output, picocli implementation notes, completion, CLI tests | implementing or changing any command |
| [`design/30-tui.md`](design/30-tui.md) | The TUI: visual identity, 11 screens with mockups at 120x36 and 80x24, states, 30 animations, keymap, state/update structure, testing recipe, v0.1 subset | implementing any screen |
| [`design/40-threat-model.md`](design/40-threat-model.md) | Who could harm the user, which promise stops them and which test holds it, and what is not covered | anything that touches trust, secrets, files, input from outside, CI or packaging |
| [`design/commands.tsv`](design/commands.tsv) | Machine form of the command catalog: path, core command, tier, readiness, Developer Mode need, wire form, scope | tests and `bambu __tiers` compare against it |
| [`research/01-glyphora.md`](research/01-glyphora.md) | Glyphora 0.20.0 API survey: app model, signals, layout, widgets, effects, images, testing kit, gaps | writing TUI or print-mode code |
| [`research/02-reference-projects.md`](research/02-reference-projects.md) | The owner's other Scala/Mill/Glyphora/picocli projects: build layout, native-image setup, conventions, lessons | build, CI, packaging, house style |
| [`research/03-protocol-mqtt.md`](research/03-protocol-mqtt.md) | Bambu LAN MQTT: connection, report fields, every command payload, Developer Mode / Authorization Control, failure modes | anything that reads or sends MQTT |
| [`research/04-protocol-files-camera-discovery.md`](research/04-protocol-files-camera-discovery.md) | FTPS on 990 (incl. the TLS session-reuse problem), camera on 6000, SSDP discovery, 3MF layout, TLS trust, access-code storage | files, print start, camera, discovery, trust |
| [`research/05-jvm-stack-picocli-prior-art.md`](research/05-jvm-stack-picocli-prior-art.md) | JVM library choices with versions, picocli programmatic API and native-image notes, prior-art CLIs and their UX | CLI plumbing, dependency questions |
| [`guide/`](guide), [`develop/`](develop) | For users and for people who change the code, and the source of the website: `scripts/build-site.py` makes its pages of them, `site/` holds the rest. `guide/keys.md` is written by `KeyReferenceSpec` | something changes for them |
| [`assets/`](assets) | Pictures of the TUI beside the simulated printer, as SVG and text, and a whole print as an animated SVG; drawn by `scripts/capture-snapshots.sh`, never by hand | the README and the guide show them; after any change to a screen |
| `hardware-log.md` | Does not exist yet. Created at gate G1: what the real printer did, with placeholders only | after each gate |

## Which document is right?

One owner per topic (full table in `design/00-contracts.md` §1):

- types and signatures, safety rules, tiers, exit codes, config keys, simulator scenarios → `design/10-architecture.md`
- command names, flags, output → `design/20-cli.md`
- screens, keys, animation → `design/30-tui.md`
- order of work and scope → `ROADMAP.md`
- protocol facts → `research/03`, `research/04`

The design documents 10, 20 and 30 each end with a **"Review resolutions"** section listing what the adversarial review of
2026-12-25 changed in them.

## Conventions used across the documents

- **Placeholders, never real values:** `<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>`. The simulator's serial is
  `03SIM0000000000` and its access code `00000000`.
- **UNVERIFIED** marks a statement that was not checked against source, a build, or hardware; each has a designed
  fallback. **⚑HW** (20-cli) marks behaviour that needs the real printer to confirm.
- **VERIFIED / compiled** in `10-architecture.md` means a scratch build did it (its §0 lists exactly what was and was
  not tested). Nothing was verified on a printer.
- **Binary name:** the tool is `bambu`. The research documents were written before that was settled and use
  placeholder names (`a1ctl` in 01 and 03, `bambuctl` in 02, `bctl` in 05); read them as `bambu`.
- Line references into reference clones (`ha-bambulab`, `BambuStudio`, `glyphora`, …) point at clones under a
  temporary scratch directory that is not part of the repository; the upstream repository and commit are named in each
  research document's "Sources" section.

> Paths written as `$SCRATCH/...` point at throwaway reference clones and spike builds made during research. They are not in this repo; re-clone the named upstream repo to follow a reference.
