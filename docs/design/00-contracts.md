# 00 — Contracts: who owns what, the type glossary, retired names

> **Reference** for whoever changes the design documents. To change the code begin with
> [the tour of the code](../develop/architecture.md).

One page that settles questions of the form "which document is right?". It defines nothing new;
every row points to the place that does. Written during the review pass that reconciled `10-architecture.md`,
`20-cli.md` and `30-tui.md`.

Rule for implementers: **when two documents disagree, the owner in section 1 is right and the other has a bug.** Fix
the bug in the same commit that notices it. `scripts/check-docs.sh` (ROADMAP M0-11) runs the greps of section 7.

---

## 1. Ownership

| Topic | Owner | Everyone else |
|---|---|---|
| Types, signatures, enum values, error kinds | `10-architecture.md` §5 (compiled) and §3.1 (seams, compiled as a stub) | import the names; never redefine |
| Tier, readiness, Developer Mode need and wire form of every command | 10-arch §7.4 catalog; machine form `docs/design/commands.tsv` | link by command path |
| Safety rules, overrides, limits, state matrix, G-code classes | 10-arch §8 | link; present, never decide |
| Exit-code numbers | `ErrorKind.exitCode`, 10-arch §5.7 and §9 | 20-cli §4 repeats them with examples |
| Files, config keys, env vars, profile and access-code resolution, timeouts | 10-arch §14 | link; no key tables elsewhere |
| Simulator, scenario names, `--demo` semantics | 10-arch §13 | name scenarios from §13.2 |
| Command names, flags, value syntax, output formats, prompts, help, completion | `20-cli.md` | the TUI echoes these spellings |
| Screens, layout, key bindings, themes, animation | `30-tui.md` | — |
| Order of work, v0.1 scope, hardware gates | `docs/ROADMAP.md` | design docs carry only a milestone map |
| Owner decisions and facts to verify on the printer | `docs/OPEN-QUESTIONS.md` | design docs carry a pointer |
| Protocol facts | `docs/research/03`, `04` | cite by section |

---

## 2. Type glossary

Package root `io.worxbend.bambu`. "Compiled" = the source in 10-arch compiles under the project's strict flags in the
scratch build (10-arch §0); "code" = the sources are the definition; "stub" = the signature compiles, the implementation is future work; "prose" = described,
not yet written as code.

