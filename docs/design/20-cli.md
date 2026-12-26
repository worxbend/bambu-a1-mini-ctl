# 20 — CLI specification (`bambu`)

> **Reference.** Every command to the last flag, also those that are not built. What is built has the scope `v0.1` in
> [commands.tsv](commands.tsv). To use the tool read [Commands](../guide/commands.md); to add a command read
> [Adding things](../develop/extending.md). Never run against a printer.

Written 2026-12-25 before the code and kept in step with it since. Ground truth is `docs/research/01..05`; this doc turns
it into a command contract an implementer can code from without redoing the research.

**What this document owns:** command names, flags, value syntaxes, output formats, prompts, help, completion.
**What it does not own, and only links to:** types and signatures (`10-architecture.md` §5 and §3.1), tier and
readiness of every command (10-arch §7.4, machine form `docs/design/commands.tsv`), safety rules and overrides
(10-arch §8), exit-code numbers (`ErrorKind`, 10-arch §9), files, config keys, environment variables and resolution
orders (10-arch §14), simulator scenarios (10-arch §13). Where a sentence here seems to disagree with those, they
win and this doc has a bug. Order of work: `docs/ROADMAP.md`.

Citations: `[R1 §9]` = `docs/research/01-glyphora.md` section 9, `[R2]` = `02-reference-projects.md`,
`[R3]` = `03-protocol-mqtt.md`, `[R4]` = `04-protocol-files-camera-discovery.md`,
`[R5]` = `05-jvm-stack-picocli-prior-art.md`.
`⚑HW` marks behaviour that rests on something the research marks UNVERIFIED; each one names its fallback
and is collected in §13.

Placeholders only: `<PRINTER_IP>`, `<SERIAL>` (15 chars, A1 mini prefix `030`), `<ACCESS_CODE>` (8 chars).
Mocks use the profile name `mini`, host `192.0.2.10` (RFC 5737 documentation range) and serial `030XXXXXXXXXXXX`.

## 0. Assumptions (reconciled with `10-architecture.md`)

| # | Assumption | Status after reconciliation |
|---|---|---|
| A1 | Binary name **`bambu`**. Env prefix `BAMBU_`. | Rename mechanically; nothing else depends on it. |
| A2 | App id for XDG paths is **`bambu-a1-mini-ctl`**, not `bambu`: `~/.config/bambu/config.json` is already used by `tobiasbischoff/bambu-cli` [R5 §B1.3], sharing the directory would corrupt either tool. | Any id works except `bambu`. |
| A3 | Core exposes `PrinterSession` with `events: EventHub`, `state: PrinterState`, `guard: CommandGuard`, `send(approved: Approved, dryRun): Either[BambuError, CommandOutcome]`, `awaitState`, `refresh`, `files`, `camera`; plus `Discovery`, `ThreeMf`. A command never publishes directly: it builds a `Command`, calls `guard.evaluate(command, state, overrides)`, handles the `Verdict` (`Allowed(approved)` / `NeedsConfirmation(request, confirm)` / `Refused(violation)`) and only then calls `send`. Commands here only parse, call core, render. | Confirmed; names are those of 10-arch §5. |
| A4 | Each CLI invocation opens its own short-lived connection (unique MQTT client id [R3 §1]). If the architecture introduces a single connection owner (daemon, obsctl precedent [R2 §6]) the CLI talks to it instead; flags, output and exit codes in this doc do not change. | — |
| A5 | User config is HOCON [R5 §A7] in `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/`. | Only §8.13 key syntax changes. |
| A6 | Package root `io.worxbend.bambu`, CLI in `io.worxbend.bambu.cli` [R2 §8.1]. | Rename. |
| A7 | Human output is rendered with Glyphora print mode so CLI and TUI share one visual language [R1 §12]: views from `uikit`, turned into a string with `Console.render(view, width, colors, theme)` and written to the command's own `PrintWriter`. `Console.print` and `Prompt.*` are **not** used on any path that must honour the stdout contract (§3.3). | Confirmed with that restriction. |
| A8 | picocli **4.7.7**, command model built **programmatically** through a small in-house DSL over `CommandSpec` (§9.1). Annotation-style equivalents are given so the tree is identical if annotations are chosen. | See §9.1 decision box. |

## 1. Principles