| Type | Module . package | Defined in | State |
|---|---|---|---|
| `PrinterTarget`, `Serial`, `Secret`, `PrinterModel` | core . `core.model` | 10-arch §5.1 | compiled |
| `PrinterState` (and `Job`, `Heater`, `LinkState`, `GcodeState`, `JobPhase`, `ControlAuth`, `Capabilities`, `HomeFlags`) | core . `core.model` | §5.2 | compiled |
| `Ams`, `Tray`, `TrayRef`, `AmsActivity` | core . `core.model` | §5.3 | compiled |
| `HmsError`, `PrintError`, `HmsSeverity` | core . `core.model` | §5.4 | compiled |
| `Command` (sealed), `Tier`, `Readiness`, `AckMode`, `CommandMeta`, `CommandOutcome` | core . `core.command` | §5.5 | compiled |
| `CommandCatalog.meta(command): CommandMeta` | core . `core.command` | §7.4 (the table is the data) | code |
| `CommandEncoder`, `WireQuirks`, `TemperaturePath`, `ProjectUrl` | core . `core.command` | §7.4 | code |
| `Sequencer` | core . `core.session` | §7.4 | code |
| `PrinterEvent` (sealed), `Section`, `EventHub`, `Subscription` | core . `core.event` | §5.6, §11 | compiled |
| `LocalEventHub(initial, clock)` with `publish(event)`; `Mailbox` (internal) | core . `core.event` | §11 | code |
| `BambuError` (sealed), `ErrorKind`, `GuardViolation`, `TrustProblem` | core . `core.error` | §5.7, §9 | compiled |
| `MqttPort`, `FileStore`, `CameraSource`, `CameraStream`, `CameraFrame`, `RawImage`, `Discovery`, `Clock`, `PrinterConnector` | core . `core.port` | §5.8 | compiled |
| `PrinterSession`, `SessionSettings`, `SessionMode`, `AckWait`, `CommandGuard`, `Verdict`, `Approved`, `ConfirmRequest`, `ConfirmStyle`, `GuardOverrides` | core . `core.session` | §5.9 | compiled |
| `SessionLoop.start(connector, target, settings, clock): PrinterSession` | core . `core.session` | §7 | code |
| `Limits`, `LimitsConfig`, `SafetyConfig`, `ConfirmPolicy` | core . `core.session` | §8.2 | code |
| `DefaultCommandGuard` (constructor `private[session]`) | core . `core.session` | §8 | code |
| `GcodeClassifier`, `GcodeClass`, `GcodeLine` | core . `core.command` | §8.4 | code |
| `JogGate`, `RawJsonShape` (internal) | core . `core.session` | §8.2, §7.4 | code |
| `PendingAcks`, `Request`, `Task`, `CommandGoal` (internal) | core . `core.session` | §7.4 | code |
| `Io` (virtual-thread executor) | core . `core.session` | §7.1 | code |
| `LinkMachine`, `Backoff`, `MqttLink`, `SessionTimer`, `SessionChannels` (internal) | core . `core.session` | §7 | code |
| `ThreeMf`, `PlateInfo`, `FilamentUse`, `FilamentMapping`, `FilamentSource`, `FilamentFit` | core . `core.threemf` | 10-arch §10.5 | code |
| `LocalFile`, `RemoteName`, `CardFiles`, `CardAccess`, `PrintFile` | core . `core.files` | 10-arch §8.5 | code |
| `PrinterFit` | core . `core.session` | §8.1 step 4 | code |
| `FileGuard`, `FileOperation`, `FileVerdict` | core . `core.session` | §8.5 | code |
| `HeaterWatch` | core . `core.session` | §8 | prose |
| `TuiLauncher`, `CommandRunner`, `Ticker`, `JpegDecoder`, `UiStateStore`, `UiPrefs`, `UiSettings`, `LaunchOptions`, `LogRingSource`, `MotionLevel`, `GlyphTier`, `DemoRun`, `TuiDeps` | uikit . `uikit` | §3.1 | code |
| `Cli`, `AppContext`, `GlobalOpts`, `OutputFormat`; `CommandDef`, `Invocation`, `SpecBuilder`, `Conv` (`cli.dsl`) | cli . `cli` | 20-cli §9 | code |
| `Rendered`, `Output`, `Errors`, `OpenResources`, `SessionProvider`, `PrinterAccess`, `OpenSession`, `SimulatedSessions`, `LanSessions`, `PrinterContact`, `StateFeed`, `RememberedUi`; `JsonModel` (`cli.render`) | cli . `cli` | 20-cli §9.2, §3.2 | code |
| `ConfigDefaultProvider`, `UserConfig` | cli . `cli` | 20-cli §9.5 | code |
| `AccessCodes`, `Dialog` | cli . `cli` | 20-cli §2.3, §8.1 | code |
| `Tty`, `Confirm` | cli . `cli` | 20-cli §3.3 | code |
| `Glyphs` | uikit . `uikit` | 20-cli §3.4 | code |
| `BambuTheme`, `Palette` | uikit . `uikit` | 30-tui §1.2 | code |
| `Fmt`, `LiveView`; `StatusView`, `Banner` | uikit . `uikit`, `uikit.views` | 20-cli §8.3.1, §7.1 | code |
| `RenderBridge` | tui . `tui` | 10-arch §11 | prose (code in the doc) |
| `BambuTui`, `UiState`, `Msg`, `Action`, `Update`, `CameraSlot`, `Motion` | tui . `tui` | 30-tui §6 | prose |
| `AppPaths`, `Settings`, `Profile`, `Credentials`, `StateStore` | config . `config` | 10-arch §14 | code |
| `TlsContexts`, `PrinterTrust` (`TrustBasis`), `PrinterTrustManager`, `PinStore`, `TlsProbe` (`TlsGreeting`), `CertInfo`, `TrustFailure` | protocol . `protocol.tls` | 10-arch §10.1 | code |
| `LanConnector`, `LanRoute` | protocol . `protocol` | 10-arch §10.0 | code |
| `SimPrinter`, `SimConnector`, `SimClock`, `Scenarios`, `Recording`, `Recorder`, `Replay` | sim . `sim` | 10-arch §13 | code |
| `SimServer` | sim . `sim.net` | 10-arch §13.3 | code |
| `Main`, `Wiring`, `Platform` | app . `app` | 10-arch §3.1, §17 | code |
| `JvmMain`, `ImageIoJpegDecoder` | desktop . `desktop` | 10-arch §3.1 | prose |

The send path, once, because three versions of it used to exist:

```scala
session.guard.evaluate(command, session.state, overrides) match
  case Verdict.Allowed(approved)                    => session.send(approved)            // blocking: caller thread or core.session.Io
  case Verdict.NeedsConfirmation(request, confirm)  => if ui.ask(request) then session.send(confirm()) else cancelled
  case Verdict.Refused(violation)                   => Left(BambuError.Denied(violation, …))
```

`Approved` has a `private[session]` constructor: no UI can build one, so no UI can skip the guard. `request.style`
(`YesNo`, `TypedWord(word)`, `Checklist(items)`) is chosen by core; a UI only draws it.

---

## 3. Retired names

These appeared in earlier drafts. None of them exists. `scripts/check-docs.sh` fails if one reappears in `docs/design/`
outside a "Review resolutions" section or this table.

| Retired | Use instead |
|---|---|
| `PrinterSnapshot` | `PrinterState` |
| `CtlError` | `BambuError` |
| `CliContext`, `CliDeps` | `AppContext` |
| `Main` in package `cli` | `app.Main` |
| `UiBridge` | `tui.RenderBridge` (+ `CameraSlot` for camera frames) |
| `CorePort.scala`, "assumed core contract" | none; the TUI imports core types directly |
| `CameraDecoder` | `uikit.JpegDecoder` (and `CameraFrame.rgba`) |
| `session.assess(cmd)`, `session.send(cmd, confirmed)`, `publish(cmd)` | `guard.evaluate(...)` then `session.send(approved)` |
| `Verdict.NeedsConfirm(kind, …)`, `Verdict.Blocked` | `Verdict.NeedsConfirmation(request, confirm)`, `Verdict.Refused(violation)` |
| `ConfirmKind.DoublePress`, any double-press confirmation | does not exist; `ConfirmStyle` has three cases |
| `Tier.Destructive` | `Tier.Confirm` or `Tier.Typed` |
| `SnapshotUpdated`, `ConnectionChanged`, `JobTransition`, `HmsChanged`, `RawMessage`, `PushInfo` | `StateUpdated`, `LinkChanged`, `GcodeStateChanged` / `JobStarted` / `JobEnded`, `HmsRaised` / `HmsCleared`, the raw tap, `PrinterLog` |
| `ConnState` | `LinkState` |
| `ProfileStore` (TUI-side) | `deps.profiles` to read; `deps.runner.run(Vector("profile", …))` to change |
| `CommandRunner.run(line, out)` | `CommandRunner.run(argv): Result`, `complete(argv, word)` |
| `ManualClock` as the animation driver | `AnimationClock.freezeAt`, `ManualTicker`, `SimClock` (30-tui §6.9) |
| `bambu printer …` | `bambu profile …` |
| `bambu print start`, `bambu print pause/resume/stop` | `bambu print <FILE>`, `bambu pause`, `bambu resume`, `bambu stop` |
| `mqtt dump --redact` | `mqtt dump --record FILE` (redacted by default; `--no-redact`) |
| `status --refresh`, `--require-ack`, `--allow-model-mismatch` | `mqtt pushall`; none (`--no-wait` is the opt-out); `--force` |
| `bambu debug logs` | `bambu logs tool` |
| `profiles.conf`, `printers.d/`, `ui.json`, `~/.config/bambu/` | `profiles.d/<name>.conf`, `state.json`, `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/` |
| keys `printers.*`, `default-printer`, `selected-printer`, `current-profile`, `tls.verify`, `access-code-command`, `safety.max-jog-mm`, `safety.max-extrude-mm`, `quirks.<profile>.temp-via`, `ui.temp-presets`, `notify { }` | `profiles.*`, `default-profile`, `currentProfile` (state.json), `tls.mode`, `access-code { source = "command" }`, `safety.jog-max-step-mm`, `safety.extrude-max-length-mm`, `profiles.<name>.quirks.temp-path`, `presets { }`, `hooks { }` |
| output formats `table`, `yaml` | `human`, `wide`, `plain`, `json`, `ndjson`, `raw` |
| scenario names `print`, `fail`, `flaky` | `benchy`, `first-layer-fail`, `flaky-wifi` |
| binary names `a1ctl`, `bambuctl`, `bctl` (research docs 01, 02, 03, 05 use them as placeholders) | `bambu` |