1. **Local only.** No command contacts anything but the selected printer. The only exceptions are explicit
   and offline-safe: `hms explain --open` (opens a wiki URL in the user's browser, never fetched by us).
2. **Human first, machine on request** [R5 §B2]. Styled output on a tty; `--json` everywhere; stdout = data,
   stderr = diagnostics, prompts and progress.
3. **Two phases for every mutation:** *published* (printer echoed our `sequence_id` with `result: success`
   [R3 §2]) and *observed* (the next status delta shows the new state). Output always says which was reached.
4. **Never send what will be refused.** Developer Mode off → fail fast with exit 9 before publishing [R3 §7.5].
5. **One guard.** Every mutating command passes `CommandGuard` (state freshness, `gcode_state`, per-command
   preconditions, hard limits) [R3 §8.2]. `--force` lifts only a model mismatch and a stale-state refusal; it never
   lifts a `gcode_state` precondition, a hard limit or the Developer Mode check (10-arch §8.1).
6. **Stale or missing is shown as stale or missing, never as zero** [R2 §2.3].
7. **Stable contract:** flag names, JSON field names (`schemaVersion: 1`) and exit codes are API. Human text is not.
8. **No secret on the command line** [R4 §6.3, R5 §A3.3].
9. Fast and quiet: one-shots connect, `pushall` once, act, disconnect [R3 §3]. No timer-driven `pushall`.

## 2. Grammar and global options

```
bambu [GLOBAL OPTIONS] <command> [<subcommand>] [OPTIONS] [ARGS]
bambu                    # tty + at least one profile -> TUI; tty + no profile -> welcome + `bambu setup` hint (exit 0)
                         # not a tty -> short usage on stderr, exit 2
```

Global options are inherited (`scopeType = ScopeType.INHERIT`): they are accepted before or after the
subcommand [R5 §A3.1]. Inherited options are plain options, never members of an ArgGroup (§9.3); the group
headings below are help headings only.

### 2.1 Global options

| Option | Type | Default | Env | Meaning |
|---|---|---|---|---|
| **Printer selection** | | | | |
| `-p, --printer <NAME>` (alias `--profile`) | profile name, unique prefix accepted | see §2.3 | `BAMBU_PRINTER` | Profile to use. Completion: profile names. |
| `--host <IP\|HOSTNAME>` | `HostConverter` | profile | `BAMBU_HOST` | Override address. |
| `--serial <SERIAL>` | `SerialConverter` (rejects `+ # /`, whitespace, control chars [R2 §7.2]) | profile | `BAMBU_SERIAL` | Override serial (MQTT topic id and TLS CN). |
| `--access-code` | flag, arity 0 | — | — | Prompt for the code on the controlling terminal without echo (`cli.Tty`, §3.3). No usable `/dev/tty` → exit 7. **Takes no value.** |
| `--access-code-file <PATH>` | path | — | `BAMBU_ACCESS_CODE_FILE` | First line of the file; must be `0600` or stricter [R4 §6.3]. |
| `--access-code-stdin` | flag | — | — | Read one line from stdin. Excludes any other use of stdin (`gcode -`, `mqtt pub -`). |
| — | | | `BAMBU_ACCESS_CODE` | Env only, by design. |
| `--tls <ca\|pin\|insecure>` | enum | profile, else `ca` | `BAMBU_TLS` | Trust mode [R4 §6.2]. `insecure` prints a warning on every run. |
| `--tls-pin <sha256:HEX>` | `PinConverter` | profile | `BAMBU_TLS_PIN` | Leaf SPKI pin for this run. |
| **Output** | | | | |
| `-o, --output <FORMAT>` | enum, §3.1 | `human` (`output.format`) | `BAMBU_OUTPUT` | Output format. |
| `--json` | flag | | | Same as `-o json`. |
| `--field <PATH>` | dot path, repeatable | | | Print only these fields of the JSON model, one per line (`--field job.percent`). Implies no decoration. |
| `--color <auto\|always\|never>` | enum | `auto` | `NO_COLOR`, `CLICOLOR_FORCE`, `FORCE_COLOR`, `TERM=dumb` | One decision shared by picocli `Ansi` and Glyphora `ColorDepth` [R5 §A3.6]. |
| `--no-color` | flag | | | Same as `--color never`. |
| `--ascii` | flag | off | `BAMBU_ASCII=1`, `GLYPHORA_ASCII=1` | ASCII glyphs and borders (§3.4). |
| `--redact` | flag | off | `BAMBU_REDACT=1` | Mask serial, host and job names in all output (screenshots, bug reports). The access code is always masked. |
| `-q, --quiet` | flag | | | Only essential data on stdout; no progress, no hints. Errors still print. |
| `-v, --verbose` | repeatable | 0 | `BAMBU_VERBOSE=N` | `-v` info, `-vv` debug, `-vvv` wire trace (MQTT payloads, FTP commands with `PASS` suppressed [R4 §5.2]) on stderr. |
| `--debug` | flag | | | Same as `-vvv` plus stack traces on error. |
| **Behaviour** | | | | |
| `-y, --yes` | flag | off | — (never from env or config) | Answer yes to confirmations. Does not bypass guards. |
| `--no-input` | flag | auto-on when stdin is not a tty or `CI` is set | `BAMBU_NO_INPUT=1` | Never prompt; a needed confirmation becomes exit 7. |
| `-n, --dry-run` | flag | off | | Resolve everything, run local checks, print what would be sent (topic + JSON, FTP verbs), send nothing. Connects read-only unless `--offline`. |
| `--offline` | flag | off | | With `--dry-run`: do not connect at all (skips the guard, says so). A command that has to connect, such as `status` or one without `--dry-run`, refuses with exit 2. |
| `--force` | flag | off | — (never from env or config) | Maps to `GuardOverrides.force`. Lifts exactly three refusals: a 3MF sliced for another model (`WrongPrinterModel`) or nozzle (`WrongNozzle`), and a stale state (`StaleState` from freshness). It **never** lifts a `gcode_state` precondition (no motion, homing or new job while a job is active or paused), `NotHomed`, a limit or the Developer Mode check, and it turns the confirmation into a typed one (word `force`). |
| `--while-paused` | flag | off | — | Maps to `GuardOverrides.allowWhilePrinting`: permits `filament load/unload`, `extrude`/`retract` and thermal raw G-code while the job is `PAUSE`d (still asks). No effect while `RUNNING`/`PREPARE`. |
| `--timeout <DURATION>` | `DurationConverter` (`800ms`, `8s`, `2m`, `1h30m`) | none | `BAMBU_TIMEOUT` | Overall deadline for the whole invocation → exit 124. It does not replace the three phase timeouts (connect 5 s, first report 8 s, command reply 5 s; config keys `connection.*`, 10-arch §14.5). |
| `--config <PATH>` | path | discovery | `BAMBU_CONFIG` | Use this config file instead of the discovered one. |
| `--allow-insecure-permissions` | flag | off | | Read a credentials file that is group/world readable (warns every run). |
| `--demo[=SCENARIO]` | optional value (`arity 0..1`, `fallbackValue = "benchy"`) | off | `BAMBU_DEMO=<scenario>` (`1`/`true` = `benchy`) | Offline simulated printer running one of the scenarios of 10-arch §13.2 (`benchy idle monitor-only runout first-layer-fail flaky-wifi …`). No network, no config or history writes [R2 §8.5]. Write `--demo=NAME` in scripts: after a bare `--demo`, a command or an argument with the name of a scenario is taken for the scenario; any other word is not. Unknown name → exit 2 with the list. |
| `--demo-speed <N>` | int | `1` | | Simulated-time multiplier. |
| `--replay <FILE.jsonl>` | path | | | Not together with `--demo`. Feed a recorded report stream (from `mqtt dump --record`) instead of connecting. Read commands and `tui` only; mutating commands are refused. |
| `-h, --help` | | | | Usage for the current command. |
| `-V, --version` | | | | Short version line (root only). |

Not offered on purpose: `--access-code <VALUE>` (leaks via `ps` and shell history; the Go CLI makes the same choice [R5 §A3.3]).

### 2.2 Precedence

`command line` > `environment` > `./.bambu.conf` (project file, optional) > user `config.conf` `defaults.*` >
built-in default (10-arch §14.2). Implemented by one `IDefaultValueProvider` (§9.5). `--yes`, `--force`,
`--unsafe`, `--while-paused`, `--overwrite`, `--no-redact` and the access-code flags are command line only.

### 2.3 Profile and credential resolution (after parsing, in `AppContext`)

Both orders are defined once, in `config` (10-arch §14.2 and §14.4), and tested there with table-driven specs. The
CLI calls them; it has no order of its own. Summary, for reading convenience only:

Profile: `-p` > `BAMBU_PRINTER` > `./.bambu.conf` `default-profile` > `state.json` `currentProfile` (set by
`profile use`) > `config.conf` `default-profile` > the only profile if exactly one > ad hoc (`--host` + `--serial`
both given) > error `no_profile` (exit 3). A unique prefix of a profile name is accepted; an ambiguous prefix is
exit 3 listing the candidates.

Access code (first hit wins) [R4 §6.3, R5 §A7]: explicit flag source (`--access-code-stdin` | `--access-code-file` |
`--access-code` prompt; mutually exclusive) > `BAMBU_ACCESS_CODE_FILE` > `BAMBU_ACCESS_CODE` > the profile's
`access-code.source` (`command` with a 5 s timeout | `keyring` through `secret-tool` with a 3 s timeout | `file` =
`credentials.conf`, mode `0600` | `env`) > prompt on the terminal > error `no_access_code` (exit 3). A keyring
failure is an error with a hint, never a silent read of a plaintext file. A group/world-readable credentials file
is refused with exit 3 unless `--allow-insecure-permissions`.

### 2.4 Value syntaxes (converters, §9.4)

| Kind | Syntax | Notes |
|---|---|---|
| Duration | `500ms`, `8s`, `2m`, `1h30m`, bare number = seconds | not ISO `PT5S` |
| Temperature | `220`, `220C`, `220°C` | integer °C; hard limits nozzle 0–300, bed 0–80 [R3 §8.2] |
| Percent | `60`, `60%` | 0–100 |
| Slot | `1`..`4`, `A1`..`A4` (unit letter + slot), `ext` | **1-based for humans**; wire `slot_id` is 0-based, global tray = `unit*4 + slot0`, external = `254` [R3 §4.7]. JSON always carries both `slot` and `trayId`. |
| Remote path | `/cache/x.3mf`; in commands that take local or remote: `sd:/cache/x.3mf` | absolute from the SD root (FTP root [R4 §1.4]); `..`, `\r`, `\n` rejected [R4 §1.7] |
| Colour | `#RRGGBB`, `RRGGBB`, `RRGGBBAA`, or a name from the bundled palette | wire is `RRGGBBAA` [R3 §4.7] |
| HMS code | `HMS_0300_0100_0001_0007`, `0300-0100-0001-0007`, 16 hex digits; print error `0700_8006`, `07008006`, or decimal `117473286` | [R3 §4.6] |
| Size | `10MB`, `512k` | file filters |

## 3. Output contract

### 3.1 Formats (`-o`)

| Format | For | Rules |
|---|---|---|
| `human` | default | Glyphora-rendered panels/tables, colour and Unicode on a tty. Not a tty: no colour, no cursor movement, no truncation, no spinners; tables become tab-separated with a header row [R5 §B3.2]. |
| `wide` | lists | `human` with extra columns. |
| `plain` | `grep`/`cut` | sorted `key=value` lines of the flattened JSON model (`job.percent=63`), no colour ever. |
| `json` | scripts | one JSON document, pretty on a tty, compact otherwise. Stable schema, §3.2. |
| `ndjson` | streams (`--watch`, `events`, `mqtt sub`, `discover --follow`) | one compact JSON object per line, flushed per line. `--json` on a streaming command selects this. |
| `raw` | debugging | the printer's own JSON (merged report document) untouched except redaction. Unknown keys survive [R3 §9]. |

These six are the whole `-o` enum and the values of `output.format`. Three more renderers exist only as
command-local values on `status` / `events` and are **backlog** (not in v0.1): `line` (one compact line),
`waybar` (Waybar custom-module JSON), `template` (`--template '<text with {job.percent} placeholders>'`), §8.3.1.
There is no `table` and no `yaml` format. v0.1 ships `human` and `json` (plus `ndjson` for `--watch` and `raw` for
`mqtt dump`, which cost nothing extra).

A command lists the formats it supports; an unsupported one is exit 2.

### 3.2 JSON conventions

- `--field PATH` reads a value of the document: `job.layer.current`, `filament.ams.0.slots.1.type` (positions in a list
  count from 0). One value per line in the order of the options: text without quotes and control characters (on a terminal
  also without characters that cannot be seen), an unknown value as `null`, an object as compact JSON. With `-o json`
  text keeps its quotes. A path that the document does not have is exit 2.
- In every JSON output a control character or one that cannot be seen is written as `\u202e`: the same text for a script,
  and harmless on a terminal.
- Top-level object, never a bare array: `{"schemaVersion":1,"kind":"<Kind>", ...}`. Lists use `"items":[...]`.
- camelCase keys; units in the key name (`remainingSeconds`, `wifiSignalDbm`, `diameterMm`, `usedGrams`).
- Timestamps RFC 3339 with offset. Durations in seconds. Temperatures °C as numbers.
- Unknown / not yet reported → `null`, never `0` or `""`. Absent hardware (aux fan, chamber on the A1 mini
  [R3 §4.3, §4.4]) → key omitted from the normalized model.
- Enumerations are lower-case strings except `state`, which keeps the wire value (`RUNNING`, `PAUSE`, …) [R3 §4.1].
- `serial` and `host` are masked (`030XXXX…`) under `--redact`; `accessCode` never appears.
- Mutating commands return one shape, `CommandResult`:

```json
{
  "schemaVersion": 1, "kind": "CommandResult",
  "command": "pause", "printer": "mini", "dryRun": false,
  "sent": [ { "topic": "device/030XXXXXXXXXXXX/request", "qos": 1,
              "payload": { "print": { "sequence_id": "40007", "command": "pause", "param": "" } } } ],
  "ack": { "status": "success", "reason": "", "errCode": null, "latencyMs": 212 },
  "observed": { "reached": true, "afterMs": 1180, "state": "PAUSE" },
  "warnings": []
}
```

  `ack.status`: `success` | `none` (no reply in time, or `--no-wait`; several commands never reply [R3 §2]); a refusal is an
  error document. `observed.reached`: `true` | `false` | `null` (command has no observable field, `--no-wait` or
  `--dry-run`). `observed.state` is the state that shows the effect: `gcode_state` for commands about the job. Those also have a
  `job` `{name, percent, layer: {current, total}}`. `sent` is everything that was published, in order; it is empty when the
  printer was in the wanted state already, and holds what would have been published with `dryRun: true`. The schema is
  `cli/test/resources/schema/command-result.schema.json`.
- Errors with `-o json|ndjson`: stdout stays empty (or keeps the lines already streamed); stderr gets one line

```json
{"schemaVersion":1,"kind":"Error","code":"developer_mode_required","exit":9,"message":"…","hint":"…","details":{}}
```

  `message` and `hint` hold all lines of the human form, joined by `; `; `hint` is `null` when there is none; `details`
  repeats the facts of the message as data. A command line that cannot be parsed is reported as text in any case.

### 3.3 Streams, progress, prompts

- **stdout carries data and nothing else.** Progress, questions, hints and warnings never reach it, whatever is
  or is not a terminal. `bambu stop --json | jq` with a keyboard attached must print the question on the terminal
  and only JSON into the pipe.
- **Why Glyphora's `Prompt.*` is not used here** (read in the 0.20.0 source, not executed): `PromptSession.terminal`
  falls back to a plain mode when `Console.isNonInteractive()` (stdout is not a terminal, or `CI` is set) or stdin
  is not a terminal; that fallback reads `System.in` with `readLine`, writes to the standard-output descriptor and
  echoes input when stdin is a terminal. So with stdout piped, a confirmation would land in the JSON stream and
  `Prompt.password` would read the access code with echo on. `Prompt.loader` / `multiProgress` also draw on stdout.
- **`cli.Tty`** (the only code that talks to the human in non-fullscreen commands; `AppContext.withTty` opens it):
  - opens `/dev/tty` for reading and writing; if that fails there is no interactive path at all;
  - `Confirm.ask(ctx, command, request: ConfirmRequest): Result[Unit]` writes the title, the consequence and the prompt
    for the request's `ConfirmStyle` to the tty and reads one line from it: `[y/N]`, where only `y` and `yes` agree;
    `Type stop to confirm:`, where only exactly that word does; or a checklist, each item of which is asked for on a line
    of its own (`  1/2 The filament sources were guessed. OK? [y/N]`) before the title is asked once more. The first no
    ends it. Every other answer, an empty line and Ctrl+D are a no: `ConfirmationDeclined`, exit 7. `--yes` agrees to
    all of it without opening the tty;
  - `secret(prompt): Option[Secret]` switches echo off (`stty -echo < /dev/tty`, restored in a `finally` and by the
    shutdown hook), reads one line, switches it back on. Where `stty` fails there is no prompt and the answer is `None`;
  - removes control and format characters from what it asks, because names come from files and from the printer;
  - never falls back to stdin, never echoes a secret. No tty, `--no-input`, stdin not a tty, or `CI` set → the caller returns
    `ConfirmationRequired` (exit 7, with the exact flag to add) or `no_access_code` (exit 3).
- `setup` and an interactive `profile add` ask with the same plain questions; what they have to say goes to the terminal,
  too (`Dialog.tell`), so that it stands between the questions. Glyphora's `Prompt.*` is not used.
- Progress bars and spinners: rendered with `Console.render(view, width, colors, theme): String` and written to the
  command's **err** writer, only when stderr is a terminal [R5 §B3.2]. `uikit.views.TransferLine` draws name, bar, bytes,
  rate and time left. `test -t 2` says whether it is a terminal: neither the JDK nor Glyphora does.
- `--watch` redraws in place using an inline viewport (`Viewport.Inline(height)`, no alternate screen [R1 §12])
  only when **stdout** is a terminal and so is stdin, from which `q` and Ctrl-C come; both leave with exit 0 and the last
  frame stays. The strip starts as high as the first view and grows with it. Otherwise, or with `TERM=dumb`, it prints
  one snapshot per change (at most one per interval) as `ndjson` (with `--json`), the values of `--field`, or plain
  lines. Lines are printed only when their text is another one; it ends with exit 0 when nobody reads stdout any more.
- Test: `scripts/pty-contract.py` runs the packaged tool under a pty with stdout piped and asserts that the pipe holds
  exactly one valid JSON document and that the question appeared on the pty (§11).
- Binary to a tty is refused: `refusing to write binary data to a terminal; give a file name or pipe it`
  (exit 2) [R5 §B1.2].
- EPIPE on stdout (e.g. `| head`) ends the command silently with exit 0. Anything else that keeps the output from being
  written, such as a full disk, is an error (`file`, exit 6), because the result is missing (`ProcessOutput`).

### 3.4 Visual language (shared with the TUI theme)

| Meaning | Glyph | ASCII (`--ascii`) | Theme role [R1 §6] |
|---|---|---|---|
| ok / done | `✔` | `ok` | `success` |
| failed | `✘` | `FAIL` | `error` |
| warning | `⚠` | `!` | `warning` |
| info / hint | `ℹ` / `›` | `i` / `>` | `muted` |
| state dot | `●` (`◐` paused, `○` idle/offline) | `*` / `~` / `o` | by state, below |
| progress | `━━━╸───` | `===>---` (`ProgressPreset.Arrow`) | ramp `progress` (30-tui §1.2) |
| colour swatch | `██` in the filament's truecolor, only with colour on; `#RRGGBB` always follows | `#RRGGBB` alone | literal |
| arrows | `→ ↑ ↓` | `-> ^ v` | `muted` |
| separator / unknown value | `·` / `—` | `\|` / `--` | `muted` |

State colours: `RUNNING` accent, `PREPARE`/`SLICING` primary, `PAUSE` warning, `FINISH` success, `FAILED`
error, `IDLE`/`OFFLINE`/unknown muted. A state is never encoded by hue alone: the word is always printed
[R1 §6]. Labels are `muted`, values default weight, the one headline value per panel is bold.
Numbers use `String.format(Locale.ROOT, …)` [R1 §7]. Width via `CharWidth`, never `String.length`.

## 4. Exit codes

Stable; printed by `bambu help exit-codes`, to which the help of every command that changes something points. The numbers are
`ErrorKind.exitCode` in core (10-arch §5.7, table in §9); this table repeats them with CLI examples and must not
diverge. A test iterates `ErrorKind.values` and compares with `help exit-codes`.

| Code | Name | When |
|---|---|---|
| 0 | ok | Success. `wait`: condition met. |
| 1 | internal | Uncaught exception (bug). Log path printed. |
| 2 | usage | Bad flags/arguments, unsupported `-o`, binary to tty. picocli `ExitCode.USAGE`. |
| 3 | config | No/ambiguous profile, unreadable config, missing access code, insecure credential file permissions. |
| 4 | unreachable | TCP/TLS connect failure, connection lost, no first report inside its phase timeout, FTP `421` busy, **a caution/confirm/typed command that was sent but confirmed by neither a reply nor a state change** (`sent, unconfirmed`, §5.3). |
| 5 | auth | MQTT CONNACK 4/5, FTP `530`, camera EOF before first frame, reported serial differs from the profile [R3 §1.2, R4 §2.1, §6.4]. |
| 6 | rejected | Printer answered `failed`, or `CommandGuard` refused (wrong `gcode_state`, cold nozzle, not homed, SD card missing, value over a hard limit, file not printable). |
| 7 | not-confirmed | Confirmation needed and not given (`--no-input` without `--yes`), or the user answered no. |
| 8 | job-failed | An awaited job ended `FAILED` or was cancelled (`wait`, `print --wait`). |
| 9 | developer-mode | Authorization Control active: `fun` bit 29 / `flag3 & 0x10`, or reply `err_code 84033543` [R3 §4.13, §7.5]. |
| 10 | unsupported | Capability missing on this model/firmware (aux fan, `ams_get_rfid` before 01.06.00.00, no AMS attached). |
| 11 | tls-trust | Chain not trusted, `CN != serial`, or pin mismatch [R4 §6.2]. Never retried automatically. |
| 12 | partial | Multi-target operation finished with some failures (`files rm a b c`, `timelapse get --all`). |
| 124 | deadline | `--timeout`, `wait --deadline` or `--wait --deadline` passed while still connected (same number as `timeout(1)`). |
| 130 | interrupted | SIGINT. |

Shorthand used in §8: **R** = `0 2 3 4 5 11` (read commands); **W** = R + `6 7 9 10` (mutating commands).

## 5. Safety model

**The rules live in `10-architecture.md` §8 and the per-command tier/readiness in its §7.4 catalog
(`docs/design/commands.tsv`).** This section says how the CLI presents them. If a row here and the catalog differ,
the catalog is right.

### 5.1 Tiers (declared once in `CommandCatalog`, enumerable by the test matrix [R5 §A3.11])

| Tier | Interactive terminal | No terminal / `--no-input` | Commands (from the catalog) |
|---|---|---|---|
| `safe` | runs | runs | all reads; `pause`, `light`, `speed`, `temp off`, `filament retry/continue`, `timelapse on/off`, `camera recording`, `files mkdir`, `events`, `mqtt sub/dump/pushall/version` |
| `caution` | runs; asks `[y/N]` when the command's caution condition holds (default: a job is active) | runs when the condition does not hold; otherwise needs `-y`, else exit 7 | `resume` (asks only when an error is active), `temp set` (also asks above the soft maximum), `fan set`, `jog`, `extrude`, `retract`, `filament set/rfid/abort`, `options set`, `files upload`, `gcode` lines classified Fan or Thermal |
| `confirm` | `[y/N]` stating the consequence | needs `-y`, else exit 7 | `print`, `home`, `filament load/unload`, `calibrate`, `skip`, `nozzle set`, `files rm` (up to 5 files), `files mv`, `timelapse rm`, `hms dismiss`, `gcode` lines classified Motion, Extrusion or Filament |
| `typed` | type the shown word | needs `-y`, else exit 7 | `stop` (word `stop`), `mqtt pub` (`publish`), `gcode --unsafe` (`send`), anything with `--force` (`force`), `files rm` with a glob or more than 5 files and `timelapse prune` (the file count), `profile remove` (the profile name) |

`-y` satisfies both `confirm` and `typed`. The typed word is a short fixed token chosen by core
(`ConfirmStyle.TypedWord`), never the job name. Confirmation text always restates the consequence, e.g.
`Stop "benchy" at 63 % (layer 94/150)? This cannot be resumed. Type stop to confirm:` [R5 §B3.3].
`safety.confirm = "always"` makes every `caution` command ask.

Why `pause` is `safe`: it is the safe direction, it is reversible, and it must work from a hook, cron, ssh without a
tty or a status-bar click with no flag to remember.

### 5.2 `CommandGuard` preconditions [R3 §8.2]

Evaluated by core against a state no older than 10 s (`safety.max-state-age`); otherwise the command first
refreshes and waits for a fresh full report. Every refusal is exit 6 with a reason code and a hint (Developer Mode:
exit 9). The "Override" column lists the **only** ways around a rule (10-arch §8.1 flag table).

| Guard (help `Safety:` word) | Rule | Override |
|---|---|---|
| `dev-mode` | `ControlAuth.Open` for every `print.*`, `camera.*`, `xcam.*` publish. `system.ledctrl`, `pushing.*`, `info.*` are exempt [R3 §7.2]. Exit **9**, not 6. | none |
| `fresh` | state age ≤ `safety.max-state-age` and a full report seen | `--force` |
| `idle-only` | `gcode_state ∈ {IDLE, FINISH, FAILED}` | none |
| `idle-or-paused` | `idle-only`; additionally `PAUSE` when `--while-paused` is given (`filament load/unload`, `extrude`, `retract`, thermal raw G-code only) | `--while-paused` |
| `job-active` | `gcode_state ∈ {PREPARE, SLICING, RUNNING, PAUSE}` (`stop`, `speed`, `skip`); `{PREPARE, RUNNING}` (`pause`); `PAUSE` (`resume`) | none |
| `no-motion-during-job` | motion, homing and extrusion G-code refused unless idle; while a job is active only Fan-class lines pass (with `[y/N]`) [R3 §8.2] | none (`--force` does not apply) |
| `hot-enough` | `nozzle_temper ≥ 170` for extrude/retract | none |
| `homed` | the jogged axis' `home_flag` bit is set; a Z jog also needs X and Y [R3 §4.12]. Refusal `not_homed`, hint `bambu home` | none |
| `limits` | nozzle ≤ 300, bed ≤ 80, jog ≤ 10 mm per call and the per-second travel budget, extrude ≤ `safety.extrude-max-length-mm` (10, hard 50), fan 0–100 % | none (config can only lower) |
| `sd-present` | `home_flag` bits 8–9 == 1 (normal) for `print` and uploads; the A1 mini cannot print without a card [R4 §0] | none |
| `model-match` | 3MF `printer_model_id == N1` and `nozzle_diameters` equals the reported `nozzle_diameter`; what either side does not say counts as a mismatch [R4 §4.1] | `--force` (typed) |
| `not-in-use` | remote file to delete/overwrite is not the running job's file (`gcode_file`, `subtask_name`) [R3 §8.2] | none |
| `hms-clear` | `resume` shows active `print_error`/HMS and asks; not a hard block | `-y` |
| `gcode-blocklist` | `M112 M500 M501 M502 M997 M999` and unknown words refused [R5 §B1.4] | `--unsafe` (typed) |
| `serial-match` | first `get_version` `ota.sn` equals the configured serial [R3 §8.1] | none |

### 5.3 Acknowledgement model

Mixin `AckOpts` on every mutating command:

| Option | Default | Meaning |
|---|---|---|
| `--no-wait` | off | Publish and exit 0 without waiting for ack or state (`ack.status: "none"`). |
| `--ack-timeout <DURATION>` | `connection.command-timeout` (5 s) | Wait for the echoed `sequence_id`. |
| `--observe-timeout <DURATION>` | per command (catalog; heaters/filament: none) | Wait for the state field to change. |

Result lines on stdout: `✔ pause acknowledged · PAUSE after 1.2 s`; on no ack but observed
`✔ state PAUSE (no acknowledgement received)`; with `--no-wait` `ℹ pause sent, not waiting for the printer`. On ack without
observation stderr has `⚠ pause acknowledged, state still RUNNING after 25.2 s` (exit 0, `warnings` in JSON) and stdout nothing.
Neither ack nor observation (`CommandOutcome.Unconfirmed`), one rule (10-arch §7.4): for a `safe` command
`⚠ pause sent, not confirmed` on stderr and exit 0; for a `caution`, `confirm` or `typed` command `error: sent, unconfirmed`
and **exit 4**, because a silent no-op `stop` is worse than a false failure. There is no `--require-ack` flag;
`--no-wait` is the explicit opt-out.
When the state has changed since the guard agreed, so that it would ask now, it is asked once more and so is the user.
`commands/Dispatch.scala` is the one place that does all this for every command.
`sequence_id` comes from our own counter in 40000–65535, outside Studio's 20000–29999 [R3 §2]. With a real printer every
run starts it somewhere else (10-arch §7.4).

### 5.4 `--dry-run`

Prints the guard verdicts and the exact wire operations, then exits 0 (or the guard's exit code):

```
$ bambu stop --dry-run
dry run · nothing sent
  guard  dev-mode ✔  fresh ✔  job-active ✔ (RUNNING)
  would ask  Stop "benchy" at 63 % (layer 94/150)?
  would publish  device/030XXXXXXXXXXXX/request  qos 1
  {"print":{"sequence_id":"40001","command":"stop","param":""}}
```

`would ask` appears when the guard wants a confirmation; the dry run itself never asks. `guard  not checked (--offline)`
stands there when there was no connection.

## 6. Error messages

Shape (stderr, colour roles: `error:` red bold, hint lines muted with `›`):

```
error: <what failed, one line, lower case, no trailing period>
  <optional context line: the value, the state, the printer's own reason>
› <what to do next: a command to run or a setting to change>
› <second hint>
```

Stack traces only with `--debug`. Unknown options and commands add picocli's "did you mean" suggestions and
`try 'bambu <cmd> --help'` instead of the full usage. Usage errors use the words of the help and not those of picocli
(`Cli.usageError`): no "positional parameter at index 0". An access code given as a value is not repeated.

Catalogue (`code` is the JSON error code; texts are normative for golden tests):

| code | exit | Message and hints |
|---|---|---|
| `no_profile` | 3 | `error: no printer configured` / `› run 'bambu setup' to add your printer` / `› or pass --host, --serial and an access code source` |
| `config_invalid` | 3 | `error: invalid configuration in <file:line>: <reason>`; an ambiguous profile name is one of the reasons |
| `no_access_code` | 3 | `error: access code not available from <source>: <reason>` / `› <the way to store it>` |
| `insecure_permissions` | 3 | `error: credentials.conf is readable by others (mode 0644)` / `› chmod 600 <path>` |
| `unreachable` | 4 | `error: cannot reach 192.0.2.10:8883 (connection timed out after 8s)` / `› is the printer on and on this network? try 'bambu doctor'` / `› the address may have changed: compare it with Settings → WLAN on the printer` |
| `busy` | 4 | `error: printer refused the connection: 421 too many connections` / `› close Bambu Studio / other LAN clients and retry` [R3 §8.1, R4 §1.1] |
| `auth` | 5 | `error: access code rejected by the printer` / `› read the current code on the printer: Settings → WLAN → LAN Only Mode` / `› bambu profile set-code mini` |
| `developer_mode_required` | 9 | see below |
| `tls_untrusted` | 11 | `error: TLS certificate not trusted: <reason>` / `  subject CN=030XXXXXXXXXXXX  issuer CN=…` / `  key sha256:<hex>` (the form `--tls-pin` takes) / `› verify the fingerprint on a trusted path, then: bambu profile trust mini`; for the genuine certificate of another printer `› check the address and the serial number: another printer answers there` |
| `tls_pin_mismatch` | 11 | `error: printer certificate changed since it was pinned` / subject, issuer and key as above / `› if you reset or updated the printer: bambu profile trust mini --reset` |
| `wrong_state` | 6 | `error: cannot jog while the printer is RUNNING` / `› this is only possible when no job is active; wait for the job or stop it` (there is no override); for a command that needs a job `error: cannot pause: the printer is IDLE` / `› see what it is doing: bambu status` |
| `not_homed` | 6 | `error: cannot jog: the X, Y and Z axes are not homed` / `› bambu home   (the nozzle probes the bed: clear the plate first)` |
| `jog_rate` | 6 | `error: a jog is still in flight` / `› wait for the previous move`; a used-up travel budget is `limit`: `error: jog travel per second 30 is above the limit of 20` |
| `sent_unconfirmed` | 4 | `error: stop was sent but the printer did not confirm it within 35 s` / `› check the printer: bambu status` (non-safe commands only, §5.3) |
| `deadline` | 124 | `error: bambu wait did not finish within 2h 0m` |
| `cold_nozzle` | 6 | `error: nozzle is 31 °C; extruding needs at least 170 °C` / `› bambu temp set --nozzle 220` |
| `limit` | 6 | `error: bed temperature 100 is above the limit of 80` |
| `printer_rejected` | 6 | `error: printer rejected 'project_file': <reason>` / `  err_code <n>` |
| `not_printable` | 6 | `error: model.3mf is not sliced (no Metadata/plate_N.gcode)`, or `… is not a 3MF file` / `› export a sliced file from Bambu Studio/Orca: File → Export → Export plate sliced file` [R4 §4.1] |
| `model_mismatch` | 6 | `error: file was sliced for N2S (A1), this printer is N1 (A1 mini)` |
| `nozzle_mismatch` | 6 | `error: file was sliced for a 0.2 mm nozzle, this printer has 0.4 mm`; also when the file or the printer does not say |
| `no_sd_card` | 6 | `error: no usable SD card` |
| `needs_confirmation` | 7 | `error: 'stop' needs confirmation and no terminal is available` / `› re-run with --yes` |
| `keyring_unavailable` | 3 | `error: access code not available from keyring: secret-tool timed out after 3s` / `› <the way to store it>` |
| `ftp_denied_dev_mode` | 9 | `error: the printer refused the upload (FTP 550) and Developer Mode is off` / same hints as `developer_mode_required` ⚑HW |
| `unsupported` | 10 | `error: set fan is not available: the A1 mini has no auxiliary fan` |
| `usage` | 2 | `error: there is no field 'job.nmae'` / `› the same command with -o json shows all fields` |
| `connection_lost` | 4 | `error: the connection to the printer was lost (<reason>)` / the first hint of `unreachable` |
| `serial_mismatch` | 5 | `error: connected printer reports serial <a>, profile expects <b>` |
| `stale_state` | 6 | `error: cannot set nozzle temp: the last status of the printer is 75 s old` / `› check the connection: bambu status` |
| `blocked` | 6 | `error: 'M500' is blocked: <reason>` |
| `throttled` | 6 | `error: refresh is rate limited` / `› try again in 12 s` |
| `file_in_use` | 6 | `error: /cache/benchy.3mf belongs to the running job` / `› wait until the job has ended` |
| `file` | 6 | `error: /cache/x.3mf: Failed to open file. (FTP 550)` / `› see what is on the card: bambu files ls`; also a local file that cannot be read |
| `needs_terminal`, `cancelled` | 7 | `error: --access-code needs a terminal`; `error: cancelled` |
| `job_failed` | 8 | `error: job 'benchy' ended: failed` |
| `partial` | 12 | `error: 2 succeeded, 2 failed: /a.3mf, /b.3mf` |
| `protocol`, `internal` | 1 | unexpected data from the printer; a bug, with the address to report it to |
| `reuse_refused` | 4 | `error: data channel TLS was refused (session reuse): <reply>` / `› please report this with 'bambu doctor --ftp --json'` [R4 §1.6] |

`developer_mode_required` (also printed by `doctor`) [R3 §7.4]:

```
error: this printer only accepts control commands in Developer Mode
  Authorization Control is active. Status, camera and the light still work.
› on the printer: Settings → WLAN → LAN Only Mode: on, then power-cycle
› same screen → Developer Mode: on
› re-read the access code there (it changes when LAN Only Mode is toggled), then: bambu profile set-code mini
› note: LAN Only Mode disconnects Bambu Handy and the cloud until you switch it off again
› to keep the cloud and only watch: nothing to do, 'bambu status', 'bambu tui' and the light work as they are
```

## 7. Help styling

### 7.1 Root help (tty, width ≥ 72)

The block letters need colour and Unicode; without either, or in a pipe, one title line stands in their place.

```
  ▗▄▄▖  ▗▄▖ ▗▖  ▗▖▗▄▄▖ ▗▖ ▗▖
  ▐▌ ▐▌▐▌ ▐▌▐▛▚▞▜▌▐▌ ▐▌▐▌ ▐▌    local control for the Bambu Lab A1 mini
  ▐▛▀▚▖▐▛▀▜▌▐▌  ▐▌▐▛▀▚▖▐▌ ▐▌    v0.1.0 · LAN only · no cloud
  ▐▙▄▞▘▐▌ ▐▌▐▌  ▐▌▐▙▄▞▘▝▚▄▞▘

Usage: bambu [OPTIONS] <command> [ARGS]

GET STARTED
  setup        Set up your printer, step by step
  discover     Listen for printers announcing themselves on the LAN
  profile      Manage printer profiles: add, list, use, show, remove
  doctor       Check connectivity, trust, credentials and Developer Mode

MONITOR
  status       Show printer and job status (--watch, --json, -o line)
  tui          Open the live dashboard
  wait         Block until a condition is met (finished, temperature, layer)
  events       Stream state changes as NDJSON; run hooks and notifications
  hms          List and explain health/error codes
  info         Model, firmware modules, capabilities

PRINT
  print        Upload a sliced 3MF and start it, with a preflight summary
  inspect      Show plates, filaments and estimates of a 3MF (offline)
  pause        Pause the running job          resume   Continue a paused job
  stop         Cancel the job (irreversible)  speed    Silent, standard, sport, ludicrous
  skip         Skip objects of the running job
  calibrate    Bed leveling, vibration, motor noise

HARDWARE
  temp         Show or set nozzle and bed temperature
  fan          Show or set fan speed          light    Toolhead light on, off, flash
  home         Home the axes                  jog      Move an axis by a few mm
  extrude      Extrude or retract filament    nozzle   Show or declare the installed nozzle
  filament     AMS Lite and external spool: list, load, unload, set
  options      Printer-side print options (auto-recovery, sound, …)

FILES & CAMERA
  files        SD card: ls, tree, upload, download, rm, mv, mkdir, du
  timelapse    List, download, prune timelapse videos; toggle recording
  camera       Snapshot, show in the terminal, record frames
  logs         Fetch logs exported to the SD card

ADVANCED
  gcode        Send raw G-code (guarded)
  mqtt         Publish, subscribe, dump raw protocol traffic
  sim          Simulated printer for tests over the network

TOOL
  config       View and edit configuration    completion  bash, zsh, fish scripts
  version      Version and build details      help        Help for a command or topic

Common options:  -p, --printer NAME   --json   -y, --yes   -n, --dry-run
Run 'bambu <command> --help' for details, 'bambu help options' for more.
```

- Banner: rendered once with Glyphora (`Console.render` of a block-letter view with a horizontal
  `Color.gradient` between the theme's `primary` and `accent`), injected through a custom
  `SECTION_KEY_HEADER` `IHelpSectionRenderer`. picocli markup has no true colour [R5 §A3.6], hence Glyphora.
  Shown only when stdout is a tty, width ≥ 72 and colour is on; otherwise the single line
  `bambu 0.1.0 - local control for the Bambu Lab A1 mini`. Never shown for subcommand help.
- Grouped command list: custom `SECTION_KEY_COMMAND_LIST` renderer driven by a `group` tag on each command
  (DSL field, §9.2). Short commands are paired two per row when width ≥ 100. Hidden commands are omitted.
- Colour scheme (`Help.ColorScheme.Builder`): commands `bold` + `fg(81)` (cyan), options `fg(221)` (yellow),
  parameters `fg(221)`, option params `italic`, section headings `bold`, errors `bold fg(203)`, stack traces
  `italic`. 256-colour indices so the scheme degrades on 16-colour terminals. `Ansi` mode set from `--color`.
- Settings on every command: `usageHelpAutoWidth = true`, `sortOptions = false`, `sortSynopsis = false`,
  `abbreviateSynopsis = true`, `showDefaultValues = true`.

### 7.2 Subcommand help layout

```
Usage: bambu stop [OPTIONS]

Cancel the job (irreversible)

The job cannot be resumed afterwards.

Options:
  -h, --help                         Show this help.
      --no-wait                      Do not wait for the printer to confirm.
      --ack-timeout <DURATION>       How long to wait for the reply (5s).
      --observe-timeout <DURATION>   How long to wait until the status shows the effect.

Examples:
  bambu stop             ask, then cancel
  bambu stop -y --json   scripted
  bambu stop --dry-run   show the MQTT message only

Safety: typed confirmation (type "stop") · needs Developer Mode
  state PREPARE, SLICING, RUNNING or PAUSE
Exit codes: 0 ok · 4 no connection to the printer or no confirmation from it
  6 refused, such as in the wrong state · 7 not confirmed by you · 9 Developer Mode off
  see 'bambu help exit-codes'

Global options such as --json and --demo: 'bambu help options'
```

Every command has `Examples:` (footer); one that changes something also has the `Safety:` and `Exit codes:` lines, generated
from the catalog entries of its core commands, so help cannot drift from behaviour. Global options are not listed in the help of a command (a `SECTION_KEY_OPTION_LIST` renderer
leaves the inherited ones out); the last line points to `bambu help options`, which lists all of them by group.

`bambu help <topic>`: `exit-codes`, `options`, `output`, `safety`, `setup` (the Developer Mode steps),
`environment`, `scripting` (waybar/tmux/starship snippets), `topics`. A topic goes before a command of the same name: `help setup` is the guide, `setup --help` the options. `safety` lists the commands of the build with their rules
from the catalog. `output`, `environment` and `scripting` come with what they are about.

## 8. Command reference

Per command: **Synopsis**, options (type, default), **Maps to** (protocol + research section), **Tier/guards**
(§5), **Exit** (§4 shorthand R / W plus extras), **Examples**, **Human** mock (exact text; notes on colour
in *italics*), **JSON** shape. Global options (§2.1) apply to all and are not repeated. `AckOpts` (§5.3) applies
to every command marked W.

### 8.1 Get started

#### `bambu setup`

```
bambu setup [--name NAME]
```
**This is the one first-run flow.** `profile add` is its non-interactive form; every `no_profile` error points here. The
whole conversation is on the terminal (§3.3) and needs stdin and stdout to be one; elsewhere it is exit 2 with the
`profile add` form. Nothing is saved before the last step, and nothing on the printer changes. Its texts are in
`SetupTexts`, the goldens `cli/test/resources/fixtures/golden/setup/*.txt` show whole conversations. Steps:

1. What it does, and where on the printer the three things are that it asks for (`Settings > WLAN`, `Settings > Device`).
   Some firmware shows the access code only in LAN Only Mode [R3 §7.4], so both modes are mentioned at once.
2. Address and serial number; `--host` and `--serial` are the presets. Then a TLS handshake: CA and `CN == serial`, or the
   question of 10-arch §10.1 with the fingerprint. `-y` does not answer that one.
3. Access code, not echoed. MQTT connect, `get_version`, one `pushall`; the model, the firmware and `ControlAuth`
   (10-arch §7.6) come from the answers.
4. **If control is not open**: what works now and what needs Developer Mode; what LAN Only Mode and Developer Mode do and
   cost (no Bambu Handy, no access from outside, no cloud history, no firmware updates over the air [R3 §7.4]; whoever
   knows the access code has full control); how to switch them on ⚑HW (the menu labels, and whether every A1 mini has the
   switch, are unverified). Then `[m] go on and only watch   [r] I have switched them on, check again   [q] quit without
   saving`. `r` asks for the access code again, because switching LAN Only Mode changes it [R4 §6.4]; an empty answer keeps
   the old one. If control is open, a short warning that the access code is all that protects the printer.
5. Name of the profile (`mini`, or `mini-2` where that is taken) and where to keep the code: `keyring` (the preset where
   there is one), `file`, `none`. A keyring that fails is said, and asked about again.
6. Save the profile to `profiles.d/<name>.conf`, the pin and the firmware to `state.json`, and make it current.

After a failed step 2 or 3 it says what to look at and offers `[r] try again   [q] quit without saving`.

Listening for printers (`--discover-timeout`, `--no-discover`) comes before step 2 with `discover` (M6-11).

**Maps to:** trust model [R4 §6.2], connect sequence [R3 §1.2], `fun`/`flag3` [R3 §4.13].
**Tier:** safe (writes local config only; sends only `get_version` and `pushall`). **Exit:** 0 2 3 7 (cancelled). `--demo`,
`--replay` and `--dry-run` are refused as by the other commands that write settings.
JSON: not supported (interactive); scripts use `profile add`.

#### `bambu discover`

```
bambu discover [--timeout 8s] [--follow] [--port 2021,1990] [--model N1] [--first]
```
| Option | Type | Default | Meaning |
|---|---|---|---|
| `--timeout` | duration | `8s` | Listening window (announcements come every few seconds [R4 §3.1]). |
| `--follow` | flag | off | Keep listening; one row / NDJSON object per new or changed announcement. |
| `--port` | int list | `2021,1990` | UDP ports to bind (wildcard address, `SO_REUSEADDR` + `SO_REUSEPORT`) [R4 §3.3]. |
| `--model` | code | all | Filter on `DevModel.bambu.com`. |
| `--first` | flag | off | Exit as soon as one printer is seen. |

**Maps to:** passive listen for `NOTIFY` datagrams with `NT: urn:bambulab-com:device:3dprinter:1`; headers
`USN`, `Location`, `DevModel`, `DevName`, `DevSignal`, `DevConnect`, `DevBind`, `Devseclink`, `DevVersion`
[R4 §3.2]. **Passive only**: no `M-SEARCH` is ever sent. Datagrams whose source address differs from `Location`
are shown with `⚠ spoof?` and never offered to `setup` [R4 §3.3].
**Tier:** safe. **Exit:** 0 (also when none found; `--first` with none → 4), 2, 4 (`bind` failed on every port).

```
$ bambu discover
NAME            MODEL     HOST          SERIAL            SIGNAL   MODE   BIND   FIRMWARE      PROFILE
Workshop Mini   A1 mini   192.0.2.10    030XXXXXXXXXXXX   -45 dBm  lan    free   01.08.01.00   mini
1 printer in 8.0 s
```
*Header muted; MODE `lan` success, `cloud` warning (control will not work [R4 §6.4]); PROFILE shows a matching saved profile.*
Empty result (stderr): `no announcements in 8s` / `› allow inbound UDP 2021 in your firewall` /
`› another program may own the port (Bambu Studio); or the printer is on another subnet: use --host`.

```json
{"schemaVersion":1,"kind":"DiscoveryList","durationMs":8000,"items":[
 {"serial":"030XXXXXXXXXXXX","host":"192.0.2.10","modelCode":"N1","model":"A1 mini","name":"Workshop Mini",
  "signalDbm":-45,"connect":"lan","bind":"free","secLink":"secure","version":"01.08.01.00",
  "senderMatchesLocation":true,"profile":"mini","extra":{"devcap.bambu.com":"1"},"seenAt":"2026-12-25T14:02:11+01:00"}]}
```
⚑HW: ports and interval on the A1 mini are unverified [R4 §8]; empty result must not be treated as "no printer".

#### `bambu profile`

Bare `bambu profile` = `profile list`.

```
bambu profile add [NAME] [--host H] [--serial S] [--from-discovery] [--model N1|N2S] [--tls ca|pin|insecure]
                         [--store file|keyring|none] [--use] [--no-verify]
bambu profile list [--check]                       alias: ls
bambu profile use <NAME>
bambu profile show [NAME] [--reveal-serial]
bambu profile remove <NAME>                        alias: rm      (typed confirmation)
bambu profile rename <OLD> <NEW>
bambu profile set-code [NAME] [--store file|keyring]
bambu profile trust [NAME] [--reset] [--show]
```
| Subcommand | Behaviour | Maps to |
|---|---|---|
| `add` | With a tty it asks for whatever is missing: name, address, serial number, where to keep the access code, the code. Without one a missing value is exit 2. `--host`, `--serial`, `--tls`, `--tls-pin` and their variables describe the printer; the code comes from the §2.3 sources. `--store keyring` runs `secret-tool store` with the code on stdin [R4 §6.3]; `--store file` writes `credentials.conf` (0600); `--store none` (the default without a tty) stores nothing. An access-code option without `--store` is exit 2 there, not a code that is silently dropped. A failed keyring store is an error, not a fall-back to the file, and leaves no profile. A profile that exists is never replaced. `--no-verify` skips the connection test. Without it the printer is tried before anything is saved: the certificate, for which a person may be asked (a script names the key with `--tls-pin`; `-y` is no answer), then a login with the code. A code that was typed may be typed again twice. Without any code only the certificate is tested. The model is what the printer reports unless `--model` is given. | local config; verification = [R3 §1.2] |
| `list` | `*` marks the printer that commands use, whatever decided that (10-arch §14.2); `current` in JSON. | local |
| `list --check` | Adds a reachability column: TCP 8883 connect + TLS + CONNACK per profile, 3 s each, sequential. | [R3 §1] |
| `use` | Sets `currentProfile` in `state.json` (atomic write). Warns when `BAMBU_PRINTER` or `.bambu.conf` still chooses another. | local |
| `show` | Fields as stored; code shown as `********` (source named), serial masked unless `--reveal-serial`. `--json` has the whole serial unless `--redact`. | local |
| `remove` | Takes the full name only. Removes the file, the stored code and what `state.json` knows; a keyring entry stays while another profile has the same serial there. | local |
| `set-code` | Prompts (or §2.3 sources) and stores the new code where the last one is, or where `--store` says; the old copy is removed. A profile whose code comes from a variable or a command needs `--store`. Tries it with one MQTT connect first: a code that the printer rejects is not stored (exit 5), one that could not be tried is, with a warning. | CONNACK [R3 §1.2] |
| `trust` | A TLS handshake only, never a login. `--show`: the pinned key and the certificate that the printer shows now (subject, issuer, validity, SHA-256, who signed); changes nothing, and has the exit code of what a connection would run into. Default: pins the key if the authority vouches for it or the user, or `-y`, accepts it (10-arch §10.1); another key than the pinned one is an error. `--reset`: decides again as if nothing were pinned; the old key goes only when there is a new one. A key in the profile (`tls.mode = pin`) is replaced there, an `insecure` profile becomes `ca`; both need a profile that the tool has written. | [R4 §6.2] |

`"verified"` in the JSON of `add` and `set-code` says whether a login has worked. `profile list --check` and
`--from-discovery` do not exist yet (M6-11). `add`, `use`, `remove`, `set-code` and `trust` refuse `--dry-run`, `--demo` and
`--replay` (exit 2), which would otherwise change real files. The first four print
`{"kind":"ProfileChange","action","name","codeSource","verified","warnings":[]}`, `trust` prints
`{"kind":"ProfileTrust","action","name","pinned","certificate","signedByBambu"}`. Profiles in `config.conf` are the user's:
`remove`, and `set-code` with another `--store`, refuse them (exit 3).

**Tier:** safe, `remove` typed (the profile name). **Exit:** R (config-only subcommands: 0 2 3 7).

```
$ bambu profile list --check
  NAME  MODEL    HOST        SERIAL           TLS  CODE     REACHABLE
* mini  A1 mini  192.0.2.10  030************  pin  keyring  ✔ 41 ms
  shed  A1 mini  192.0.2.20  030************  ca   file     ✘ timeout
```
*`*` and current row bold; `✔` success, `✘` error.*
```json
{"schemaVersion":1,"kind":"ProfileList","current":"mini","items":[
 {"name":"mini","model":"A1 mini","modelCode":"N1","host":"192.0.2.10","serial":"030XXXXXXXXXXXX",
  "tls":{"mode":"pin","pin":"sha256:9f2c…41"},"codeSource":"keyring","reachable":true,"latencyMs":41}]}
```
`reachable` and `latencyMs` only with `--check`. `show` is `kind: Profile`: the same fields plus `current`,
`displayName`, `learnedPin`, `followIp`, `limits`, `ports` and the `file` it is defined in.

#### `bambu doctor`

```
bambu doctor [--fix] [--terminal] [--ftp [--write-test]] [--camera] [--all] [--bundle FILE.zip]
```
| Option | Default | Meaning |
|---|---|---|
| `--ftp` / `--camera` | off | Add the FTPS and camera checks (each opens one extra connection). `--all` = both + `--terminal`. |
| `--write-test` | off | With `--ftp`: after a `[y/N]`, `STOR` a 1-byte `/bambu-ctl-doctor.tmp`, check `SIZE`, `DELE` it (`FileOperation.WriteTest`, 10-arch §7.4). The only write `doctor` can perform; refused while a job is active. Answers whether uploads work in the printer's current mode [R4 §6.4]. |
| `--terminal` | off | Terminal capability report (colour depth, Unicode tier, kitty/iTerm2 graphics, size), modelled on Glyphora's `examples/doctor` [R1 §13]. No network. |
| `--fix` | off | Offer safe repairs: `chmod 600` credentials, re-pin after confirmation, update host from a discovery match whose certificate matches the pin [R4 §3.3]. |
| `--bundle` | — | Write a redacted zip (doctor JSON, tool log tail, `info --json`) for bug reports. |

Built so far: checks 1-12, `--ftp` and `--write-test`. `--camera` comes with M11, the other options after v0.1.
`--write-test` without `--ftp` is exit 2. With `--dry-run` nothing is stored. A no to the question skips the check; without a
terminal and `-y` it has failed with exit 7.

Checks, in order (each `ok` / `warn` / `fail` / `skip`). They follow the way to the printer: after a failure whatever
depends on it is skipped. The access code is sent only after the certificate has passed. With `--demo` and `--replay`
the checks 1-4 are skipped, because there is no network.

| # | id | Check | Source |
|---|---|---|---|
| 1 | `config` | Config parses; profile resolved; file modes | §2.3 |
| 2 | `code` | Access code present; which source | [R4 §6.3] |
| 3 | `tcp-mqtt` | TCP connect `<host>:8883` | [R3 §1] |
| 4 | `tls` | TLS 1.2 handshake; reports the SNI value that was sent (`quirks.sni`, 10-arch §10.1); chain vs bundled BBL CAs; `CN == serial`; pin; print which CA signed the leaf | [R3 §1.1, R4 §6.1] |
| 5 | `mqtt-auth` | CONNACK (5 = wrong code or serial) | [R3 §1.2] |
| 6 | `identity` | `info.get_version`: model `N1` / product name, `ota` version, `ota.sn == serial` | [R3 §5] |
| 7 | `report` | Full report (`msg: 0`) arrives after one `pushall`; time to first report | [R3 §3] |
| 8 | `developer-mode` | `fun` bit 29, else `flag3 & 0x10`; firmware ≥ 01.05.00.00 context | [R3 §4.13, §7.1] |
| 9 | `sd-card` | `home_flag` bits 8–9 | [R3 §4.12] |
| 10 | `health` | `print_error`, HMS entries, Wi-Fi signal (< -75 dBm warns) | [R3 §4.6, §4.9] |
| 11 | `ftps` (opt) | Implicit TLS on 990, login, `PBSZ 0`/`PROT P`, `LIST /` over a connection of its own; `sessionResumed` says whether the data connection resumed the TLS session, `warn` if not; `feat` is the reply to `FEAT`, asked last and only here | [R4 §1.1–1.6] |
| 12 | `ftps-write` (opt, `--write-test`) | A 1-byte file is stored, has that size and is deleted; skipped when `ftps` has failed | [R4 §1.3, §6.4] |
| 13 | `camera` (opt) | TLS on 6000, auth packet, first frame size and dimensions, time to first frame | [R4 §2.1] |
| 14 | `discovery` (opt, `--all`) | Announcement for this serial heard within 8 s; `Location` equals profile host | [R4 §3] |

**Tier:** safe; sends only `get_version` and one `pushall` (`--write-test`: confirm). `doctor` never sends a
control command to find out whether control works; it reads `fun`/`flag3`. **Exit:** 0 all ok/warn; otherwise the
code of the first failed check (3, 4, 5, 6, 7, 9, 11).

After the checks `doctor` prints the **capability matrix** (10-arch §14.6), the one place a new user sees what
works in the printer's current mode. `setup` ends with the same matrix. The camera gets its rows with M11.

```
$ bambu doctor
bambu doctor · profile mini · 192.0.2.10

  ✔ settings        valid (no config.conf, the defaults apply)
  ✔ access code     from BAMBU_ACCESS_CODE
  ✔ network         port 8883 answers in 4 ms
  ✔ certificate     TLSv1.2, signed by Bambu Lab for this serial number
  ✔ login           the printer accepts the access code
  ✔ printer         Bambu Lab A1 mini, firmware 01.08.01.00, the expected serial number
  ✔ status report   complete after 0.6 s
  ✘ developer mode  off: the printer can be watched, not controlled
      › on the printer, Settings > WLAN: LAN Only Mode on, power-cycle, then Developer Mode on
      › what that is and what it costs: bambu help setup
      › to only watch, nothing has to be done
  ✔ sd card         in place
  ✔ health          Wi-Fi -52 dBm, no messages

  1 problem · exit 9

  capability                                        works  needs
  watch: status, messages, filaments                ✔
  the light                                         ✔
  control: pause, stop, speed, temperatures, print  ✘      Developer Mode
  files: list, download                             ?      not tried: bambu doctor --ftp
  files: upload, delete                             ?      not tried: bambu doctor --ftp --write-test
```
*Names of the checks muted; `✔` success, `⚠` warning, `✘` error bold; hint lines indented, muted.* With `--verbose` the
facts behind every check follow it, one per line: the certificate with issuer, the authority that signed it, `namesSerial`
(CN == serial), the pin and the SNI sent; `control`, `fun`, `flag3`; the modules. `--json` always has them as `details`.
`--redact` hides host and serial number in both.
```json
{"schemaVersion":1,"kind":"DoctorReport","printer":"mini","ok":false,"exit":9,
 "checks":[{"id":"developer-mode","status":"fail","summary":"off: the printer can be watched, not controlled",
            "details":{"control":"SignatureRequired","fun":"3EC1AFFF9CFF","flag3":31,"firmware":"01.08.01.00"},
            "hints":["on the printer, Settings > WLAN: LAN Only Mode on, power-cycle, then Developer Mode on"]}],
 "capabilities":[{"name":"the light","available":true,"needs":""}]}
```
⚑HW: exact menu labels [R3 §7.4]; `flag3` bit meaning [R3 §4.13] — `doctor --json` prints both raw values so a
wrong detector is diagnosable from one bug report.

### 8.2 `bambu tui` and the bare command

```
bambu tui [--motion full|reduced|off] [--no-splash] [--screen dashboard|job|temps|files|log]
          [--theme NAME] [--mouse] [--record FILE.cast]                          (later)
```
Launches the dashboard specified in `30-tui.md`: the command builds `TuiDeps` (10-arch §3.1) and calls the
injected `TuiLauncher.launch(deps)`, which runs `BambuTui(deps).run()`
(picocli owns `main`; `TuiApp.main` is final and ignores args [R1 §0.3]). `Left(RunnerError)` → message on
stderr, exit 1; no tty → `error: the dashboard needs a terminal` + `› use 'bambu status --watch'`, exit 2.
The options win over `BAMBU_MOTION` and `ui.*` of `config.conf`; `--mouse` and `--theme` are only `ui.mouse` and
`ui.theme` so far. Without `--screen` it opens on the screen that was open last, and the motion level that `M` has set
holds until an option or the variable says otherwise (`state.json`; not with `--demo`, `--replay` or a printer without
a profile, which leave no trace). The splash comes only with `--motion full`; what moves at which level: 30-tui §5.
Honours `--demo` and `--replay`. Later: more names for `--screen` (filament, camera, control, mqtt, settings), and
`--record`, which maps to `RunnerConfig.recording` (asciicast) [R1 §2].
**Exit:** 0 on quit; R otherwise. In TUI mode stderr is redirected to the log file [R5 §A8].

### 8.3 Monitor

#### 8.3.1 `bambu status`  (alias `st`)

```
bambu status [--watch[=INTERVAL]] [-o human|wide|line|waybar|template|plain|json|ndjson|raw]
             [--template TEXT] [--field PATH]... [--section job,temps,filament,errors,device]
             [--cached[=MAX_AGE]] [--no-pushall]
```
| Option | Type | Default | Meaning |
|---|---|---|---|
| `--watch[=INTERVAL]` | duration, optional | off; `1s` when given bare | Stay connected and re-render on change, at most once per interval. tty: inline live view; otherwise one line / NDJSON object per change (§3.3). The interval is real time, also with `--demo-speed`. That the tool itself hangs up in the end (`--timeout`, Ctrl+C) is not shown as a state. |
| `--section` (later) | list | `job,temps,filament,errors` (`wide`: all) | Panels to show in `human`. |
| `--template` (backlog) | text | — | `{path}` placeholders from the JSON model, plus helpers `{job.remaining}` (`27m`), `{job.eta}` (`15:42`), `{state.icon}`, `{bar:10}`. |
| `--cached[=MAX_AGE]` | duration | off; `30s` bare | **Backlog (10-arch §10.7).** Do not connect: read the snapshot cache (`$XDG_CACHE_HOME/bambu-a1-mini-ctl/snapshot-<profile>.json`, 0600, redacted, written atomically by any connected long-running command: `tui`, `status --watch`, `events`, `wait`). Older than `MAX_AGE` → state `stale`, exit 4. For shell prompts: target < 10 ms native [R5 §B4 #21]. |
| `--no-pushall` (later) | flag | off | Connect and render from deltas only (diagnostics). |

**Maps to:** connect, `info.get_version` + `pushing.pushall` once, wait for the `msg: 0` report, deep-merge
deltas [R3 §1.2, §3]; fields of [R3 §4]. One-shot never repeats `pushall` within a connection. `--watch` sends `pushing.start`
after 60 s of silence [R3 §8.1].
**Tier:** safe. **Exit:** R; with `--watch` also 130.

Human (`RUNNING`):
```
$ bambu status
● RUNNING  benchy                                         mini · A1 mini · fw 01.08.01.00 · ▂▄▆█ -48 dBm

  ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━╸────────────────────  63 %
  layer 94/150 · 27m left · done ≈ 15:42 · printing · speed standard (100 %)

  Nozzle   219.8 / 220 °C                 Bed      60.1 / 60 °C
  Fans     part 100 % · heatbreak 100 %   Light    on

  Filament ▸ slot 2  PLA   ██ #F4EE2A  Bambu PLA Basic  82 %
             slot 1  PLA   ██ #FFFFFF  68 %  slot 3  PETG  ██ #1F79E5  —
             slot 4  empty
```
*State dot + word in the state colour, bold; job name bold; right header muted, Wi-Fi bars by strength;
bar = the `progress` ramp (30-tui §1.2); percent bold; second line muted except `27m left`;
temperature current bold, target muted, coloured `warning` while more than 2 °C from target; sparklines only
with `--watch` (history exists only then); `▸` marks the tray from `tray_now`; `—` = remaining unknown (`remain: -1`). At most 100 columns wide; below 72 the readings stand one per line, and the header gives up
signal, firmware and model, in that order, before the job name is cut in the middle.*

Idle, with a problem:
```
○ IDLE                                                    mini · A1 mini · fw 01.08.01.00 · ▂▄▆█ -48 dBm

  Nozzle   27.8 / 0 °C                    Bed      25.1 / 0 °C
  Light    off                            SD card  normal

  ⚠ HMS_0700_2000_0002_0001 AMS filament has run out. Please insert a new filament.
  ⚠ Developer Mode is off: read-only
```
Before the first full report: `… waiting for the first report`; values not yet known print `—`.

`-o line` (default template `{state.icon} {state} {job.percent}% L{job.layer.current}/{job.layer.total} {job.remaining} N{temps.nozzle.current} B{temps.bed.current}`):
```
● RUNNING 63% L94/150 27m N220 B60
○ IDLE N28 B25
✘ FAILED benchy 0700_8006
◌ OFFLINE
```
No colour unless `--color always` (then ANSI; for tmux use `--template` with `#[fg=…]` yourself).

`-o waybar` (one object per line; with `--watch` this is a continuous Waybar `exec` module on a single
connection, which respects the printer's small client limit [R3 §8.1]):
```json
{"text":"● 63% 27m","alt":"running","class":["bambu","running"],"percentage":63,"tooltip":"benchy\nlayer 94/150 · done ≈ 15:42\nnozzle 220/220 °C · bed 60/60 °C"}
```
`class` is one of `idle, preparing, running, paused, finished, failed, offline, readonly`; the icon is
`status.waybar-icon` in config (default a plain `●` so no Nerd Font is required).
`bambu help scripting` ships copy-paste snippets (Waybar module, tmux `status-right` with `--cached`,
starship custom command, bash `PROMPT_COMMAND`).

`--watch` without a terminal, one line per change (whole degrees; problems by their codes at the end):
```
15:14:58  RUNNING · benchy · 63 % · layer 94/150 · 27m left · nozzle 220/220 °C · bed 60/60 °C
15:16:02  PAUSE · benchy · 64 % · layer 95/150 · 26m left · nozzle 220/220 °C · bed 60/60 °C · 1200_8011
```

JSON (`kind: Status`; this is also the model `--field`, `--template`, `plain` and `events` read):
```json
{
  "schemaVersion": 1, "kind": "Status", "observedAt": "2026-12-25T15:14:58+01:00",
  "printer": {"profile":"mini","model":"A1 mini","modelCode":"N1","serial":"030XXXXXXXXXXXX","host":"192.0.2.10","firmware":"01.08.01.00"},
  "connection": {"state":"connected","complete":true,"snapshotAgeMs":412,"wifiSignalDbm":-48,
                 "developerMode":true,"controlAllowed":true},
  "state": "RUNNING",
  "stage": {"code":0,"name":"printing"},
  "job": {"name":"benchy","file":"Metadata/plate_1.gcode","type":"local","plate":1,"percent":63,
          "layer":{"current":94,"total":150},"remainingSeconds":1620,"eta":"2026-12-25T15:42:00+01:00",
          "startedAt":"2026-12-25T14:12:03+01:00","preparePercent":null,"skippedObjects":[]},
  "temps": {"nozzle":{"current":219.8,"target":220.0},"bed":{"current":60.1,"target":60.0}},
  "fans": {"partPercent":100,"heatbreakPercent":100},
  "speed": {"level":2,"name":"standard","magnitudePercent":100},
  "lights": {"chamber":"on"},
  "filament": {"active":{"source":"ams","unit":0,"slot":2,"trayId":1},
    "ams":[{"unit":0,"kind":"ams-lite","slots":[
      {"slot":1,"trayId":0,"present":true,"type":"PLA","name":"Bambu PLA Basic","profileId":"GFA00","color":"#FFFFFFFF",
       "remainPercent":68,"rfid":true,"nozzleTempMin":190,"nozzleTempMax":230,"k":0.02}]}],
    "external":{"trayId":254,"present":false,"type":null,"name":null,"profileId":null,"color":null,"remainPercent":null,
                "rfid":false,"nozzleTempMin":null,"nozzleTempMax":null,"k":null},"atToolhead":true},
  "errors": {"printError":null,"hms":[]},
  "device": {"sdCard":"normal","nozzle":{"diameterMm":0.4,"type":"stainless_steel"},
             "homed":{"x":true,"y":true,"z":true},"camera":{"recording":false,"timelapse":false}}
}
```
Field provenance: `state` ← `gcode_state`; `stage` ← `stg_cur` + table [R3 §4.2] (255 → `{"code":255,"name":"idle"}`,
unknown → `"stage <n>"`); `percent` ← `mc_percent` (forced 0 during `PREPARE`/`SLICING` [R3 §4.1]);
`remainingSeconds` ← `mc_remaining_time` × 60 (wire is minutes); `eta` = now + remaining; fans ←
`ceil(v/15*100/10)*10` [R3 §4.4]; `speed` ← `spd_lvl`, `spd_mag`; `wifiSignalDbm` ← `wifi_signal` minus `dBm`;
`sdCard` ← `home_flag` bits 8–9 → `none|normal|abnormal|readonly`; `homed` ← bits 0–2; `developerMode` ←
`!signatureRequired` [R3 §4.13]; `active` ← `tray_now` (254 → `{"source":"external"}`, 255 → `null`);
`kind` ← `get_version` module `ams_f1/0` → `ams-lite` [R3 §4.7]; `atToolhead` ← `hw_switch_state != 0`.
`snapshotAgeMs` ← age of the last report; `errors.printError` is as in `HmsList` (§8.3.4), an entry of
`errors.hms` as in the events (§8.3.3), and the routine code of the first-layer inspection is left out; `job` stays after the job has ended (look at `state`), its `eta` is then
`null`; an empty slot and an empty external spool have every key, with `null` values.
Numbers are parsed leniently (number or numeric string) [R3 §4]. `chamber_temper`, aux and chamber fans are
omitted on `N1`.

#### 8.3.2 `bambu wait`

```
bambu wait [--for CONDITION]... [--any] [--deadline DURATION] [--progress]
```
| Option | Default | Meaning |
|---|---|---|
| `--for` | `finished` | Repeatable; all must hold (`--any`: first one). Conditions below. |
| `--deadline` | none (waits forever) | Deadline for the wait itself → exit 124. The global `--timeout` is the deadline of the whole invocation and also yields 124 (§2.1). |
| `--progress` | on for tty | One updating line on stderr: `◐ waiting for finished · RUNNING 63 % · 27m left`. |

Conditions (all read documented fields): `finished` (`FINISH`; `FAILED` or a cancel marker → exit 8),
`idle`, `paused`, `running`, `state=<GCODE_STATE>`, `layer=N` (≥), `percent=N` (≥), `nozzle=T` / `bed=T`
(within ±2 °C, held 3 s), `temps` (both targets reached), `cool` (nozzle ≤ 50 and bed ≤ 35; thresholds in
config), `stage=<name|code>`, `connected`, `no-errors` (`print_error == 0` and no HMS).
**Maps to:** subscription only; `gcode_state`, `layer_num`, `mc_percent`, `*_temper`, `stg_cur` [R3 §4].
**Tier:** safe. **Exit:** 0 met · 8 job failed/cancelled while waiting for `finished` · 124 deadline · 4 lost
connection for longer than `wait.reconnect-grace` (default 2 m; reconnects with 1→30 s backoff [R3 §8.1]) · 130.

```
$ bambu print benchy.gcode.3mf -y && bambu wait --for finished && systemctl suspend
✔ finished · benchy · 1h 31m 12s
```
```json
{"schemaVersion":1,"kind":"WaitResult","met":true,"conditions":[{"for":"finished","met":true}],"waitedSeconds":5472,"state":"FINISH","job":{"name":"benchy"}}
```

#### 8.3.3 `bambu events`

```
bambu events [stream] [--filter TYPE[,TYPE…]] [--since-connect] [-o ndjson|human|template] [--template TEXT]
             [--on TYPE=COMMAND]... [--notify[=TYPE,…]] [--hooks] [--until TYPE] [--progress-step 5]
bambu events list
bambu events test <TYPE> [--on …] [--notify] [--hooks]
```
| Option | Default | Meaning |
|---|---|---|
| `--filter` | all | Types or globs (`job.*`, `hms.*`). |
| `--on TYPE=COMMAND` | — | Run a command when the event fires. `COMMAND` is split with shell-word rules into an **argv and executed without a shell**; `{placeholders}` are substituted per argument. Repeatable. |
| `--notify[=TYPES]` | off; bare = `job.finished,job.failed,job.paused,hms.raised` | Desktop notification: `notify-send` if on `PATH`, else OSC 9 + bell on stderr's tty. |
| `--hooks` | off | Also run the `hooks { }` section of the config (below). `bambu events --hooks -q` is the long-running "notifier" process; a systemd user unit example ships in `bambu help scripting`. |
| `--until TYPE` | — | Exit 0 after the first matching event. |
| `--progress-step` | `5` | Emit `job.progress` every N percent (0 = every change). |
| `--since-connect` | off | Emit a synthetic `snapshot` event first (current `Status`). |

Event types. These strings are the CLI's output names for core's `PrinterEvent` cases (10-arch §5.6: `LinkChanged`,
`GcodeStateChanged`, `JobStarted`, `JobPaused`, `JobResumed`, `JobEnded`, `LayerChanged`, `HmsRaised`, …); the
diffing is done once, in core's `Differ`, and `cli` only maps a case to its string (`docs/design/00-contracts.md` has
the mapping). Rules from [R2 §7.4]:

| Type | Fires when | Source fields |
|---|---|---|
| `connected` / `disconnected` | session state changes | transport |
| `state.changed` | `gcode_state` changes | `gcode_state` [R3 §4.1] |
| `job.started` | `* → PREPARE`, or `IDLE/FINISH/FAILED → RUNNING` | same |
| `job.paused` / `job.resumed` | `RUNNING ↔ PAUSE`; payload carries the pause reason from `stg_cur` (6 runout, 16 user, 35 clog …) | `stg_cur` [R3 §4.2] |
| `job.finished` | `→ FINISH` | |
| `job.failed` | `→ FAILED`; `cancelled: true` when `print_error == 0x0300400C` | [R3 §4.6] |
| `job.progress` | `mc_percent` crosses a step | |
| `layer.changed` | `layer_num` changes | |
| `stage.changed` | `stg_cur` changes | |
| `temp.reached` | actual within ±2 °C of a non-zero target for 3 s | `*_temper` [R3 §4.3] |
| `filament.changed` | `tray_now` changes | [R3 §4.7] |
| `filament.runout` | `stg_cur == 6` | |
| `hms.raised` / `hms.cleared` | entry appears/disappears in `hms[]` (routine `0C00_0300_0003_000B` ignored) | [R3 §4.6] |
| `error.raised` / `error.cleared` | `print_error` ≠ 0 / back to 0 | |
| `speed.changed`, `light.changed`, `sdcard.changed`, `control.changed` | `spd_lvl`, `lights_report`, `home_flag` 8–9, `signatureRequired` | [R3 §4.5, §4.9, §4.12, §4.13] |
| `log` | `mc_print.push_info` line (off unless filtered in) | [R3 §3] ⚑HW |

**Maps to:** subscribe `device/<SERIAL>/report`; no publishes after the initial `get_version` + `pushall`.
**Tier:** safe (hooks run user-configured commands only). **Exit:** R, 130; hook failures are logged, never fatal.

```
$ bambu events --filter 'job.*,hms.*'
{"schemaVersion":1,"type":"job.started","at":"2026-12-25T14:12:03+01:00","printer":"mini","job":{"name":"benchy","plate":1},"state":"PREPARE"}
{"schemaVersion":1,"type":"job.progress","at":"2026-12-25T14:31:40+01:00","printer":"mini","job":{"name":"benchy","percent":25,"layer":{"current":37,"total":150},"remainingSeconds":4080}}
{"schemaVersion":1,"type":"hms.raised","at":"2026-12-25T14:40:02+01:00","printer":"mini","hms":{"code":"HMS_0700_2000_0002_0001","severity":"serious","module":"ams","message":"AMS filament has run out. Please insert a new filament."}}
{"schemaVersion":1,"type":"job.finished","at":"2026-12-25T15:43:15+01:00","printer":"mini","job":{"name":"benchy","elapsedSeconds":5472}}
```
`-o human`: `15:43:15  ✔ job.finished   benchy · 1h 31m 12s` (*time muted, glyph by severity, type accent*).

Hook environment for `--on` and config hooks: `BAMBU_EVENT`, `BAMBU_EVENT_JSON` (the full line), `BAMBU_PRINTER`,
`BAMBU_STATE`, `BAMBU_JOB_NAME`, `BAMBU_JOB_PERCENT`. Placeholders: `{type}`, `{job.name}`, `{job.percent}`,
`{job.elapsed}`, `{hms.code}`, `{hms.message}`, `{state}`. Hooks run one at a time per event, 30 s timeout,
stdout/stderr to the log. The access code is never in the environment of a hook.

```hocon
hooks {
  done   { on = ["job.finished"],               run = ["notify-send", "-i", "printer", "Print finished", "{job.name} · {job.elapsed}"] }
  failed { on = ["job.failed", "hms.raised"],   run = ["/home/me/bin/pushover", "{type}: {job.name} {hms.message}"] }
  lights { on = ["job.finished"],               run = ["bambu", "light", "off"] }
}
```

#### 8.3.4 `bambu hms`

```
bambu hms [list] [--all] [--severity fatal|serious|common|info] [--exit-code]
bambu hms explain <CODE> [--open] [--lang en]
bambu hms dismiss [-y]                                                  (v1, ⚑HW)
```
| Subcommand | Maps to |
|---|---|
| `list` | `hms[]` → `HMS_{attr>>16:04X}_{attr&0xFFFF:04X}_{code>>16:04X}_{code&0xFFFF:04X}`; module `(attr>>24)&0xFF`, severity `code>>16`; plus `print_error` as `XXXX_XXXX` [R3 §4.6]. `--all` includes routine entries. Text from the bundled table (generated at build time from the Bambu endpoint, filtered to `A1MINI` + generic; never fetched at run time [R3 §4.6]). |
| `explain` | Offline lookup of any HMS or print-error code (§2.4 syntaxes): text, module, severity, wiki URL pattern `https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/<code>`. `--open` runs `xdg-open`. Unknown code → still decodes module/severity, exit 0 with `text: null`. |
| `dismiss` | `print.clean_print_error` with `subtask_id` and `print_error` [R3 §6.1, MEDIUM]. Tier confirm. **Backlog:** core has no `Command` case for it yet (10-arch §5.5); it gets one, with a catalog row, only after the wire command is verified on hardware (ROADMAP backlog). Until then it is not implemented. |

**Exit:** R (W for `dismiss`). `list --exit-code` exits 6 when any entry above `info` severity is active (for scripts).

```
$ bambu hms
SEVERITY  CODE                      MODULE  MESSAGE
⚠ serious HMS_0700_2000_0002_0001   ams     AMS filament has run out. Please insert a new filament.
✘ error   0700_8006                 ams     (print error) Failed to feed filament into the toolhead.
› bambu hms explain 0700_8006      › after fixing the cause: bambu resume
```
```json
{"schemaVersion":1,"kind":"HmsList","items":[{"code":"HMS_0700_2000_0002_0001","attr":117448704,"rawCode":131073,
  "module":"ams","severity":"serious","message":"AMS filament has run out. Please insert a new filament.",
  "wikiUrl":"https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/0700_2000_0002_0001"}],
 "printError":{"code":"0700_8006","value":117473286,"message":"Failed to feed filament into the toolhead."}}
```
(Message texts in mocks are illustrative; real texts come from the generated table.)

#### 8.3.5 `bambu info`

```
bambu info [--modules] [--capabilities]
```
**Maps to:** `info.get_version` reply `info.module[]` (`ota`, `esp32`, `mc`, `th`, `ams_f1/0`) [R3 §5];
`upgrade_state` (read-only, `new_version_state`) [R3 §4.10]; `fun`/`fun2`/`flag3`/`home_flag` capability bits
[R3 §4.12, §4.13]; `nozzle_diameter`, `nozzle_type`, `net`, `ipcam`, `xcam` [R3 §4.9, §4.11].
No firmware update command exists by design [R3 §6.14]. **Tier:** safe. **Exit:** R.

```
$ bambu info --modules
A1 mini (N1) · "Workshop Mini"                     serial 030XXXX…XXXX · 192.0.2.10 · Wi-Fi -48 dBm
  Firmware   01.08.01.00 (up to date as far as the printer knows; LAN mode cannot check)
  Nozzle     0.4 mm stainless steel        SD card   normal        Camera  720p, recording off, timelapse off
  Control    Developer Mode on (fun 3EC18FFF9CFF)
  Features   auto-recovery on · filament tangle detect on · sound on · AMS auto-refill off

MODULE     VERSION       HARDWARE   SERIAL
ota        01.08.01.00   —          030XXXX…XXXX
esp32      01.11.30.45   AP05       …
mc         00.00.32.18   MC02       …
th         00.00.10.22   TH01       …
ams_f1/0   00.00.07.94   AMS_F102   …
```
JSON: `{"kind":"DeviceInfo","model":…,"firmware":…,"modules":[{"name","swVer","hwVer","serial"}],"capabilities":{"signatureRequired":false,"setBedTempCommand":true,"partSkip":true,…},"raw":{"fun":"…","fun2":"…","flag3":0,"homeFlag":0}}`.
(Version strings in the mock are illustrative.)

### 8.4 Print

#### 8.4.1 `bambu print`

```
bambu print <FILE | sd:/REMOTE> [--plate N] [--ams-map MAP | --no-ams] [--bed-type auto|cool_plate|eng_plate|hot_plate|textured_plate]
            [--[no-]bed-leveling] [--[no-]flow-cali] [--[no-]vibration-cali] [--[no-]timelapse]
            [--skip-objects ID,…] [--remote-name NAME] [--remote-dir /] [--keep-existing] [--no-upload]
            [--no-preflight] [--upload-while-printing]
            [--wait[=finished|started]] [--deadline DURATION] [-y]
```
| Option | Type | Default | Meaning / wire field [R3 §6.5] |
|---|---|---|---|
| `<FILE>` | local path or `sd:` remote path | required | Local: sliced `.gcode.3mf` / `.3mf`. `sd:/…`: already on the card, no upload. The tool fetches it into a temporary file, looks into that and deletes it. Completion: local files. |
| `--plate N` | int ≥ 1 | the only plate; else a prompt (never with `--dry-run`); without a terminal the lowest index, with a warning | `param: "Metadata/plate_N.gcode"`. Plates are enumerated from ZIP entries `^Metadata/plate_(\d+)\.gcode$`, never assumed to be 1 [R4 §4.2]. |
| `--ams-map MAP` | `f=slot,…` or positional list | auto (below) | `ams_mapping` array: index = filament id − 1, value = global tray, `-1` unused, `254` external. Examples: `1=2,2=ext`, or `2,-,ext` (positional, `-` = unused). |
| `--no-ams` | flag | off | `use_ams: false`, print from the external spool. Mutually exclusive with `--ams-map` (ArgGroup). A warning when the plate has several filaments. |
| `--bed-type` | enum | `auto` | `bed_type`. |
| `--[no-]bed-leveling` | negatable | on | `bed_leveling` + `auto_bed_leveling: 0/1`. Turning it off is a point of the checklist [R3 §8.2]. |
| `--[no-]flow-cali` | negatable | off | `flow_cali` + `extrude_cali_flag`. |
| `--[no-]vibration-cali` | negatable | off | `vibration_cali`. |
| `--[no-]timelapse` | negatable | off | `timelapse`. |
| `--skip-objects` | int list | — | `skip_objects` (ids = `identify_id` in `slice_info.config`). Refused (exit 6) when the plate has no such object, when nothing would be left, or when the slicer has not labelled the objects. |
| `--remote-name` | file name | sanitised local name | Name on the card; must end `.gcode.3mf` or `.3mf`. The name of the local file is cut to 60 characters before its ending, with `_` for what a FAT card does not take and for `%` and `#`, which mean something in a URL. |
| `--remote-dir` | remote dir | `/` | Upload directory. |
| `--keep-existing` | flag | off | Fail (exit 6) instead of replacing a same-named remote file. Default is delete-then-store [R4 §1.3]. |
| `--no-upload` | flag | off | The file is already at the remote path. It must have the size of the local file, which the checks are about, and is then fetched and compared byte by byte; with `--no-preflight` only the size is compared, and a warning says so. |
| `--no-preflight` | flag | off | No summary. An `sd:` file is not fetched either, so `--plate` and `--ams-map` or `--no-ams` must say what is in it, and `core` refuses it without `--force`: nobody knows which printer it is for. The checks of `core` always stay. |
| `--upload-while-printing` | flag | off | During a job: upload after a question, say how to start the file later, and stop there (exit 0, `command` is `null`). Without it a job is exit 6 before anything is uploaded [R4 §1.3]. |
| `--wait[=WHEN]` | enum | off; bare = `finished` | After the start: `started` waits for `RUNNING`; `finished` for `FINISH`. A print that ends any other way is exit 8; `--deadline <DURATION>` bounds the wait, exit 124. The session reconnects meanwhile. The print goes on whatever ends the wait. |
| `--raw-gcode` | flag | off | Not in v0.1. Experimental: `<FILE>` is a plain `.gcode`; uses `print.gcode_file` [R3 §6.6]. ⚑HW |

Flow [R4 §4.4]:
1. **Inspect** the local file (same data as `bambu inspect`).
2. **Connect**, wait for a fresh report. What `core` refuses (Developer Mode, a job, the card, model, nozzle) is
   refused now, before a question, a download or an upload; the guard judges the complete command again in step 4.
   Active HMS and print errors are warnings.
3. **Map filaments** (auto unless given): for each filament the plate uses, candidates are trays with the same
   `tray_type`; prefer equal `tray_info_idx`, then smallest RGB distance to the sliced colour. Exactly one
   filament and no AMS → external spool (`use_ams: false`). A tie, or one spool that suits two filaments → a numbered
   choice per filament on the terminal (`cli.Tty`); with `--dry-run`, `--no-input` or no terminal → exit 6
   `› pass --ams-map`. No spool of the material → exit 6. A spool of another material, which only `--ams-map` or
   `--no-ams` can name, → exit 6 unless `--force` is given. A wrong mapping does not fail on the printer,
   it pauses and waits [R3 §6.5], hence the strictness.
4. **Preflight summary** and confirmation (tier `confirm`; a guessed mapping or `--no-bed-leveling` turns it into
   a checklist: each line must be acknowledged, `-y` acknowledges all). The summary goes where the question goes: to the
   terminal, or with `-y` to stdout for people. A file sliced for another model or
   nozzle is refused (`model_mismatch`, `nozzle_mismatch`) unless the global `--force` is given, which makes the confirmation typed (`force`).
5. **Upload** over FTPS: `DELE` (ignore 550) → `STOR` → accept 226 or 426 → `SIZE` must equal the local size
   [R4 §1.3, §1.7]. Progress on stderr. A local file that has changed since step 1 is refused.
6. **Start**: a slot that no longer holds what the summary said ends the command, and so does a file on the card whose
   size or listed date is not what it was when it was fetched (`sd:`, `--no-upload`; `core.files.PrintFile`). The
   listing has minutes at best, and there is no checksum command that is known to work on the A1 [R4 §1.2]; the
   summary says so under `Not checked`, as it does for a 3MF without a checksum of its G-code. Else publish `project_file` with
   `url: "file:///sdcard/<path>"`, `subtask_name` = name without
   extension, ids `"0"`, `md5: ""`, `layer_inspect: false` (no lidar) [R3 §6.5, R4 §4.4].
7. **Observe**: `gcode_state` becomes `PREPARE` or `RUNNING` (60 s). A job of another name is a warning.

⚑HW Not in v0.1, because only gate G3 can show whether they are needed: when step 7 fails without an explicit rejection,
`url: "ftp:///<path>"`, then
additionally sending `bed_levelling` [R3 §6.5]. The variant that worked would be stored per profile
(`state.json`: `profiles.<name>.learned.projectUrl`; pin it with `profiles.<name>.quirks.project-url`) and reported
in `CommandResult.warnings`.

**Tier:** confirm. **Exit:** W + 8 and 124 (with `--wait`). A failure after a completed upload keeps
the file and says how to start it without another upload.

```
$ bambu print benchy.gcode.3mf
╭ Preflight · benchy.gcode.3mf ──────────────────────────────────────────────────────────╮
│ Plate       1 (the only one)                                                           │
│ Sliced for  A1 mini (N1) ✔                                                             │
│ Nozzle      0.4 mm ✔                                                                   │
│ Estimate    1h 30m 30s · 150 layers · 23.45 g                                          │
│ Filament    #1 PLA ██ #F4EE2A 23.45 g → slot 2 PLA ██ #F4EE2A 82 % left  ✔             │
│ Options     bed leveling on · flow cali off · vibration cali off · timelapse off ·     │
│             bed type auto                                                              │
│ File        → /benchy.gcode.3mf · 2.0 MB · replaces the existing file                  │
│ Warning     ⚠ slicer: bed_temperature_too_high_than_filament                           │
╰────────────────────────────────────────────────────────────────────────────────────────╯
Print "benchy", plate 1? This heats the bed and the nozzle and moves all axes. The build plate must be empty.
  1/1 The filament sources were guessed: filament 1 from slot 2 (PLA). OK? [y/N] y
Print "benchy", plate 1? [y/N] y
↑ benchy.gcode.3mf  ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━  1.9/2.0 MB  148 kB/s  0:01
✔ benchy.gcode.3mf → /benchy.gcode.3mf  2.0 MB in 13.4 s, size verified
✔ print started · PREPARE                         benchy · 0 %
› follow it: bambu status --watch
```
*Panel border `border` role, rounded, at most 100 columns; labels muted; `✔` success, `✘` error;
swatches in the filament's own colour. Not in v0.1: with kitty/iTerm2 graphics and width ≥ 110 the
plate thumbnail (`Metadata/plate_N.png`, PNG decoder is native-safe [R1 §11]) is drawn left of the panel via
`pixelImage`; half-block fallback otherwise; never when piped. `bambu inspect --thumbnail` shows it.*

```json
{"schemaVersion":1,"kind":"PrintResult","dryRun":false,"file":"benchy.gcode.3mf","remotePath":"/benchy.gcode.3mf","plate":1,
 "preflight":{ "…": "same object as bambu inspect --json, plate filtered; null when nobody has looked" },
 "mapping":[{"filament":1,"type":"PLA","color":"#F4EE2AFF","slot":2,"trayId":1,"match":"profile+color"}],"guessed":true,
 "upload":{"bytes":1992114,"seconds":13.4,"verified":true,"skipped":false},
 "command":{"kind":"CommandResult","command":"print","sent":[…],"ack":{…},"observed":{"reached":true,"state":"PREPARE"}},
 "waited":{"for":"finished","met":true,"state":"FINISH","seconds":5430.0},"warnings":[]}
```

#### 8.4.2 `bambu inspect`

```
bambu inspect <FILE.3mf> [--plate N] [--thumbnail[=FILE.png]] [--objects] [--printer-check]
```
Offline. **Maps to:** ZIP entries + `Metadata/slice_info.config` (`prediction` seconds, `weight` grams,
`printer_model_id`, `nozzle_diameters`, `filament@id/type/color/used_g/used_m/tray_info_idx`, `object@identify_id/name`,
`warning@msg`, `label_object_enabled`), G-code header fallback, `Metadata/plate_N.gcode.md5` [R4 §4.2, §4.3].
XML parsed with DTDs and external entities disabled; entry sizes capped [R4 §4.3]. `--printer-check` connects
and adds the `model-match` verdict and a proposed mapping. `--thumbnail` bare = draw in the terminal;
with a file = write the PNG. **Tier:** safe. **Exit:** 0, 2, 6 (`not_printable`), R with `--printer-check`.

```
$ bambu inspect cube+clip.gcode.3mf --objects
cube+clip.gcode.3mf · sliced with BambuStudio 02.02.00.85 · for A1 mini (N1), 0.4 mm nozzle
PLATE  TIME        WEIGHT   LAYERS  FILAMENTS                                             OBJECTS  SUPPORT  SKIPPABLE
1      1h 30m 30s  23.45 g  150     #1 PLA ██ #F4EE2A 23.45 g                                   1  no       yes
3      42m 10s     9.10 g   80      #1 PLA ██ #F4EE2A 6.00 g · #2 PETG ██ #1F79E5 3.10 g        2  yes      yes

Objects on plate 1:  123 benchy.stl
Objects on plate 3:  206 clip.stl   311 cube.stl
```
JSON `kind: ThreeMfInfo`: `{"file","sliced":true,"slicer":{"client","version"},"plates":[{"index","predictionSeconds","weightGrams","printerModelId","nozzleDiameters","layers","supportUsed","labelObjects","gcodeBytes","gcodeMd5","filaments":[{"id","profileId","type","color","usedGrams","usedMeters"}],"objects":[{"id","name","skipped"}],"warnings":[…]}]}`.
`--printer-check` adds `"printerCheck":{"printer","modelCode","nozzleDiameterMm","plates":[{"index","fits","problems":[{"code","message"}],"mapping":[…]}]}`
with the codes of section 6 and the mapping entries of `PrintResult` (§8.4.1); it does not change the exit code. `--thumbnail` is
for one plate, and drawing needs a terminal with colours. `--redact` hides the names of the file and of the objects.

#### 8.4.3 `bambu pause` / `bambu resume` / `bambu stop`

```
bambu pause  [--no-wait]
bambu resume [--no-wait] [-y]
bambu stop   [-y] [--no-wait]
```
| Command | Maps to [R3 §6.1] | Guards | Tier | Observed |
|---|---|---|---|---|
| `pause` | `{"print":{"sequence_id":"N","command":"pause","param":""}}`, QoS 1 | dev-mode, state ∈ `RUNNING, PREPARE` (⚑HW: whether the printer honours it in `PREPARE`) | **safe**: never asks, no `-y` needed, works without a tty | `gcode_state == PAUSE` |
| `resume` | `… "command":"resume" …`, QoS 1 | dev-mode, `PAUSE`; if `print_error ≠ 0` or HMS active: shows them and asks `[y/N]` (`hms-clear`) | caution (asks only when errors are active) | `RUNNING` |
| `stop` | `… "command":"stop" …`, QoS 1 | dev-mode, state ∈ `RUNNING, PAUSE, PREPARE, SLICING` | typed: the word `stop` | state ∈ `FAILED, IDLE, FINISH` |

**Exit:** W. `pause` in `PAUSE` and `resume` in `RUNNING` → exit 0 with `ℹ already paused` / `ℹ already running` (idempotent
for scripts); any other wrong state → exit 6, also for `stop` when no job is active.

```
$ bambu pause
✔ pause acknowledged · PAUSE after 1.2 s          benchy · 63 % · layer 94/150

$ bambu stop
Stop "benchy" at 63 % (layer 94/150)? This cannot be resumed.
Type stop to confirm: stop
✔ stop acknowledged · FAILED after 2.4 s
› the bed and nozzle stay hot for a while: bambu temp
```
JSON: `CommandResult` (§3.2) with `command` = `pause|resume|stop` and `job` `{name, percent, layer}`.

#### 8.4.4 `bambu speed`

```
bambu speed [silent|standard|sport|ludicrous|1|2|3|4]
```
No argument: show (`Speed    standard (100 %)`). **Maps to:** `print.print_speed` with `param` as a **string** `"1".."4"`; state `spd_lvl`,
`spd_mag` [R3 §4.5, §6.2]. **Guards:** dev-mode, `job-active` (only meaningful during a job; otherwise exit 6).
**Tier:** safe. **Exit:** W.
```
$ bambu speed sport
✔ speed sport (124 %) · was standard
```
*The percentage is the reported `spd_mag`, never a hardcoded table [R3 §4.5].*
JSON show: `{"kind":"Speed","level":2,"name":"standard","magnitudePercent":100,"settable":true}`; `settable` is the verdict of the
guard for another speed now. Set: `CommandResult`.

#### 8.4.5 `bambu skip`

```
bambu skip <OBJECT_ID>... [-y]          bambu skip --list [--file FILE.3mf]
```
**Maps to:** `print.skip_objects` with `obj_list: [ids]`; state `s_obj`; capability `fun` bit 49 [R3 §6.3, §4.13].
`--list` shows objects with ids and skipped state: names from the local 3MF (`--file`, or the cached copy of
the running job, or `/data/Metadata/slice_info.config` over FTPS ⚑HW [R4 §1.3 #5]); without a name source it
lists ids from `s_obj` only. **Guards:** dev-mode, `job-active`, ids must exist when names are known.
**Tier:** confirm (irreversible for that object). **Exit:** W.
```
$ bambu skip 311
Skip object 311 "cube.stl" for the rest of this job? [y/N] y
✔ skip acknowledged · skipped objects: 311
```

#### 8.4.6 `bambu calibrate`

```
bambu calibrate [--bed-leveling] [--vibration] [--motor-noise] [--all] [--wait] [--deadline DURATION] [-y]
```
Default without flags: `--bed-leveling --vibration`. **Maps to:** `print.calibration` with `option` bitmask:
bit 1 bed leveling, bit 2 vibration compensation, bit 3 motor noise (`6` default, `14` with motor noise)
[R3 §6.9]. **Guards:** dev-mode, idle-only. **Tier:** confirm ("runs several minutes, heats the bed and
moves all axes; the bed must be clear"). **Exit:** W. Progress is visible as `stg_cur` stages; `--wait`
blocks until `stg_cur` returns to idle (255) and prints each stage as it starts.
```
$ bambu calibrate --wait
Run bed leveling + vibration compensation on mini? Takes several minutes; the bed must be empty. [y/N] y
✔ calibration acknowledged
  ◐ homing toolhead … ✔   ◐ auto bed leveling … ✔   ◐ sweeping XY mech mode … ✔
✔ calibration finished in 6m 12s
```

### 8.5 Hardware

#### 8.5.1 `bambu temp`

```
bambu temp [show] [--watch]                                          (--watch: v1)
bambu temp set [--nozzle <°C>] [--bed <°C>] [--wait] [--via auto|command|gcode] [-y]          (--wait: v1)
bambu temp preheat <PRESET | slot:N> [--wait]                         (v1)
bambu temp off                                                       alias: cooldown
```
| Subcommand | Maps to | Guards / tier |
|---|---|---|
| `show` | `nozzle_temper`, `nozzle_target_temper`, `bed_temper`, `bed_target_temper` [R3 §4.3]. `--watch`: live line with `dualSparkline`. No chamber on the A1 mini. `uikit.views.TempCard`. | safe |
| `set` | At least one of `--nozzle`/`--bed` (ArgGroup, multiplicity 1, non-exclusive). `--via auto`: bed → `print.set_bed_temp {"temp":N}` when `fun` bit 39 is set, else `gcode_line "M140 S<N>\n"`; nozzle → `print.set_nozzle_temp {"extruder_index":0,"target_temp":N}`, and if the target is not observed within 5 s, `gcode_line "M104 S<N>\n"` [R3 §6.4]. The path that worked is remembered per profile (`state.json` `learned.tempPath`; pin it with `quirks.temp-path`). ⚑HW | dev-mode; `limits` (nozzle ≤ 300, bed ≤ 80, exit 6 above). Allowed in every state. Both targets are allowed and confirmed before the first one is sent, nozzle first; when the second one fails, stderr says for people what has been done already. Tier caution: asks `[y/N]` above the soft maximum (`safety.nozzle-soft-max` 280, `safety.bed-soft-max` 70) and whenever a job is active (changing targets mid-job ruins layers [R3 §8.2]); `-y` for scripts. |
| `preheat` | `set` with values from `presets.<name>` in config (shipped defaults: `pla` 220/60, `petg` 250/70, `tpu` 230/35; plain conventions, editable; the same table the TUI Temps screen uses), or from `slot:N` → that tray's `nozzle_temp_max` and `bed_temp` [R3 §4.7]. | as `set` |
| `off` | `Cooldown`: `M104 S0` + `M140 S0` (or the dedicated commands). | dev-mode; safe; idle-only (while a job is active use `temp set --nozzle 0 --bed 0`, which asks) |

`--wait` blocks until within ±2 °C for 3 s (like `wait --for temps`), progress line on stderr.
Observed field: `*_target_temper` equals the request. **Exit:** W; 124 with `--wait --deadline <DURATION>`.

```
$ bambu temp
Nozzle   27.8 °C  → off         Bed      25.1 °C  → off

$ bambu temp set --nozzle 220 --bed 60 --wait
✔ nozzle target 220 °C · bed target 60 °C
  ◐ nozzle 143.2 / 220 °C  ━━━━━━━━━━━━━╸───────    bed 48.0 / 60 °C  ━━━━━━━━━━━━━━━━╸────
✔ temperatures reached in 1m 48s
⚠ heaters are on with no job running; they will stay on: bambu temp off
```
*Bars use `ColorRamp.Heat`; the idle-heater warning is printed whenever targets are non-zero and the state is idle [R3 §8.2].*
JSON show: `{"kind":"Temps","nozzle":{"current":27.8,"target":0.0},"bed":{"current":25.1,"target":0.0},"limits":{"nozzleMax":300,"bedMax":80}}`.

#### 8.5.2 `bambu fan`

```
bambu fan [show]
bambu fan set <PERCENT | off | max> [--fan part|aux|chamber]
```
**Maps to:** show: `cooling_fan_speed`, `heatbreak_fan_speed` (strings 0–15 → percent, rounded up to 10 %)
[R3 §4.4]. set: `gcode_line "M106 P1 S<v>\n"` with `v = ceil(255 * pct / 100)` after rounding `pct` to a
multiple of 10; `P2` aux, `P3` chamber [R3 §6.4]. On `N1`, `aux` and `chamber` → exit 10 (not fitted).
The heat-break fan is firmware-controlled and read-only. **Guards:** dev-mode; allowed in every state.
**Tier:** caution: runs when idle, asks `[y/N]` while a job is active (`-y` for scripts). **Exit:** W.
```
$ bambu fan set 60
✔ part fan 60 % (was 100 %)
ℹ the slicer's G-code will change the fan again on the next layer
```
JSON show: `{"kind":"Fans","part":{"percent":100,"raw":15,"settable":true},"heatbreak":{"percent":100,"raw":15,"settable":false}}`.

#### 8.5.3 `bambu light`

```
bambu light [show | on | off | toggle | flash]
```
**Maps to:** `system.ledctrl` with `led_node`, `led_mode` (`on|off|flashing`) and the four timing fields
`led_on_time`, `led_off_time`, `loop_times`, `interval_time`, which are always sent [R3 §6.7], with fixed values: `--node` and
options for the timing of `flash` are backlog, `Command.SetLight` carries neither. State:
`lights_report[].mode`. The only node on the A1 family is `chamber_light` (the toolhead LED) [R3 §4.9].
**Guards:** none. This is the one control command that works with Developer Mode off [R3 §7.2], so it does
**not** fail with exit 9. **Tier:** safe. **Exit:** R + 6. `toggle` needs to know how the light is: when the printer has not said, it is a usage error
(exit 2) that asks for `on` or `off`.
```
$ bambu light toggle
✔ light on (was off)
```
JSON show: `{"kind":"Lights","items":[{"node":"chamber_light","mode":"on"}]}`.

#### 8.5.4 `bambu home`

```
bambu home [--x-only] [-y]
```
**Maps to:** `gcode_line "G28\n"`; `--x-only` → `"G28 X\n"` [R3 §6.4]. Observed: `home_flag` bits 0–2 and
`stg_cur` 13 (homing toolhead). **Guards:** dev-mode, idle-only, in every form (Studio sends `G28 X` during a job;
this tool does not: no motion while a job is active or paused, 10-arch §8.3). **Tier:** confirm: `Home all axes? The nozzle probes the bed: remove
any finished part first. [y/N]` [R3 §8.2]. Never run implicitly by another command. **Exit:** W.
```
$ bambu home
Home all axes on mini? The nozzle will probe the bed: make sure the plate is empty. [y/N] y
✔ homing acknowledged   ◐ homing toolhead … ✔ homed X Y Z in 28 s
```

#### 8.5.5 `bambu jog`

```
bambu jog [--x <MM>] [--y <MM>] [--z <MM>] [--speed <MM/MIN>] [-y]
bambu jog <AXIS><±MM>...                         e.g.  bambu jog x+10 z+5
```
| Option | Type | Default | Meaning |
|---|---|---|---|
| `--x/--y/--z`, or `x+10` tokens | signed decimal, 0.1 mm steps | — | Relative move; at least one. Each axis ≤ `safety.jog-max-step-mm` (10 mm, Studio's largest button) per invocation [R3 §8.2]. |
| `--speed` | int | `3000` for X/Y, `900` for Z (tool defaults, tune on hardware) | Feed rate `F`. |

**Sign convention (normative):** positive X = toolhead right; positive Y = toolhead towards the back of the
plate (the bed moves forward); positive Z = nozzle away from the bed. These are the axes of the slicer's own G-code
(Bambu's A1 mini end G-code lifts the nozzle with `G1 Z{max_layer_z + 100.0}`), so the value goes into the G-code
**unchanged**. Studio negates Y and Z on bed slingers (`DevAxisCtrl.cpp:48-53`) only because its pad counts the other
way round: its "up" button passes `-10` (`StatusPanel.cpp`, `on_axis_ctrl_z_up_10`), which becomes `G1 Z10.0`. Copying
the negation without that convention would drive the nozzle into the bed. ⚑HW: the first hardware test is `jog z+1` and
`jog y+1` with a hand on the power switch; the convention is pinned by a unit test on the emitted G-code.

**Maps to:** one `gcode_line` per axis, the full Studio wrapper (soft endstops stay enabled) [R3 §6.4]:
```
M211 S \nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 X10.0 F3000\nM1002 pop_ref_mode\nM211 R\n
```
**Guards:** dev-mode, idle-only, `homed`, `limits` (step cap and the per-second travel budget of `JogGate`:
one jog in flight at a time, so a shell loop cannot queue motion). None of them has an override; `--force` does not
apply. **Tier:** caution (idle is the only state it runs in, so it does not ask; `home` is the command that asks
about the bed). **Exit:** W.
```
$ bambu jog z+10
✔ moved Z +10.0 mm (nozzle away from bed)
$ bambu jog x+50
error: 50 mm is more than the 10 mm allowed per jog
› repeat smaller moves; the limit protects against crashing into the frame
$ bambu jog z-1                      # right after power-on
error: cannot jog Z: the X, Y and Z axes are not homed
› bambu home   (the nozzle probes the bed: clear the plate first)
```
JSON: `CommandResult` + `"moves":[{"axis":"Z","requestedMm":10.0,"gcodeMm":10.0,"feed":900}]`.

#### 8.5.6 `bambu extrude` / `bambu retract`

```
bambu extrude <MM> [--speed 900] [-y]          bambu retract <MM> [--speed 900] [-y]
```
**Maps to:** `gcode_line "M83 \nG0 E<±MM> F900\n"` (negative E retracts) [R3 §6.4]. `<MM>` 0.1–10 per call
(`safety.extrude-max-length-mm`, default 10, hard cap 50). **Guards:** dev-mode, idle-or-paused (`PAUSE` only
with `--while-paused`), `hot-enough` (nozzle ≥ 170 °C, not overridable). **Tier:** caution (asks when a job is
paused). **Exit:** W.

#### 8.5.7 `bambu nozzle`  (v1)

```
bambu nozzle [show]
bambu nozzle set --diameter 0.2|0.4|0.6|0.8 --type stainless_steel|hardened_steel [-y]
```
**Maps to:** show: `nozzle_diameter`, `nozzle_type` [R3 §4.9]. set: `system.set_accessories` with
`accessory_type: "nozzle"` [R3 §6.13]. It only declares what is installed; a wrong value changes flow and
temperature limits. **Guards:** dev-mode (assumed needed ⚑HW [R3 §7.2]), idle-only. **Tier:** confirm. **Exit:** W.

#### 8.5.8 `bambu filament`  (alias `ams`)

```
bambu filament [list] [--watch]
bambu filament load <SLOT> [--temp <°C>] [-y]
bambu filament unload [--temp <°C>] [-y]
bambu filament set <SLOT> --type TYPE [--profile ID] [--color COLOR] [--temp-min °C] [--temp-max °C] [-y]
bambu filament rfid <SLOT>
bambu filament retry | continue | abort
bambu filament profiles [--type PLA] [--search TEXT]
bambu filament settings [--[no-]read-on-startup] [--[no-]read-on-insert] [--[no-]remaining-estimate] [--[no-]auto-refill]   (v1)
```
`<SLOT>`: `1`–`4`, `A1`–`A4`, `ext` (§2.4). Completion: slots present in the cached snapshot, with their
material as the description.

| Subcommand | Maps to | Guards / tier |
|---|---|---|
| `list` | `ams.ams[].tray[]` (merged by `id`), `ams.tray_now`, `tray_exist_bits`, `vt_tray` / `vir_slot`, `ams_status` (main/sub step), `hw_switch_state`; unit kind from `get_version` (`ams_f1/0` = AMS Lite) [R3 §4.7, §4.8]. Humidity/temperature are hidden for AMS Lite (no sensor). | safe |
| `load` | `print.ams_change_filament` `{ams_id, slot_id, target: ams_id*4+slot0 (Studio quirk: if that is 0, target = ams_id), curr_temp, tar_temp}` [R3 §6.8]. `tar_temp` = `--temp`, else the tray's `nozzle_temp_max`; `curr_temp` = the loaded tray's `nozzle_temp_max`, else `tar_temp`. `ext` → `ams_id: 255, slot_id: 0, target: 254` ⚑HW (sources conflict 254/255; until verified, `load ext` asks for an extra confirmation and prints the payload). | dev-mode, idle-or-paused (`PAUSE` only with `--while-paused`); confirm (heats the nozzle, moves the toolhead) |
| `unload` | same command with `slot_id: 255, target: 255` [R3 §6.8]. | same |
| `set` | `print.ams_filament_setting` `{ams_id, slot_id, tray_id, tray_info_idx, setting_id:"", tray_color: RRGGBBAA, nozzle_temp_min, nozzle_temp_max, tray_type}`; `ext` → `ams_id: 255, tray_id: 254`; then `print.extrusion_cali_sel` `{cali_idx:-1, filament_id, nozzle_diameter}` so the slot does not keep the old K value [R3 §6.8]. `--profile` defaults to the generic id for the type (`GFL99` PLA, `GFG99` PETG, `GFB99` ABS, `GFU99` TPU, …) from the bundled table. Slots with an RFID spool are refused unless `--overwrite-rfid` (the printer manages those). | dev-mode; caution; refused for the active tray while `RUNNING` |
| `rfid` | `print.ams_get_rfid {ams_id, slot_id}`; firmware ≥ 01.06.00.00 on A1, else exit 10 [R3 §6.8]. | dev-mode, idle-only; caution |
| `retry` / `continue` / `abort` | `print.ams_control` with `param` `resume` / `done` / `abort` [R3 §6.8]. Shown as hints when `print_error` is `0x07FF8007`/`0x07FE8007` (printer waits after an external-spool load) [R3 §4.6]. | dev-mode; `retry`/`continue`: safe, accepted only while the printer awaits them (else exit 6); `abort`: caution |
| `profiles` | Offline list of the bundled id → name table (regenerated from `filaments.json`, MIT [R3 §6.8]). | safe |
| `settings` | `print.ams_user_setting` `{ams_id:-1, startup_read_option, tray_read_option, calibrate_remain_flag}` and `print.print_option {auto_switch_filament}`; state from `home_flag` bits 7, 10 [R3 §6.8, §4.12]. | dev-mode; caution |

**Exit:** W. Progress for load/unload follows `ams_status` sub steps (heating nozzle → cutting → pulling back →
pushing → purging [R3 §4.7]) as a step strip on stderr until the main state returns to idle.

```
$ bambu filament
AMS Lite (unit A)                                             toolhead: filament present
  SLOT  MATERIAL  COLOUR        NAME              LEFT   RFID  NOZZLE      K
▸ 1     PLA       ██ #FFFFFF    Bambu PLA Basic    68 %   ✔     190–230 °C  0.020
  2     PLA       ██ #F4EE2A    Bambu PLA Basic    82 %   ✔     190–230 °C  0.020
  3     PETG      ██ #1F79E5    Generic PETG        —     –     220–260 °C  —
  4     empty
  ext   empty

$ bambu filament load 3
Load slot 3 (PETG ██ #1F79E5)? Unloads slot 1 first; nozzle heats to 260 °C. [y/N] y
✔ change acknowledged
  heat nozzle ✔ → cut ✔ → pull back ✔ → push ◐ → purge ·
✔ slot 3 loaded in 1m 34s
```
*`▸` and bold on the active tray; swatch in the tray colour; `—` unknown; step strip: done success, current accent with spinner, pending muted.*
JSON list: the `filament` object of `Status` (§8.3.1) with `kind: FilamentList` plus `"amsStatus":{"main":"idle","sub":null}`.

#### 8.5.9 `bambu options`  (v1)

```
bambu options [list]
bambu options set <KEY> <on|off>
```
Keys: `auto-recovery`, `sound`, `filament-tangle-detect`, `air-print-detect`, `nozzle-blob-detect`,
`auto-refill`, and each xcam module the printer reports (`xcam.<module>`).
**Maps to:** `print.print_option` with exactly one key per message (`auto_recovery`, `sound_enable`,
`filament_tangle_detect`, `air_print_detect`, `nozzle_blob_detect`, `auto_switch_filament`) [R3 §6.10];
`xcam.xcam_control_set {module_name, control, enable, print_halt}` only for modules present in `xcam`
[R3 §6.11]. State from `home_flag` bits 4, 10, 17, 19 and `xcam` [R3 §4.11, §4.12]. Keys whose state the
printer does not report are listed as `unknown`. **Guards:** dev-mode. **Tier:** caution. **Exit:** W. ⚑HW (MEDIUM).

### 8.6 Files (SD card over FTPS, port 990)

All subcommands share one FTPS session per invocation: implicit TLS 1.2, `bblp` + access code, `PBSZ 0`,
`PROT P`, passive only, data channel resuming the control session (`PrinterFtpsClient` [R4 §1.6]), one
transfer at a time [R4 §1.1]. Remote names are never split on spaces; `\r`/`\n` rejected.
FTP is assumed to need Developer Mode for writes ⚑HW [R4 §6.4]: `530/550` on a write maps to exit 9 when
`signatureRequired` is true, otherwise exit 6.

```
bambu files ls [PATH] [-l] [-a] [--sort name|size|time] [-r] [--type 3mf|gcode|video|image|all] [--glob PATTERN]
bambu files tree [PATH] [--depth 2] [--sizes]
bambu files upload <LOCAL>... [--to REMOTE_DIR|REMOTE_PATH] [--keep-existing] [--while-printing]     alias: put
bambu files download <REMOTE>... [--to LOCAL_DIR|LOCAL_FILE|-] [--overwrite] [--no-verify]            alias: get
bambu files rm <REMOTE>... [--glob] [-y]
bambu files mv <REMOTE> <NEW_REMOTE> [-y]                                                            (v1, ⚑HW)
bambu files mkdir <REMOTE_DIR>
bambu files du [PATH] [--depth 1]
bambu files inspect <REMOTE.3mf>                                                                     (v1)
```
| Subcommand | Maps to | Guards / tier | Exit |
|---|---|---|---|
| `ls` | `LIST <path>` parsed with the Unix parser, forced (`FTPClientConfig.SYST_UNIX`); year-less timestamps resolved as in [R4 §1.2]. No `MLSD`. Will update the completion cache (§10) once that exists. | safe | R |
| `tree` | Recursive `LIST`, depth-limited (default 2); every directory optional (`550` = absent) [R4 §1.4]. Known directories are annotated: `/cache` (sent jobs), `/timelapse`, `/model`, `/image`, `/logger`. | safe | R |
| `upload` | `DELE` (ignore 550) → `STOR` → 226 or 426 → `SIZE` equals local [R4 §1.3]. Multiple files sequentially. | `sd-present`; refused while a job is active unless `--while-printing` (or `safety.allow-upload-while-printing`); `not-in-use`; caution | W + 12 |
| `download` | `SIZE` → `RETR` → size check; `-` writes to stdout (single file, not a tty). No resume (`REST` unverified): a failed file restarts. | safe | R + 12 |
| `rm` | `DELE` per file. `--glob` expands against a `LIST` client-side. Directories are not removed (`RMD` unverified). | `not-in-use`; confirm, typed for globs / > 5 files | W + 12 |
| `mv` | `RNFR`/`RNTO` (seen in the OctoPrint plugin; unverified on A1 [R4 §1.2]). Fallback when refused: exit 10 with the hint to download + upload + rm. | `not-in-use`; confirm | W |
| `mkdir` | `MKD` (error if it exists → exit 0 with a note) [R4 §1.2]. | safe | W |
| `du` | Sum of `LIST` sizes per directory. There is no free-space query (no verified `AVBL`), so only usage is shown [R4 §5.1]. | safe | R |
| `inspect` | Download to the cache dir keyed `<size>-<name>` then `bambu inspect` [R4 §4.4]. | safe | R |

```
$ bambu files ls -l /
    SIZE  MODIFIED          NAME
       —  2026-11-02 18:40  cache/
       —  2026-12-24 22:10  timelapse/
  2.0 MB  2026-12-25 14:11  benchy.gcode.3mf  ● printing
412.6 kB  2026-12-20 09:03  Cube + Cube.3mf
4 entries · 2.4 MB in files

$ bambu files tree --depth 2 --sizes
/
├── cache/                     3 files · 41.2 MB     jobs sent from the slicer
├── timelapse/                 12 files · 388.0 MB
│   └── thumbnail/             12 files · 0.4 MB
├── benchy.gcode.3mf           2.0 MB
└── Cube + Cube.3mf            412.6 kB

$ bambu files upload part-a.gcode.3mf part-b.gcode.3mf --to /cache/
✔ part-a.gcode.3mf → /cache/part-a.gcode.3mf  3.1 MB in 20.5 s, size verified
↑ part-b.gcode.3mf  ━━━━━━━━━━━━━━────────────────  1.2 MB of 2.6 MB  149.0 kB/s  10s left
```
*Directories first, in the accent colour and with a trailing `/`; sizes right-aligned, SI units; the running
job's file is marked `● printing` in the accent colour; MODIFIED is the printer's local clock (no zone), as `--help`
says. The mode bits of the listing say nothing on a FAT card and are not shown.* `files` alone is `files ls -l /`.
Without `-l` there are only names, one per line; `-a` adds those that begin with a dot. In a pipe there are no marks and
no last line, and the columns of `-l` stand between tabs. `--sort size` has the largest first, `--sort time` the newest;
`--type` and `--glob` (`*`, `?`, `[a-z]`, `[!a]`) choose by name.

The line with the bar is on stderr, and only when that is a terminal, output is for people and `-q` is not given; it is
wiped when the transfer ends. The lines with `✔` are the answer, on stdout. A download gets its name only when it is
complete, and an existing local file is replaced only with `--overwrite` (else exit 6). `--to -` prints nothing but the
bytes; unlike text (§3.3) a file that nobody reads to its end is an error, exit 6. When one of several files fails,
the others still go on, unless the connection is to blame; each failure is a `⚠` line on stderr and the exit code is 12.
With one file the error is that of the file. What core refuses (the file being printed, a job without `--while-printing`,
no card) or a local file that cannot be read stops the command before anything has changed, however many files it names;
core looks once more before every single file. `--to` of an upload is a directory when it ends with `/`, there are several
files, or the card has a directory of that name; otherwise it is the new name. `--keep-existing` fails for a file that is
there. `rm --glob` takes patterns in the last part of the path only, and never means directories. `--dry-run` shows the FTP verbs and does not touch local files either.
```json
{"schemaVersion":1,"kind":"FileList","path":"/","items":[
 {"name":"benchy.gcode.3mf","path":"/benchy.gcode.3mf","type":"file","sizeBytes":1992114,
  "modified":"2026-12-25T14:11:00","modifiedPrecision":"minute","printable":true,"inUse":false},
 {"name":"cache","path":"/cache","type":"dir","sizeBytes":null,"modified":"2026-11-02T18:40:00","modifiedPrecision":"minute"}]}
```
`modifiedPrecision` is `day` for files older than half a year, whose time the listing leaves out.
Transfers: `{"kind":"TransferResult","dryRun":false,"items":[{"local","remote","bytes","seconds","verified":true,"status":"ok|failed|planned","error":null}]}`;
`files rm` prints `{"kind":"RemovalResult","dryRun":false,"items":[{"remote","status","error"}]}`.
`error` is `{"code","message"}` as in §6. The document comes even when a file has failed, and stderr then has the `Error`
document of the command.
Busy server (cleartext `421` on port 990): exit 4 with the printer's line quoted [R4 §1.1].

### 8.7 `bambu timelapse`

```
bambu timelapse [ls] [-l]
bambu timelapse download <NAME|latest|all> [--to DIR] [--convert] [--overwrite]          alias: get
bambu timelapse rm <NAME>... [-y]
bambu timelapse prune (--keep N | --older-than DURATION) [-y]
bambu timelapse status | on | off
```
| Subcommand | Maps to | Tier |
|---|---|---|
| `ls` | `LIST /timelapse`; names `video_YYYY-MM-DD_HH-MM-SS.(mp4|avi|mov)`; sorted by the timestamp in the name; thumbnails in `/timelapse/thumbnail/<stem>.jpg` when present [R4 §5.1]. | safe |
| `download` | Stability check first (two `LIST`s 2 s apart, equal size) and the newest file is skipped while `gcode_state == RUNNING`; then `RETR` + size check. `--convert` shells out to `ffmpeg -i in.avi -c:v libx264 -pix_fmt yuv420p out.mp4` if `ffmpeg` is on `PATH` (argv, no shell), else exit 10 [R4 §5.1]. | safe |
| `rm` | `DELE /timelapse/<name>` and its thumbnail (ignore 550). | confirm |
| `prune` | Client-side selection over the listing, then `DELE` each. Shows the list and total size first. | typed (type the file count) |
| `status` | `ipcam.timelapse` [R3 §4.9]. | safe |
| `on` / `off` | `camera.ipcam_timelapse {"control":"enable"|"disable"}` (printer default for future jobs; per job use `print --timelapse`) [R3 §6.12]. | safe, dev-mode ⚑HW |

**Exit:** R / W + 12.
```
$ bambu timelapse
NAME                            RECORDED            SIZE      THUMB
video_2026-12-24_21-02-11.mp4   2026-12-24 21:02    31.4 MB   ✔
video_2026-12-20_08-55-40.mp4   2026-12-20 08:55    18.9 MB   ✔
2 videos · 50.3 MB · recording is off for new jobs (bambu timelapse on)

$ bambu timelapse prune --keep 5
Delete 7 timelapse videos (212.4 MB)? Oldest: video_2026-09-01_10-00-00.mp4. Type 7 to confirm: 7
✔ deleted 7 files · freed 212.4 MB
```
JSON: `{"kind":"TimelapseList","recordingEnabled":false,"items":[{"name","path","recordedAt","sizeBytes","container":"mp4","thumbnailPath":"/timelapse/thumbnail/….jpg"}]}`.

### 8.8 `bambu camera`

One camera connection per process; the printer limits viewers [R4 §2.1]. Transport: TLS 1.2 to port 6000,
80-byte auth packet (u32le `0x40`, `0x3000`, `0`, `0`, 32-byte user `bblp`, 32-byte access code), then frames
of a 16-byte header (u32le payload size, 0, 1, 0) + one JPEG [R4 §2.1]. EOF before the first frame → exit 5
("access code rejected or camera unavailable"). Frame rate is about 0.5–1 fps; no command pretends to be video.

```
bambu camera snapshot [FILE|-] [--stamp]
bambu camera show [--follow] [--renderer auto|kitty|iterm|halfblock|braille|external] [--size COLSxROWS] [--fit contain|stretch]
bambu camera record <DEST> [--duration D] [--frames N] [--every INTERVAL] [--until-finished] [--format jpg|mjpeg|mp4]
bambu camera status
bambu camera recording on|off                                                               (v1)
```
| Subcommand | Behaviour | Maps to |
|---|---|---|
| `snapshot` | Connect, read one frame (the global `--timeout` applies; its default here is 15 s because the first frame can take 1–2 s after a 10 s connect budget), write the JPEG bytes **untouched**, disconnect. Default name `bambu-<profile>-<YYYYMMDD-HHMMSS>.jpg` in the current directory; `-` = stdout (refused on a tty). `--stamp` adds a JSON sidecar `<file>.json` with the `Status` at capture time. No image decoding: works in the native binary. | [R4 §2.1] |
| `show` | One frame drawn in the terminal; `--follow` keeps replacing it until `q`/Ctrl-C with a caption line `◉ live · frame 14 · 1.4 s ago · 1280x720`. Renderer `auto`: Glyphora `pixelImage` (kitty graphics, iTerm2, half-block fallback; always half-block under tmux) [R1 §11]. `iterm` can pass the JPEG through undecoded; `braille` is a monochrome dithered sketch; `external` pipes the JPEG to `chafa`/`kitten icat` if present [R4 §2.4]. Decoding JPEG needs `javax.imageio`, which is not native-image safe [R1 §11]: in the native binary `auto` picks `iterm` or `external`, else exit 10 with the hint to use `snapshot` or the JVM launcher. ⚑ refresh cost at 1 fps is unverified [R1 §17]. | [R4 §2.1, §2.4] |
| `record` | Save frames. `jpg` (default when `<DEST>` is a directory): `frame-000001.jpg …`; `mjpeg`: concatenated JPEGs in one file; `mp4`: pipe to `ffmpeg -f mjpeg -framerate <1/every> -i - -c:v libx264 -pix_fmt yuv420p <DEST>` if on `PATH`. `--every` thins the stream (default: every frame received). `--until-finished` also subscribes to MQTT and stops at `FINISH`/`FAILED`. Stall > 30 s → reconnect with backoff [R4 §2.1]. Progress line: frames, bytes, fps, elapsed. | [R4 §2.1] |
| `status` | `ipcam` object: `ipcam_record`, `timelapse`, `resolution` [R3 §4.9]. | MQTT |
| `recording on/off` | `camera.ipcam_record_set {"control":"enable"|"disable"}` [R3 §6.12]. dev-mode ⚑HW. | MQTT |

**Tier:** safe. **Exit:** R + 5 (EOF after auth), 10 (renderer unavailable or no JPEG decoder in this build), 130.
`show` needs a JPEG decoder: it works in the JVM build and, in the native binary, only with an external renderer or
an inline-image terminal (10-arch ADR-13); `snapshot` works everywhere.
```
$ bambu camera snapshot
✔ bambu-mini-20261225-151502.jpg · 1280x720 · 61 kB · frame after 1.3 s

$ bambu camera record ./frames --until-finished --every 10s
◉ recording → ./frames   214 frames · 13.1 MB · 0.10 fps · 35m 40s · job 63 %
```
JSON snapshot: `{"kind":"Snapshot","file":"…jpg","bytes":61234,"width":1280,"height":720,"capturedAt":"…","waitMs":1300}`
(`width`/`height` read from the JPEG SOF header, no decode; never hard-coded [R4 §2.1]).

### 8.9 `bambu logs`  (later)

```
bambu logs ls                      bambu logs download [--to DIR] [--zip FILE.zip]
bambu logs tool [--follow] [-n 100]
```
`ls`/`download`: files under `/logger`, `/recorder`, `/corelogger`, which exist only after "export log to SD
card" on the printer screen; the command says so when they are absent. Contents are partly binary and are not
parsed [R4 §5.2]. `tool`: this tool's own log (`$XDG_STATE_HOME/bambu-a1-mini-ctl/bambu.log`). **Tier:** safe. **Exit:** R.

### 8.10 Advanced

#### 8.10.1 `bambu gcode`

```
bambu gcode <LINE>... [-f FILE | -] [--unsafe] [--no-check] [-y]
```
| Option | Meaning |
|---|---|
| `<LINE>...` | Each argument is one G-code line (`bambu gcode "M106 P1 S128" "M400"`). Joined with `\n`, terminated with `\n`. |
| `-f FILE`, `-` | Read lines from a file or stdin; comments (`;…`) and blank lines stripped. Max 64 lines per message, split into several messages beyond that. |
| `--no-check` | Skip the syntax check (`^[GM]\d+` + parameter grammar [R5 §B1.4]). |
| `--unsafe` | Permit blocklisted (`M112 M500 M501 M502 M997 M999`) and unknown words. Requires typed confirmation (`send`) even with a tty; `-y` accepted. |

**Maps to:** `print.gcode_line` with `param` [R3 §6.4]. **Guards and tier come from core's `GcodeClassifier`**
(10-arch §8.4), the worst class of all lines wins: Fan (`M106 M107 M400`) caution, any state; Thermal
(`M104 M109 M140 M190`) caution with the limits applied to `S`; Motion, Extrusion and Filament words confirm and
**idle-only with no override** (extrusion and thermal also in `PAUSE` with `--while-paused`); a `G0`/`G1` with
X/Y/Z words also needs homed axes; Blocked and Unknown are refused unless `--unsafe`, then typed.
`--no-check` skips only this command's own syntax pre-check, never the classifier. **Exit:** W.
```
$ bambu gcode "G28" "G1 Z20 F600"
About to send 2 G-code lines to mini (state IDLE):
  G28
  G1 Z20 F600
Motion without the jog wrapper: no soft endstops, no step limit. The bed must be clear. Send? [y/N] y
✔ gcode acknowledged (2 lines)
```

#### 8.10.2 `bambu mqtt`

```
bambu mqtt sub [--topic report|request|'#'] [--filter PATH] [--pushall] [--pretty] [--deltas|--merged] [--redact] [--count N] [--duration D]
bambu mqtt pub <JSON | @FILE | -> [--qos 0|1] [--no-seq] [--wait-reply] [--unsafe] [-y]
bambu mqtt dump [--save FILE.json] [--record FILE.jsonl [--duration D]] [--overwrite] [--no-redact] [--redact-names]
bambu mqtt pushall
bambu mqtt version
```
| Subcommand | Behaviour | Maps to | Tier |
|---|---|---|---|
| `sub` | Tap: print each message on `device/<SERIAL>/report` as NDJSON `{"at","topic","payload"}` (`--pretty` for humans, with changed keys highlighted). `--merged` prints the merged document after each delta instead. `request` taps other clients' commands (`#` is accepted locally [R3 §1]). `--filter print.gcode_state` keeps only messages containing that path. | subscribe only; no `pushall` unless `--pushall` | safe |
| `pub` | Publish one JSON object to `device/<SERIAL>/request`. The JSON is parsed and re-serialised (never forwarded as raw text: malformed JSON may make the printer drop the connection [R3 §8.1]); `sequence_id` is injected unless `--no-seq`; top-level key must be one of `print, pushing, info, system, camera, xcam` (`upgrade`, `security` need `--unsafe`). `--wait-reply` prints the echoed reply. Sent as core `RawJson` through the same guard as everything else: a payload recognisable as a catalog command (`print.gcode_line`, `print.stop`, `print.project_file`, …) is held to that command's readiness, and a `gcode_line` goes through the G-code classifier, so this is not a way to move the toolhead during a job (10-arch §7.4). | [R3 §2] | typed ("type `publish`") |
| `dump` | Connect, `pushall`, `get_version`, and print the merged `print` document with the `info` reply beside it: indented by default, as one line in a pipe with `-o raw`, as `report` of `kind: MqttDump` with `--json`. Messages that nothing else reads are under `_other`. `--save` writes the document to a file instead; `--record` writes every message of the session in both directions as JSONL until `--duration` or Ctrl-C (exit 130, the file is whole): the fixture format for parser tests and for `--replay` [R3 §9, R5 §A6]. A file that exists needs `--overwrite` (exit 6). Redaction is **on by default** here (serials, addresses, Wi-Fi SSID, `http(s)` links, mail and hardware addresses, account, certificate, cloud print and spool ids; the access code always), because dumps become fixtures and bug reports. Names of jobs and files stay, and a hint says so; `--redact-names` or the global `--redact` replaces them. `--no-redact` is for local debugging: it warns, and its files are `0600`. | [R3 §3, §5] | safe |
| `pushall` | `pushing.pushall` (`version: 1, push_target: 1`) and wait for the full report. Every connection begins with one, so this is that one and no second is sent [R3 §3]. JSON: `kind: PushAll` with `fields` and `afterMs`. `--dry-run` shows the request. | [R3 §3] | safe |
| `version` | Raw `info.get_version` reply. | [R3 §5] | safe |

`dump` and `pushall` are built; the others are backlog. **Exit:** R / W, 6, 130. Example:
```
$ bambu mqtt sub --pretty --count 2
15:14:57.212  device/030XXXX…/report
  print.nozzle_temper      219.75 → 219.81
  print.mc_remaining_time  28 → 27
15:14:58.230  device/030XXXX…/report
  print.layer_num          93 → 94

$ bambu mqtt pub '{"print":{"command":"print_speed","param":"2"}}' --wait-reply -y
→ device/030XXXXXXXXXXXX/request  {"print":{"sequence_id":"40003","command":"print_speed","param":"2"}}
← {"print":{"sequence_id":"40003","command":"print_speed","param":"2","result":"success","reason":""}}
```
*Topic line muted; key accent; old value muted strike-through where supported; new value bold.*

#### 8.10.3 `bambu sim`  (developer tool)

```
bambu sim serve [--scenario NAME] [--dev-mode on|off] [--port-file FILE] [--speed N]
```
Starts the loopback simulator servers of 10-arch §13.3 (the TLS MQTT broker and the FTPS server; camera and SSDP follow
with their adapters) on `127.0.0.1` with ephemeral ports. Standard output is a profile ready for `profiles.d/sim.conf`: host
`127.0.0.1`, ports, the sim serial, the pin, and a command that prints the access code `00000000`. `--port-file` is for
scripts: the file appears, complete, once the printer can be reached, holds `mqtt=PORT` and `ftps=PORT`, and goes with the server.
`-v` logs what clients do. `--dev-mode` overrides the scenario. For manual end-to-end runs of the real network adapters and for the CI native smoke. Never binds a non-loopback
address. Listed under ADVANCED in the root help. `--demo` (in-process, no sockets) is what everyday development and
tests use instead. **Tier:** safe. **Exit:** 130 on Ctrl-C, like every command that is interrupted; 2, 4 (bind failed),
6 (port file).

### 8.11 Tool

#### 8.11.1 `bambu config`

```
bambu config path [--all]              bambu config view [--defaults] [--origin]
bambu config get <KEY>                 bambu config set <KEY> <VALUE>          bambu config unset <KEY>
bambu config edit                      bambu config validate [FILE]            bambu config init [--force]
```
Files, keys, defaults and environment variables are defined in **10-arch §14** (the bundled `reference.conf` is
its §14.3). In short: `config.conf` (hand-edited), `profiles.d/<name>.conf` (machine-written, one profile per
file), `credentials.conf` (`0600`, only after an explicit `--store file`), optional `./.bambu.conf`, and the
tool-owned `state.json` (current profile, pins, learned quirks, TUI preferences). `set`/`unset` write a
`profiles.d/<name>.conf` file (keys `profiles.<name>.…`) or simple scalar keys in `config.conf` via atomic replace;
because rendering HOCON drops comments [R5 §A7], `set` on `config.conf` refuses when the file contains comments and
points to `config edit` (`$VISUAL`/`$EDITOR`, then `validate`).
`view` shows every key in effect, `view --origin` also where the value comes from: a variable, `.bambu.conf`,
`state.json`, a file with its line, or `default`. Access codes are always masked; `--redact` masks the `host` and `serial`
of profiles, too. JSON: `kind: Config` with `currentProfile` and `items` of `{key, value, origin}`, the values typed and
the origins with full paths. `view --defaults` prints the bundled file with its comments, whatever is in the others.

`path` prints the file that `--config` and `BAMBU_CONFIG` lead to, `path --all` everything of 10-arch §14.1 and what of it
exists (`kind: ConfigPaths`). `validate` checks the settings, `state.json`, every profile, the names in `default-profile`
and `currentProfile`, the permissions of `credentials.conf`, and the values under `defaults`; with `FILE` it does the same
with that file in the place of `config.conf`. The first error is the answer (exit 3). A key under `defaults` that no
command or option of this build reads is a warning (`kind: ConfigValidation`, `warnings`).
**Tier:** safe. **Exit:** 0 2 3. Completion: config keys for `get/set/unset`.

There is no key table in this document: `config view --defaults` prints the bundled `reference.conf`, and the
completion kind `config-keys` is generated from it. Keys the commands in this document read (all defined in
10-arch §14.3): `default-profile`, `defaults.<command path>.<option>` (e.g. `defaults.print.bed-leveling`),
`output.format`, `output.color`, `ui.*`, `safety.*` (`nozzle-soft-max`, `bed-soft-max`, `jog-max-step-mm`,
`extrude-max-length-mm`, `max-state-age`, …), `presets.<name>.{nozzle,bed}`, `wait.*`, `status.*`,
`hooks.<name>.{on,run}`, `connection.*`, `profiles.<name>.{host,serial,model,tls.mode,tls.pin,access-code.source,
limits,quirks}`.

```
$ bambu config view --origin
currentProfile         = mini                      state.json
…
defaults.status.watch  = 2s                        config.conf:4
safety.nozzle-soft-max = 280                       default
ui.theme               = frost                     state.json
```

#### 8.11.2 `bambu completion`

```
bambu completion <bash|zsh|fish> [--install]
```
Prints the script on stdout; the install hint (`bambu completion zsh > ~/.zfunc/_bambu`) goes to stderr, and only when
stdout is a terminal: `source <(bambu completion bash)` in a startup file must stay silent. v0.1 has bash and zsh with
static values; fish, `--install` and the dynamic kinds of §10 are later.
`--install` writes to the conventional per-user location and says where. bash/zsh from
`picocli.AutoComplete.bash("bambu", cmd)` post-processed for dynamic values; fish from our own generator
(picocli 4.7.7 has none) [R5 §A3.7]. Details in §10. **Exit:** 0 2.

#### 8.11.3 `bambu version`

```
bambu version [--json] [--check-deps]
```
```
bambu 0.1.0 (a1b2c3d4e5f6, 2026-12-25) · native linux-amd64
glyphora 0.20.0 · picocli 4.7.7 · JDK 25.0.2 (GraalVM CE)
supports: A1 mini (N1)
```
From generated `BuildInfo` (version, commit, build date) [R2 §4.1]. `-V/--version` prints the first line only.
JSON: `{"kind":"Version","version","commit","buildDate","runtime":"native|jvm","os","arch","libraries":{…}}`.

#### 8.11.4 `bambu help`

`bambu help [COMMAND…]` = `--help` of that command; `bambu help <topic>` for the guides in §7.2.

#### 8.11.5 Hidden commands

| Command | Purpose |
|---|---|
| `bambu __complete <kind> [PREFIX]` | Dynamic completion values (§10). No network. Exit 0 always. |
| `bambu __man [DIR]` | Generate man pages / Markdown reference from the `CommandSpec` tree (docs build). |
| `bambu __tiers` | Print the tier and guard table as JSON, straight from core's `CommandCatalog`: per core command `command`, `cli` (the command lines of this build that send it), `tier`, `typedWord`, `readiness`, `developerMode`, `wire` (source for the safety matrix test, `help safety`, and the check that `docs/design/commands.tsv` matches the code). |
| `bambu __sim <SCENARIO> [--after DURATION] [--frames N] [--speed N]` | Connect to the simulator and print what it reports as a redacted recording (10-arch §13.2). `--after` lets the scenario run before connecting, `--frames` stops after N messages from the printer. The pace is `--speed` times real time; without it real time, or as fast as possible with `--frames`. How the `streams/sim-*.jsonl` fixtures are generated. No network. |
| `bambu __project <FILE.json\|FILE.jsonl>` | Feed a report fixture or recording through the real merge + projection and print the resulting `PrinterState` as JSON. No network. The file holds one payload, an array of payloads, or one payload or recording line (10-arch §13.2) per line. The JSON follows the model's Scala names and is not a stable format; times count from the epoch, one second per frame unless a recording says otherwise. An unreadable file, or one without a status report, is exit 2. |

The tool's own log is `bambu logs tool` (§8.9); there is no `debug` command group.

## 9. picocli organisation

### 9.1 Decision: how commands are declared

> **Recommended: programmatic `CommandSpec` model behind a small Scala DSL (`CliDsl`), no annotations.**
>
> - It is the owner's precedent: `dotbot-scala` uses the programmatic API and ships a native image with no
>   `reflect-config.json` [R2 §3.2, §3.3]; Glyphora enforces zero reflection in CI [R5 §A1].
> - Annotated picocli classes in Scala need `var` fields, `uninitialized` and nullable values [R5 §A3.1],
>   which the house scalafix rules forbid (`DisableSyntax.noVars`, `noNulls`) [R2 §4.2].
> - `picocli-codegen` does not see Scala sources; annotations would need a generated reflect-config as a
>   build step [R5 §A3.9].
> - A tree of about 90 commands is too verbose for raw builders, hence the DSL: one `CommandDef` value per
>   command carries the picocli spec **and** our metadata (group, tier, guards, examples, JSON kind), which is
>   what generates help sections, the `Safety:` line, `__tiers`, and the test matrix.
>
> Annotations do work on Scala 3.9 / JDK 25 [R5 §A3.1, V-run] and remain the fallback if the DSL proves
> clumsy. Everything below uses picocli's concepts (mixin, ArgGroup, converter, default provider), which exist
> in both styles; §9.7 maps one to the other. The choice belongs to `10-architecture.md`.

Two traps from the research that the DSL must encode once [R5 §A3.2]:
`CommandSpec.wrapWithoutInspection(userObject)` (a spec without a user object fails at execute time), and
setters are called with `null` before each parse and must treat it as "reset to default".

### 9.2 The DSL (`cli/dsl`)

```scala
/** One command: picocli spec + the metadata help and tests are generated from. */
trait CommandDef:
  def name: String
  def aliases: Seq[String]            = Nil
  def summary: String                                   // one line, shown in the grouped command list
  def description: Seq[String]        = Nil
  def examples: Seq[(String, String)] = Nil             // invocation -> comment, rendered as the footer
  def group: Group                    = Group.Tool      // GetStarted Monitor Print Hardware FilesCamera Advanced Tool
  def hidden: Boolean                 = false
  def formats: Set[OutputFormat]      = Set(OutputFormat.Human)   // another -o is a usage error
  def core: Vector[Command]           = Vector.empty    // one example of each core command it may send
  def subcommands: Seq[CommandDef]    = Nil
  def build(spec: SpecBuilder): Invocation              // declare options/arguments, return the action

type Invocation = AppContext => Either[BambuError, Rendered]    // ctx.globals holds the parsed GlobalOpts

enum Rendered:
  case Done(exit: Int = 0)                                      // the command has written its own output
  case Document(json: ujson.Obj, human: AppContext => String, notes: Vector[Note])   // one answer in both forms, `Output`
                                                                // picks; notes (warnings, hints) go to stderr for people

/** Typed handles replace picocli field injection; `Arg.value` is read inside the action. */
final class SpecBuilder:
  def flag(names: String*)(description: String): Arg[Boolean]
  def toggle(name: String, default: Boolean)(description: String): Arg[Boolean]                     // --name, --no-name
  def option[A](names: String*)(label: String, conv: Conv[A], description: String): Arg[Option[A]]
  def optionOr[A](names: String*)(label: String, conv: Conv[A], bare: String, description: String): Arg[Option[A]]  // --name[=VALUE]
  def argument[A](label: String, conv: Conv[A], description: String): Arg[A]                        // also optionalArgument
  def arguments[A](label: String, conv: Conv[A], required: Boolean, description: String): Arg[Vector[A]]
  def group[A](exclusive: Boolean, required: Boolean)(declare: SpecBuilder => A): A                 // ArgGroupSpec
```

`PlainCommand` replaces `build` by `run` for a command without arguments. A mixin such as `AckOpts` is a function from
`SpecBuilder` to its handles; picocli's own mixins are not needed. `Invocation.exiting`
wraps a command that only returns an exit code. A command that changes something builds an `Action` (core commands and the words
for their result) from the current state and hands it to `Dispatch`, which goes through the guard, the user and the session;
`ActionCommand` is one without arguments of its own. The help lines `Safety:` and `Exit codes:` are read from `CommandDef.core`. The help and version flags are declared by hand: picocli's `mixinStandardHelpOptions` reads
an annotated class through reflection, which the native image must not need. Positions of arguments are set explicitly:
without them picocli 4.7.7 hands the first word to a following optional argument as well.
`app` calls `Cli.run(ctx, launcher, argv): Int`, not `Cli.build`, so that no picocli type leaves `cli`. `AppContext`
carries the build's `jpeg` decoder, from which `TuiCmd` builds `TuiDeps`. `AppContext.interactive` means that standard
input **and** standard output are terminals: the TUI needs both.

`Cli.commandLine(ctx: AppContext, commands: Seq[CommandDef]): CommandLine` walks the `CommandDef` tree, creates each
`CommandSpec.wrapWithoutInspection(runner)`, applies the shared settings (§9.6) and returns the root. Before each action
it reads and validates the global options and refuses an `-o` the command does not list.
The entry point is `app.Main` (10-arch §3.1): `System.exit(Wiring.run(args.toVector, Platform(jpeg = None)))`;
nothing else calls `System.exit` [R5 §A3.10]. `AppContext` (the `SessionProvider`, clock and time zone, environment map,
stdin, the out/err `PrintWriter`s, terminal facts such as width, colour depth and "stdout is a terminal", config
paths) is the single per-invocation context and the test seam: tests build one with `SimConnector`, `StringWriter`s,
width 80 and no colour [R5 §A3.11].

A command that needs the printer calls `ctx.withPrinter(mode)(opened => …)`: it opens a session through
`ctx.sessions`, waits until it is online and closes it afterwards. `SimulatedSessions` answers `--demo` and `--replay`
and leaves everything else to `LanSessions`: the profile, the settings and the access code of the user become a
`PrinterTarget` and `SessionSettings`, and `protocol.LanConnector` connects. The key and what else was learned about a
printer are used and kept only for its own profile, not for `--host` with `--serial` alone and not when `--serial` names
another printer than the profile does. The simulated clock is moved to the moment the scenario is
about before the session starts and runs at normal speed until it is online; `--demo-speed` holds from then on, because
the time limits of connecting run on the same clock. Whatever a command has open is in `ctx.resources`; Ctrl+C and
`--timeout` close it, which ends the calls that wait for the printer. An upload is stopped first and what has arrived of
it is deleted, for at most 4 s; what could not be deleted is named: `⚠ a part of /part.3mf may have stayed on the SD card`.
The same is said after an upload that has failed.
From then on nothing is sent any more: an upload that was complete just before is not followed by the start of the print.

`Tier` and the guard metadata of a command are not declared a second time in
`cli`: `CommandDef.core: Vector[Command]` names the core command(s) it sends and tier/readiness are read from
`CommandCatalog`.

Source layout (one file per top-level command, and one per subcommand where a command has long ones, such as `FilesUploadCmd`; `docs/ROADMAP.md` names the files still to come):

```
cli/src/io/worxbend/bambu/cli/
  Cli.scala  AppContext.scala  GlobalOpts.scala  OutputFormat.scala  ExitCodes.scala  Errors.scala  Output.scala  Tty.scala  Confirm.scala  Safety.scala
  SessionProvider.scala  SimulatedSessions.scala  LanSessions.scala  PrinterContact.scala  OpenResources.scala  StateFeed.scala  RememberedUi.scala
  dsl/              CommandDsl.scala  SpecBuilder.scala  Converters.scala
  help/             HelpText.scala
  render/           JsonModel.scala  CommandResult.scala
  commands/         VersionCmd  HelpCmd  HelpTopics  TuiCmd  StatusCmd  PauseCmd  ResumeCmd  StopCmd  AckOpts  Action  ActionCommand  Dispatch  JobControl  SpeedCmd  LightCmd  TempCmd  ...
  commands/doctor/  Finding  PrinterChecks  FileChecks  DoctorReport
  commands/print/   Plan  Choices  PrintReport  PrintWait
  commands/hidden/  ProbeCmd  ProjectCmd  TiersCmd
```
picocli types do not leave the `cli` package; commands hand immutable request values to core [R2 §3.2].

### 9.3 Mixins and ArgGroups

| Name | Kind | Contents | Used by |
|---|---|---|---|
| `GlobalOpts` | declared on the root, every option a **plain** option with `scopeType = INHERIT` (no ArgGroup) | everything in §2.1 | all |
| `ConnectionOpts` | part of `GlobalOpts`; help heading only (custom option-list renderer, §7.2) | `-p`, `--host`, `--serial`, `--tls`, `--tls-pin`, `--access-code`, `--access-code-file`, `--access-code-stdin` | all |
| `OutputOpts` | part of `GlobalOpts` | `-o`, `--json`, `--field`, `--color`, `--no-color`, `--ascii`, `--redact`, `-q`, `-v`, `--debug` | all |
| `ConfirmOpts` | part of `GlobalOpts` (inherited so `bambu -y stop` and `bambu stop -y` both work) | `-y`, `--no-input`, `-n`, `--offline`, `--force`, `--while-paused` | all; meaningful on mutating ones |
| `AckOpts` | mixin | `--no-wait`, `--ack-timeout`, `--observe-timeout` | every W command |
| `WatchOpts` | mixin | `--watch[=INTERVAL]` (`arity 0..1`, `fallbackValue = "1s"`) | `status`, `temp show`, `filament list` |
| `DeadlineOpts` | mixin | `--wait[=WHEN]` where applicable, `--deadline <DURATION>` | `wait`, `print`, `temp set`, `calibrate` |
| `TransferOpts` | mixin | `--to`, `--overwrite` / `--keep-existing`, `--no-verify` (`-q` leaves out the progress) | `files upload/download`, `timelapse download`, `logs download` |
| `PrintTargetGroup` | ArgGroup, exclusive, `0..1` | `--ams-map` \| `--no-ams` | `print` |
| `TempTargets` | ArgGroup, non-exclusive, multiplicity `1` | `--nozzle`, `--bed` | `temp set` |
| `PruneSelector` | ArgGroup, exclusive, multiplicity `1` | `--keep` \| `--older-than` | `timelapse prune` |
| `CalibrationSet` | ArgGroup, non-exclusive, `0..1` | `--bed-leveling`, `--vibration`, `--motor-noise`, `--all` | `calibrate` |
| `GcodeSource` | ArgGroup, exclusive, multiplicity `1` | `<LINE>...` \| `-f FILE` | `gcode` |

**Inherited options and ArgGroups do not mix.** The picocli 4.7.7 manual says so ("Inherited options currently
cannot be used in Argument Groups", `docs/index.adoc:2746` in the clone), and a programmatic test on 4.7.7 shows
what happens if one tries: the option is copied to subcommands *without* its group, so exclusivity is enforced only
before the subcommand (`bambu --host h --serial s status` fails, `bambu status --host h --serial s` passes), and the
value is recorded on the subcommand's `ParseResult`, not the root's. Therefore:

- ArgGroups are used only for command-local options (the rows below).
- Exclusivity between globals (`--json` vs `-o`; the three access-code sources; `--color` vs `--no-color`) is
  checked in one function, `GlobalOpts.validate(parseResult)`, which walks the `ParseResult` chain from root to
  leaf and throws `ParameterException` (exit 2) on a conflict. `GlobalOpts.read` calls it first.
- `GlobalOpts.read(parseResult)` takes every global from the **deepest** match in that chain (the subcommand's value wins
  over the root's), through `OptionSpec.typedValues` of that match and not `getValue`, because the inherited copies of an
  option share one value. A repeated `--field` or `-v` counts at one place of the command line only.
- Parse tests cover each global in both positions, and each exclusive pair in the four combinations
  (both before, both after, split either way).

Negatable options (`--[no-]bed-leveling`, `--[no-]timelapse`, …) use `negatable(true)`; those that default
to true are declared with `defaultValue = "true"` and `fallbackValue = "true"` as the picocli manual
prescribes (`docs/index.adoc:852` in the v4.7.7 clone). `SpecBuilder.toggle` does this; its test covers both forms.

### 9.4 Converters

`Conv[A]` turns a word into a value or a reason; `Conv.converter` adapts it to picocli's `ITypeConverter`, where the
reason becomes a `CommandLine.TypeConversionException` → exit 2 with the message under the offending option [R5 §A3.4].
Converters are plain values passed at the declaration (`Converters.duration`), not `given`s: several of them yield an
`Int` or a `String`. `Converters` holds the ones v0.1 needs: `duration`, `celsius`, `speedLevel`, `slot`, `remotePath`,
`serial`, `host`, `pin`. The other rows arrive with the first command that uses them.

| Converter | Accepts | Rejects with |
|---|---|---|
| `DurationConv` | `500ms 8s 2m 1h30m`, bare seconds | `'5 minutes' is not a duration; write 500ms, 8s, 2m or 1h30m` (also for zero and for more than a year) |
| `CelsiusConv` | `220`, `220C`, `220°C`; range per target is checked later by `CommandGuard` (needs the model) | non-integers |
| `PercentConv` | `0..100`, optional `%`; `off` = 0, `max` = 100 for `fan set` | out of range |
| `SlotConv` | `1..4`, `A1..D4`, `ext` → `SlotRef(unit, slot0)` / `External` | `0` (with the hint "slots are numbered from 1") |
| `AmsMapConv` | `1=2,2=ext` or positional `2,-,ext` → `Map[FilamentId, SlotRef \| Unused]` | duplicate filament ids |
| `RemotePathConv` | absolute POSIX path, optional `sd:` prefix; normalises `//`, rejects `..`, CR/LF, NUL | relative paths (hint: "remote paths start with /") |
| `HexColorConv` | `#RRGGBB`, `RRGGBB`, `RRGGBBAA`, bundled names → `RRGGBBAA` | — |
| `HmsCodeConv` | §2.4 forms → `HmsCode \| PrintErrorCode` | wrong length |
| `PinConv` | `sha256:` + 64 hex (colons allowed) | — |
| `SerialConv`, `HostConv` | serial guard from [R2 §7.2]; IPv4 literal or hostname | wildcards, whitespace |
| `JogTokenConv` | `x+10`, `z-0.5` | missing sign |
| `SpeedLevelConv` | `silent standard sport ludicrous`, `1..4`, unique prefix | — |
| `SizeConv` | `512k`, `10MB` | — |

Enumerations are Scala enums converted by name (case-insensitive) through `Conv.oneOf`, not
`java.lang.Enum` reflection; their names are the completion candidates and the `${COMPLETION-CANDIDATES}` help text.

### 9.5 Default provider

`ConfigDefaultProvider(env: Map[String, String], config: Option[LoadedConfig]) extends IDefaultValueProvider`
[R5 §A3.5], in `cli/Defaults.scala`:

1. env `BAMBU_<OPTION_UPPER_SNAKE>` for the options that list an env var in §2.1 (explicit allow-list, so
   `BAMBU_YES` can never exist). Those of the printer selection are read by `config` instead (§2.3). Flags take
   `1 true yes on` and `0 false no off`;
2. `defaults.<command path joined by dots>.<long option without dashes>` (e.g. `defaults.print.bed-leveling`),
   walking up to parent command paths, then `defaults.<option>`;
3. `output.format` for `-o` and `output.color` for `--color`, if a file or the environment sets them;
4. `null` = no opinion → the option's built-in default.

`config` is already layered `./.bambu.conf` over user `config.conf` over `reference.conf`. Profile and
access-code resolution is **not** done here (§2.3, in `AppContext`, after parsing). Options that must never
get a default from config: `--yes`, `--force`, `--unsafe`, `--while-paused`, `--allow-insecure-permissions`,
`--overwrite`, `--no-redact`, `--access-code*` (the provider returns `null` for them; a test enumerates the list).
Under `defaults` they are a
`ConfigInvalid`, and so are `printer`, `host`, `serial`, `tls`, `tls-pin` and `config`: the printer is chosen by a profile.

- The command line is parsed twice. The first pass has no defaults; it answers `--help` and usage errors, and shows the
  command and its `--config`. Then the files are read, unless the command says that it does not use them
  (`CommandDef.usesConfig`: `help`, `version`, `completion`, `config`), and the second pass runs with the provider. So a
  broken file never stands in the way of help.
- A value that its option refuses is a `ConfigInvalid` (exit 3) that names file and line or the variable.
- picocli does not hand defaults to the copies of an inherited option, so `GlobalOpts.read` asks the provider itself. A
  given option silences the default of one that excludes it (`-o plain` and `defaults.json`).
- A default format that a command cannot print is left aside for that command; the same format on the command line is
  exit 2.

### 9.6 Shared `CommandLine` settings and handlers

```scala
cmd.setAbbreviatedSubcommandsAllowed(true)      // bambu st, bambu fil ls  (interactive convenience; docs say: never in scripts)
cmd.setAbbreviatedOptionsAllowed(false)         // long options must be exact: scripts stay stable when options are added
cmd.setCaseInsensitiveEnumValuesAllowed(true)
cmd.setPosixClusteredShortOptionsAllowed(true)  // -yq
cmd.setExpandAtFiles(false)                     // *.3mf may match a file `@list`, whose lines would become options
cmd.setOverwrittenOptionsAllowed(true)          // last one wins, friendlier with shell aliases
cmd.setAllowSubcommandsAsOptionParameters(true) // bambu -p sim status; a preprocessor keeps the command after a bare --demo
cmd.setUsageHelpAutoWidth(true)
cmd.setColorScheme(ColorSchemes.forMode(colorMode))
cmd.setDefaultValueProvider(ConfigDefaultProvider(...))
cmd.setParameterExceptionHandler(UsageErrors)   // "error: …", suggestions, "Try 'bambu <cmd> --help'", exit 2
cmd.setExecutionExceptionHandler(Crashes)       // unexpected Throwable: one line + log path, trace with --debug, exit 1
cmd.setExitCodeExceptionMapper(ExitCodes.map)
cmd.setOut(ctx.out); cmd.setErr(ctx.err)           // PrintWriters owned by AppContext; tests pass StringWriters
```
- **Rendering rule.** A command produces a `Rendered` value; the strategy writes it to
  `spec.commandLine().getOut` / `getErr`. Human output is a `uikit` view turned into a string with
  `Console.render(view, width, colors, theme): String` using the width, colour depth and theme held by `AppContext`
  (so tests pin 80 columns and no colour). **`Console.print` is never called**: it writes to the standard-output
  descriptor and bypasses picocli's writers, which would break `StringWriter`-based tests and the palette runner
  inside the TUI. `scripts/check-boundaries.sh` greps `cli/` for `Console.print` and `Prompt.` outside `SetupCmd`
  and `Tty.scala`.
- Execution strategy: a wrapper around `RunLast` that (1) resolves colour/verbosity from the parse result,
  (2) runs `GlobalOpts.validate`, then resolves the connection part of `AppContext` lazily (commands like
  `completion`, `help`, `version`, `config path`, `inspect` never touch config or network), (3) runs the
  `Invocation`, (4) maps `Either[BambuError, Rendered]` to output and exit code (`error.kind.exitCode`). Commands write only through the context's writers, never `println` [R5 §A3.11].
- A pre-parse pass (`GlobalOpts.appearance`) handles `--color`, `--no-color`, `NO_COLOR` and `--ascii` so that even usage
  errors are drawn correctly. `--color always` wins over `NO_COLOR` and means 16 colours when the terminal is unknown.
- Version: `IVersionProvider` backed by `BuildInfo`.
- SIGINT: a shutdown hook closes MQTT/FTPS/camera sockets (clean DISCONNECT so the broker frees the client
  slot [R3 §8.1]) and restores the cursor; exit 130.
- Bare root: the root command's own `Invocation` implements the §2 dispatch (TUI / welcome / usage).
- Logging: JUL reset and bridged; in CLI mode stderr handler at WARN, `-v` INFO, `-vv` DEBUG, `-vvv` wire
  trace; the access code is redacted before any handler sees it [R5 §A8], [10-arch §12].

### 9.7 Annotation ↔ programmatic map (if annotations are chosen instead)

| Concept | Annotation style [R5 §A3.1] | Programmatic (`CommandLine.Model`, verified present in v4.7.7) |
|---|---|---|
| command | `@Command(name, aliases, description, subcommands)` class implementing `Callable[Integer]` | `CommandSpec.wrapWithoutInspection(callable).name(…)`, `root.addSubcommand(name, spec)` |
| option | `@Opt(names = Array("-y","--yes")) var yes: Boolean = false` | `OptionSpec.builder("-y","--yes").type(classOf[java.lang.Boolean]).arity("0").setter(…).build()` |
| inherited option | `scope = ScopeType.INHERIT` | `.scopeType(ScopeType.INHERIT)` |
| optional value | `arity = "0..1", fallbackValue = "1s"` | `.arity("0..1").fallbackValue("1s")` |
| negatable | `negatable = true` | `.negatable(true)` |
| no-echo prompt | `interactive = true, arity = "0"` | `.interactive(true).echo(false).prompt(…)` (we use `cli.Tty.secret` instead, which reads from `/dev/tty` with echo off, §3.3 [R5 §A3.3]) |
| mixin | `@Mixin var g: GlobalOpts` | `spec.addMixin("global", globalSpec)` |
| arg group | `@ArgGroup(exclusive = true, multiplicity = "1")` | `ArgGroupSpec.builder().exclusive(true).multiplicity("1").heading(…).addArg(…).build()`, `spec.addArgGroup(g)` |
| converter | `converter = Array(classOf[X])` | `.converters(x)` or `cmd.registerConverter(classOf[T], x)` |
| completion candidates | `completionCandidates = classOf[X]` | `.completionCandidates(iterable)` |
| hidden | `hidden = true` | `.hidden(true)` / `spec.usageMessage().hidden(true)` |
| native-image | generated `reflect-config.json` via `ReflectionConfigGenerator` build step [R5 §A3.9] | nothing (only `native-image.properties`) [R2 §3.3] |

## 10. Shell completion

Hybrid: the static tree (commands, options, enum values) comes from the generated script, so it needs no
process spawn; only the dynamic value kinds call back into the binary.

| Kind (`bambu __complete <kind> [PREFIX]`) | Source (never the network) | Used by |
|---|---|---|
| `profiles` | file names in `profiles.d/` + `profiles { }` keys of `config.conf` | `-p`, `profile use/show/remove/rename/set-code/trust` |
| `remote-files` | `$XDG_CACHE_HOME/bambu-a1-mini-ctl/files-<profile>.json`, refreshed by every `files ls/tree`, `print`, `timelapse ls`; entries older than 24 h are still offered | `files download/rm/mv/inspect`, `print sd:…`, `timelapse download/rm` |
| `remote-dirs` | same cache | `files ls/tree/mkdir`, `--to`, `--remote-dir` |
| `slots` | snapshot cache (backlog, 10-arch §10.7; until then the static `1 2 3 4 ext`): `1 PLA white`, `2 PLA yellow`, `ext` | `filament load/set/rfid`, `--ams-map` values |
| `objects` | cached 3MF of the running job | `skip` |
| `hms-codes` | active codes from the snapshot cache, then the bundled table by prefix | `hms explain` |
| `config-keys` | key table (§8.11.1) + existing keys | `config get/set/unset` |
| `filament-profiles` | bundled table | `filament set --profile` |
| `themes` | `molten frost phosphor`, Glyphora `Theme.presets` names, `file` | `--theme` |
| `scenarios` | `Scenarios.all` names (10-arch §13.2) | `--demo=`, `sim serve --scenario` |
| `events` | event type list | `events --filter/--on/--until/test` |
| `topics` | help topics | `help` |

Output: one candidate per line, `value<TAB>description` (description used by zsh and fish, stripped for bash).

- **bash / zsh:** `picocli.AutoComplete.bash("bambu", cmd)` [R5 §A3.7]. Dynamic options and positionals are
  declared with a single sentinel candidate (`__bambu_dyn_<kind>__`); `BashPostProcess` rewrites each array
  that contains a sentinel into `$(bambu __complete <kind> "${curr_word}" 2>/dev/null | cut -f1)`. The exact
  shape of the generated arrays is **UNVERIFIED** here: pin it with a golden test of the generated script and
  fail the build if a sentinel survives post-processing.
  The generated header and prologue are replaced by our own: in zsh picocli's would switch on `COMPLETE_ALIASES` and
  alias `compopt` for the whole shell. The zsh script starts with `#compdef bambu` and completes at once when `fpath`
  loads it. A value that names a local file has the picocli type `Path`, which makes the script complete files.
- **fish:** `FishCompletion.generate(spec)` walks `subcommands()`, `options()` (`names`, `description`,
  `completionCandidates`, `arity`) and emits `complete -c bambu -n '__fish_seen_subcommand_from …' -l … -d … -x -a '…'`;
  dynamic kinds become `-a '(bambu __complete <kind> (commandline -ct))'`.
- Hidden commands and hidden options are excluded. Aliases complete; abbreviations do not.
- Local file arguments (`print <FILE>`, `inspect`, `files upload`) use the shell's file completion filtered to
  `*.3mf`, `*.gcode` where applicable.
- Latency budget: `__complete` must not build the full command tree or load Glyphora; it is dispatched in
  `Main` before `Cli.build`. Pleasant only with the native binary [R5 §A9]; on the JVM launcher it still works (about 150–250 ms).

## 11. Test contract for the CLI

1. **Golden help**: every command's `--help` with `Ansi.OFF`, width 100 [R5 §A3.11]; the root help also at
   width 72 and with the banner (`Console.render` output is deterministic).
2. **Safety matrix** (`SafetyMatrixSpec`) over every command of the catalog; those without a command line yet go through the same
   `Dispatch`: every `confirm`/`typed` command returns 7 under `--no-input`
   without `-y`; `pause` returns 0 with no `-y` and no terminal; every W command returns 9 when the simulator is in
   `monitor-only`; `light` does not; `jog`, `home` and motion `gcode` return 6 in `RUNNING` **and** `PAUSE` with and
   without `--force`; `jog` returns 6 (`not_homed`) on the unhomed `idle` scenario; `__tiers` equals
   `docs/design/commands.tsv`.
3. **Dry-run goldens**: for each W command, `--dry-run --offline` output (topic + payload) compared against
   the payloads in [R3 §6]; field types are asserted (`print_speed.param` is a string, `calibration.option`
   an int) since wrong types are a suspected disconnect cause [R3 §8.1].
4. **Exit-code table test**: one scenario per code using fake ports.
5. **Output contract**: each command × `human` (not a tty), `json` (schema file per `kind` under
   `cli/test/resources/schema/`), `plain`; `--redact` leaves no serial/host in any format.
6. **Parse tests**: negatable options, `--watch` and `--demo` with and without a value, ArgGroup violations,
   every global option before and after the subcommand, the exclusive global pairs in all four positions (§9.3),
   `@file` is a plain argument, env/config defaults precedence, the never-from-config list (§9.5).
6a. **Stream contract under a pty**: stdout piped, terminal attached: `stop --json --demo=benchy` leaves exactly
   one JSON document on stdout and the question on the terminal; `--access-code` never echoes; with no terminal
   both return their exit code (7) without reading stdin (§3.3); `--watch` gives the terminal back. This is
   `scripts/pty-contract.py`; the styles that `stop` does not use come from the hidden `__probe confirm`.
7. **Completion goldens**: bash script (post-processed), fish script, `__complete` kinds against fixture caches.
8. **Native smoke** in CI against the binary: `--help` for every command, `completion bash`, one parse error
   (exit 2), `status --demo=idle --json`, each under `timeout` asserting the exit code [R2 §4.1, R5 §A3.9].
9. Fixtures: `MOCK-A1.json`, `MOCK-P1PNOAMS.json` from ha-bambulab as the starting point [R3 §9]; replace with
   redacted A1 mini captures from `mqtt dump --record` at the first hardware session.

## 12. Roadmap

**`docs/ROADMAP.md` is the plan** (milestones, tasks, acceptance commands, hardware gates). The table below is this
document's view of *which release* a command belongs to; where the two differ, the roadmap wins.

The tree in §8 is the complete design, about 90 commands. It is **not** the v0.1 scope. v0.1 (ROADMAP M0-M10) is
frozen to: `setup` (manual entry, discovery optional), `profile add/list/use/show/remove/set-code/trust`, `doctor`,
`status [--watch]`, `pause`, `resume`, `stop`, `speed`, `light`, `temp show/set/off`, `files ls/upload/download/rm`,
`inspect`, `print`, `mqtt dump`, `mqtt pushall`, `config path/view/validate`, `completion bash/zsh` (static), `version`, `help`,
`tui`, the globals of §2.1, outputs `human` + `json` (+ `ndjson` for `--watch`, `raw` for `mqtt dump`), `--demo`
and `--replay`. Everything else is backlog, grouped in the roadmap by the hardware question that gates it. In the
table, read "MVP" as "v0.1 if listed above, otherwise the first backlog milestone".

MVP = usable daily for one A1 mini in LAN + Developer Mode. v1 = complete control surface. Later = delight.

| Command | Stage | Notes |
|---|---|---|
| global options, output contract, exit codes, error catalogue, grouped help | MVP | banner can be the plain line first |
| `profile add / list / use / show / remove / set-code` | MVP | file store first; keyring v1 |
| `profile rename / trust` | v1 | |
| `doctor` (checks 1–10) | MVP | `--ftp`, `--camera` v1; `--terminal`, `--fix`, `--bundle` later |
| `discover` | v1 | passive; feeds `setup` |
| `setup` wizard | v1 | MVP uses `profile add` prompts |
| `tui`, bare `bambu` dispatch | MVP | per `30-tui.md` |
| `status` (human, json, plain, raw, `--watch`, `--field`) | MVP | |
| `status -o line / template` | MVP | cheap, high value |
| `status -o waybar`, `--cached`, snapshot cache | v1 | |
| `wait` | MVP | conditions `finished idle paused state layer percent`; temps v1 |
| `events` stream (`--filter`, NDJSON) | MVP | |
| `events --on / --notify / --hooks / test / list` | v1 | |
| `hms list / explain` | v1 | needs the generated table; MVP prints raw codes in `status` |
| `hms dismiss` | later | ⚑HW |
| `info` | MVP | |
| `print` (local 3MF, plate, auto map, preflight, upload, start) | MVP | the headline feature |
| `print --wait`, `sd:` remote files | MVP | |
| thumbnail in preflight | v1 | |
| `print --raw-gcode` | later | ⚑HW |
| `inspect` | MVP | shares code with `print` |
| `pause`, `resume`, `stop` | MVP | |
| `speed` | MVP | |
| `skip` | v1 | |
| `calibrate` | v1 | |
| `temp show / set / off` | MVP | |
| `temp preheat`, `--wait` | v1 | |
| `light` | MVP | works without Developer Mode |
| `fan` | v1 | |
| `home`, `jog` | v1 | after the sign test on hardware |
| `extrude`, `retract` | v1 | |
| `nozzle` | later | |
| `filament list` | MVP | |
| `filament load / unload / set / retry / continue / abort / profiles` | v1 | `ext` load after ⚑HW |
| `filament rfid / settings` | later | |
| `options` | later | |
| `files ls / upload / download / rm` | MVP | |
| `files tree / mkdir / du` | v1 | `tree` early: it resolves the SD layout unknowns |
| `files mv / inspect` | later | ⚑HW |
| `timelapse ls / download / rm` | v1 | |
| `timelapse prune / on / off / --convert` | later | |
| `camera snapshot` | v1 | no decoding, native-safe |
| `camera show`, `record`, `recording` | later | JPEG decode vs native-image |
| `logs` | later | |
| `gcode` | v1 | |
| `mqtt dump` (incl. `--record`, redacted by default) | MVP | needed to capture fixtures on day one |
| `sim serve` | v1 | arrives with the loopback servers (ROADMAP M6) |
| `mqtt sub / pub / pushall / version` | v1 | |
| `config path / view / get / set / validate` | MVP | |
| `config edit / init / unset`, `view --origin` | v1 | |
| `completion bash / zsh` | MVP | static first |
| `completion fish`, dynamic values, `--install` | v1 | |
| `version`, `help` + topics | MVP | |
| `--demo`, `--replay` | MVP | required for tests, CI smokes and screenshots |
| `__man`, REPL `shell`, multi-printer fan-out (`-p a,b`), plugin lookup `bambu-<name>` | later | REPL only if the TUI palette does not cover it [R5 §A3.8] |

## 13. Open questions and hardware-verify list

`docs/OPEN-QUESTIONS.md` is the working list (owner decisions D1..D17 with defaults, hardware facts H1..H14 with
the exact read-only check for each). The items below are this document's view; the ones settled by the review pass
are marked.

Decisions needed from the owner or `10-architecture.md`:

1. Programmatic DSL (recommended, §9.1) or annotations + generated reflect-config. **Settled: DSL (10-arch ADR-05).**
2. Binary name `bambu` and app id `bambu-a1-mini-ctl` (A1, A2). Owner decision D2.
3. Config format HOCON (A5) vs TOML/YAML; one file or the three-file split. **Settled: HOCON, layout of 10-arch §14.**
4. Single connection owner (daemon) or per-invocation connections (A4). **Settled: no daemon in v1 (ADR-09);
   `status --cached` reads the snapshot cache file (backlog).**
5. Whether `cli` may depend on `tui-dsl` for print-mode rendering (A7) or a shared render module is wanted.
   **Settled: shared views live in `uikit`; `cli` uses `Console.render` only (§9.6).**
6. Slot numbering shown to users: 1-based (`1..4`, this doc) vs wire 0-based as other CLIs use.
7. Is the bare command opening the TUI the wanted behaviour, or `status` + hint.

⚑HW items, each with the designed fallback:

| Item | Research | Fallback in this spec |
|---|---|---|
| `project_file.url` form, `bed_leveling` spelling | [R3 §6.5, §10 q4] | try `file:///sdcard/…`, then `ftp:///…`, then add `bed_levelling`; remember per profile |
| Nozzle/bed target via dedicated command vs G-code | [R3 §6.4, §10 q5] | `--via auto` tries both, confirms on `*_target_temper`, caches the winner |
| Developer Mode detector (`fun` bit 29 vs `flag3`) and firmware 01.09 semantics | [R3 §4.13, §10 q1] | also map `err_code 84033543` to exit 9; `doctor --json` prints raw flags |
| Which non-`print` commands need Developer Mode (camera, xcam, system) | [R3 §7.2] | treated as needing it, except `ledctrl` |
| External spool load/unload `target` (254 vs 255) | [R3 §6.8, §10 q8] | `filament load ext` gated behind an extra confirmation until verified |
| Jog sign for Y/Z | [R3 §6.4] | convention fixed in §8.5.5, 1 mm test first |
| Plain `.gcode` printing | [R3 §6.6, R4 §4.1] | `--raw-gcode` experimental, later |
| FTPS session reuse, `FEAT`, `RNFR/RNTO`, `MKD`, free space | [R4 §1.2, §8] | always resume; `mv` reports unsupported; `du` shows usage only; `doctor --ftp` reports whether the session was resumed and the reply to `FEAT` |
| FTPS writes and camera with Developer Mode off | [R4 §6.4] | write failure maps to exit 9 when `signatureRequired` |
| SD layout (`/image`, `/timelapse/thumbnail`, `/data/Metadata`) and timelapse container | [R4 §1.4, §5.1] | every directory optional; accept `.mp4 .avi .mov` |
| Camera resolution, fps, viewer limit; `pixelImage` at 1 fps | [R4 §2.1, R1 §17] | dimensions read from the JPEG; one connection; `show` is "later" |
| SSDP ports and interval on the A1 mini | [R4 §3.1] | listen on 2021 + 1990, 8 s window, manual `--host` always possible |
| Broker client limit | [R3 §8.1] | short-lived one-shots, clean DISCONNECT, `busy` error with hint |
| `mc_print.push_info` on A1 firmware | [R3 §3] | `log` events are opt-in |
| Bash completion post-processing of picocli's script | §10 | golden test; fall back to static-only completion |
| picocli features under native-image in programmatic mode (colour scheme, `AutoComplete`, `Console.isTerminal` reflection for `Ansi.AUTO`) | [R2 §3.3, R5 §A3.6] | we compute tty/colour ourselves and pass `Ansi.ON/OFF` explicitly; native smoke in CI |

---

## Review resolutions

Applied after the adversarial review of 2026-12-25 (28 findings). Numbers are the position of the finding in the
review JSON.

| # | Finding | Resolution in this document |
|---|---|---|
| 1 | Motion / raw G-code during a job specified three ways | `--force` redefined (§2.1): lifts only model mismatch and stale state. `--force overrides (unsafe)` hint removed (§6); F marks removed from the guard table, replaced by an explicit Override column (§5.2); `jog`, `home` (incl. `--x-only`), `gcode` motion are idle-only with no override (§8.5.4, §8.5.5, §8.10.1); `mqtt pub` is held to the same rules. New flag `--while-paused` for the paused-state filament operations |
| 2 | Three different core APIs | §0 A3 and §9 use the names of 10-arch §5: `PrinterState`, `BambuError`, `AppContext`, `Verdict`, `Approved`, `send(approved)`. No direct publish. `Main` lives in `app` |
| 3 | Command tree differs | This document's tree is the user-facing source; 10-arch and 30-tui were patched to it. Added `sim serve` (§8.10.3), `__sim`, `__project`; the tool log stays `logs tool`. `docs/design/commands.tsv` lists path, tier, readiness, wire command |
| 5 | Pause needs a confirmation | `pause` is `safe` (§5.1, §8.4.3) |
| 7 | Prompt contract vs Glyphora `Prompt`; access-code echo | §3.3 rewritten around `cli.Tty` (`/dev/tty`, echo off, no stdin fallback); `Prompt.*` only in `setup` / interactive `profile add`; pty test added (§11 item 6a) |
| 8 | No homed precondition in core | `homed` guard now exists in core (`NotHomed`); error `not_homed` added (§6); no override |
| 9 | Held jog keys | `jog` documents the `JogGate` limits (§8.5.5), error `jog_rate` (§6) |
| 10 | Exit codes conflict | §4 defers to `ErrorKind`; 11, 12, 124 exist in core; unconfirmed rule unified (§5.3): safe → 0 with a warning, others → 4 |
| 11 | Config specified three ways | Key table deleted from §8.11.1, replaced by a link to 10-arch §14; `profiles.d/`, `currentProfile`, `tls.mode`, `safety.jog-max-step-mm`, `safety.extrude-max-length-mm`, `presets`; the `-o` enum is six values (§3.1), `line`/`waybar`/`template` are command-local backlog |
| 12 | Secret handling | §2.3 follows the single resolver of 10-arch §14.4; `--access-code` stays as the value-less prompt flag; no silent keyring → file fallback (`profile add --store`, error `keyring_unavailable`) |
| 17 | Tiers and limits differ | §5.1 derives from the catalog; `fan set` caution, `jog` caution, `filament load/unload` confirm, `extrude` caution; typed token for `stop` is the word `stop`; extrude default 10 mm / hard 50 mm; TPU preset 230/35 |
| 18 | Developer Mode / first-run holes | `setup` is the one first-run flow with the Developer Mode explanation, cloud consequence and access-code-changes warning (§8.1); `doctor` capability matrix and `--ftp --write-test`; error `ftp_denied_dev_mode` |
| 19 | Scope | §12 preface freezes the v0.1 command set; the plan is `docs/ROADMAP.md` |
| 21 | Demo definitions disagree | `--demo[=SCENARIO]`, `BAMBU_DEMO=<scenario>`, scenario list owned by 10-arch §13.2 (§2.1) |
| 23 | Inherited options inside ArgGroups | §9.3: globals are plain inherited options; `GlobalOpts.validate` + deepest-match reads; parse tests in both positions |
| 26 | `Console.print` bypasses picocli writers | §9.6 rendering rule; `--watch` inline viewport only when stdout is a terminal (§3.3) |
| 27 | Snapshot cache, hooks, timeouts | `status --cached`, hooks, waybar/template marked backlog with their home in 10-arch §10.7/§10.8; `--timeout` is an overall deadline, phase timeouts are config keys (§2.1) |

Not applied here: none rejected in this document (the rejected parts of 19 and 28 are explained in 10-arch).
Findings 4, 13, 14 (core/protocol), 6, 15, 16, 20, 24, 25 (TUI), 22 and 28 are resolved in the other documents.