---

## 4. Decisions taken in the review pass

Each is recorded where its owner document states it; this is the index.

| # | Decision | Where |
|---|---|---|
| 1 | Four tiers: `Safe`, `Caution`, `Confirm`, `Typed`. Core returns the confirmation style and word | 10-arch §5.5, §8.1 |
| 2 | `Pause` is `Safe`: one key, no flag, no terminal needed | §7.4 |
| 3 | `Stop` is `Typed` with the literal word `stop`, never the job name | §7.4, §8.1 |
| 4 | No motion (home, jog, motors off, calibrate, motion G-code) while a job is active **or paused**; no override | §8.3 |
| 5 | `--force` lifts only a model mismatch and a stale state, and makes the confirmation typed | §8.1 |
| 6 | `--while-paused` permits filament load/unload, extrude/retract and thermal raw G-code in `PAUSE` | §8.1 |
| 7 | Jog needs homed axes; one jog in flight; travel budget 20 mm/s X/Y, 5 mm/s Z; default step 1 mm | §8.1, §8.2 |
| 8 | `ControlAuth` resolves on the first full frame; no flags means `Open`; `84033543` flips it to `SignatureRequired` | §7.6 |
| 9 | A sent but unconfirmed non-`Safe` command is exit 4; `Safe` is exit 0 with a warning | §7.4 |
| 10 | Exit codes 11 (TLS trust), 12 (partial), 124 (deadline) are part of `ErrorKind` | §5.7, §9 |
| 11 | Command tree is 20-cli's; first run is `bambu setup` | 20-cli §8 |
| 12 | Config: `config.conf`, `profiles.d/`, `credentials.conf` (explicit opt-in), `state.json`; one XDG name | §14.1 |
| 13 | One access-code resolver; a keyring failure is an error, never a silent plaintext read | §14.4 |
| 14 | `--demo[=SCENARIO]`, default `benchy`; one scenario list | §13.2 |
| 15 | TLS trust does not depend on SNI; default SNI is whatever the stack sends for the host | §10.1 |
| 16 | Blocking I/O runs on core's virtual-thread executor, never on Glyphora's `Async` pool or render thread | ADR-08, 30-tui §6.2 |
| 17 | CLI prompts use `/dev/tty` through `cli.Tty`; stdout carries data only; `Console.print` is never called | 20-cli §3.3, §9.6 |
| 18 | Global options are plain inherited options; exclusivity in `GlobalOpts.validate` | 20-cli §9.3 |
| 19 | TUI keymap: reserved global set, no key both bound and a prefix, refresh `ctrl+r`, HUD `f9` | 30-tui §6.8 |
| 20 | Animation durations are multiples of 80 ms, at least 160 ms | 30-tui §5.1 |
| 21 | Ten modules stay (the review's folding proposal is rejected); the scope is frozen instead | ADR-03, ROADMAP |
| 22 | The native binary has no live camera preview until a pure JPEG decoder exists | ADR-13, 30-tui §3.6 |

---

## 5. Mappings

### 5.1 CLI event type strings (20-cli §8.3.3) to core events

`cli` maps; it never diffs states itself.

| CLI `type` | Core `PrinterEvent` |
|---|---|
| `connected` / `disconnected` | `LinkChanged` to / from `LinkState.Online` |
| `state.changed` | `GcodeStateChanged` |
| `job.started` | `JobStarted` |
| `job.paused` / `job.resumed` | `JobPaused` / `JobResumed` |
| `job.finished` / `job.failed` | `JobEnded(phase = Finished)` / `JobEnded(phase = Failed)` |
| `job.progress` | derived in `cli` from `StateUpdated` (percent step filter); the only derived type |
| `layer.changed` | `LayerChanged` |
| `stage.changed` | `StageChanged` |
| `filament.changed`, `filament.runout` | `FilamentActivity`, `JobPaused(stage = runout)` |
| `hms.raised` / `hms.cleared` | `HmsRaised` / `HmsCleared` |
| `error.raised` | `PrintErrorRaised` (`error.cleared`: from `StateUpdated`, section `Hms`) |
| `control.changed` | `ControlAuthChanged` |
| `temp.reached`, `speed.changed`, `light.changed`, `sdcard.changed` | from `StateUpdated.changed` sections `Temperatures`, `Speed`, `Lights`, `Storage` |

### 5.2 CLI command to core command

`docs/design/commands.tsv`, columns `path`, `core_command`, `tier`, `readiness`, `developer_mode`, `wire`, `scope`.
`bambu __tiers` must print the same data from `CommandCatalog`; a test compares the two.

---

## 6. Known gaps between the designs and the compiled contract

Listed so nobody discovers them halfway through a task. Each is backlog and needs its core change first.

| Design feature | Missing in core | Do this first |
|---|---|---|
| `hms dismiss`, TUI "clear error" / "ignore" | no `Command` case for `print.clean_print_error` | verify the wire command on hardware, then add the case and a catalog row |
| `filament settings` | no `Command` case for `print.ams_user_setting` | same |
| snapshot cache, hooks, `status -o line/waybar/template` | components described in 10-arch §10.7, §10.8 only | backlog milestones |

---

## 7. What `scripts/check-docs.sh` checks

1. None of the retired identifiers of section 3 occurs in `docs/design/*.md` above a `## Review resolutions` heading,
   except in this file: `PrinterSnapshot|CtlError|CliContext|CliDeps|UiBridge|CorePort|CameraDecoder|assess\(|DoublePress|ConnState|bambu printer |bambu print (start|pause|resume|stop)\b|profiles\.conf|ui\.json|current-profile|--require-ack|--allow-model-mismatch`.
   Lines that state a name does not exist (they contain `There is no` or `needs no`) are exempt.
2. Every scenario name used in `docs/` is in 10-arch §13.2.
3. Every `bambu <path>` in a 30-tui code span or mockup is a `path` in `commands.tsv`; in the README, `docs/guide/`,
   `docs/develop/` and the first page of the website it is one whose scope is `v0.1`.
4. No private address, 15-character serial or 8-digit access code literal in `docs/`, fixtures or goldens
   (`<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>` are the placeholders).
5. The scala blocks of 10-arch §5 equal the sources under `core/src` (`scripts/extract-contract.py`; `--write` pastes
   the blocks into the sources).
6. A relative link in these documents, the README, the changelog, the list of licences and the community files leads to a file, and to a heading if it names
   one.
7. Every help text finds its place in the manual page (`scripts/build-man.py`), and `groff`, where there is one, has no
   warnings.

Three more checks hold documents to the program. `KeyReferenceSpec` writes and compares `docs/guide/keys.md`, `HelpSpec`
the help texts from which the page "All options" and the manual page are made, and `scripts/check-examples.py` runs the
examples of the README, the guide and the first page of the website with the packaged tool (CI does it after the jar is
built).
