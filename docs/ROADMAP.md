# Roadmap

> **What is done:** everything of v0.1 that needs no printer. **What is next:** the owner tries it with a real printer
> (gates G1 to G6), which no agent or test may do. Then follow the tasks that depend on it, and the first release.

Written as a plan on 2026-12-25. Done tasks are the commits on `main` (`git log --oneline`). This file owns the **order of work**: milestones, tasks, acceptance
checks, dependencies, what may run in parallel, and the hardware gates. The design documents say *what* to build
(`docs/design/`); when they mention a build order they point here.

## How to use this file

- **One task = one small commit, pushed straight to `main`.** `main` is the only branch. A task is done when its
  acceptance command exits 0 **and** `./mill __.compile && ./mill __.test` is green. Commit subject: `<task id>: <title>`
  (for example `M1-05: report document merge`).
- **Task ids are stable.** Other documents cite them (`M0-08`, `M0-09`, `M0-11`, `M4-01`). Add new tasks at the end of a
  milestone; never renumber.
- **Lane** column: within one milestone, tasks in different lanes touch disjoint files and may be done concurrently
  (by parallel agents or in any order) once their dependencies are done. Tasks in the same lane are sequential. A
  parallel worker rebases on `main` before pushing; nobody force-pushes.
- **Acceptance** is a command to run from the repository root. `./mill app.run …` runs the JVM entry point in
  development. Exit codes of the tool itself are asserted in tests and in `scripts/smoke-cli.sh` (Mill's `run` reports
  any non-zero exit of the program as its own failure, so do not assert tool exit codes through `./mill app.run`).
- **Nothing before gate G1 needs a printer**, and no agent ever talks to one. Tasks marked **OWNER** are run by the
  owner at the printer, from a checklist in section "Hardware gates". An agent that reaches a gate stops and reports
  `waiting for gate Gn`.
- Placeholders everywhere: `<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>`. Real values never enter the repository,
  fixtures, goldens, logs pasted into issues, or commit messages.

## v0.1 scope (frozen)

Everything outside this box is backlog (milestones M11+) and must not be started before M10 is done.

| Area | In v0.1 |
|---|---|
| Commands | `setup` (manual host entry), `profile add/list/use/show/remove/set-code/trust`, `doctor`, `status [--watch]`, `pause`, `resume`, `stop`, `speed`, `light`, `temp show/set/off`, `files ls/upload/download/rm`, `inspect`, `print`, `mqtt dump`, `mqtt pushall`, `config path/view/validate`, `completion bash/zsh`, `tui`, `version`, `help`; developer tools `sim serve`, hidden `__tiers`, `__sim`, `__project` |
| Global options | `-p`, `--host`, `--serial`, access-code sources, `--tls`, `-o human/json` (+ `ndjson` for `--watch`, `raw` for `mqtt dump`), `--json`, `--field`, `--color`, `--ascii`, `--redact`, `-q`, `-v`, `--debug`, `-y`, `--no-input`, `-n/--dry-run`, `--force`, `--timeout`, `--demo[=SCENARIO]`, `--replay` |
| Safety core | the whole guard of 10-arch §8 for **every** command in the catalog, including the ones whose CLI arrives later (the matrix test must be complete from M3) |
| TUI | Dashboard, Job, Temps, Files, Log; theme `molten` + ASCII / 16-colour fallback; layouts `Wide` and `Compact`; six animations (A04, A07, A08, A14 spinner, A17, A19) |
| Simulator | stage A (in-memory `SimConnector`, scenarios `benchy idle monitor-only runout first-layer-fail flaky-wifi legacy-firmware`, JSONL replay) and the loopback MQTT and FTPS servers needed to test the real adapters |
| Distribution | native binary (linux amd64, arm64) and JVM tarball from one tagged release |
| Not in v0.1 | camera, motion (`home`, `jog`, `extrude`), filament/AMS control, calibration, `skip`, `gcode`, `mqtt sub/pub`, `events`, `wait`, hooks, `hms`, history, snapshot cache, discovery (optional stretch in M6), timelapse, printer logs, themes other than `molten`, the other 24 animations, command line `:`, Settings/Picker/MQTT/Control/Filament/Camera/Events screens |

## Milestones at a glance

| M | Name | Demo when done | Printer? |
|---|---|---|---|
| M0 | Bootstrap and spikes | `./mill app.run --version`; `./mill app.run tui` shows a Glyphora screen; CI green; native binary completes a TLS + MQTT + FTPS round trip on loopback | no |
| M1 | Contracts and report pipeline | `./mill app.run __project <fixture.json>` prints the typed state as JSON | no |
| M2 | Fake printer | `./mill app.run __sim benchy --frames 5` prints simulated report frames; scenarios replay deterministically | no |
| M3 | Session, guard, first CLI slice | `status`, `pause`, `resume`, `stop`, `speed`, `light`, `temp` work end to end on `--demo` with correct exit codes | no |
| M4 | TUI slice | `./mill app.run tui --demo` shows a print progressing; `p` pauses, `X` asks for the word `stop` | no |
| M5 | Configuration and profiles | `profile add/list/use`, `config view --origin`, access-code resolution, logs | no |
| M6 | Real printer, read-only | `sim serve` + `status` over real TLS on loopback; then **gate G1**: `doctor`, `status`, `tui`, `mqtt dump` on the owner's printer | G1 |
| M7 | Control | **gate G2**: light, bed 40 °C, pause/resume/speed/stop on a sacrificial print | G2 |
| M8 | Files and print | `files ls/upload/download/rm`, `inspect`, `print`; **gate G3**: one small supervised print | G3 |
| M9 | TUI v0.1 screens | Job, Temps, Files (with print start), Log; six animations | no (G2/G3 re-check from the TUI) |
| M10 | Release v0.1.0 | tagged release with native and JVM artifacts, README with real screenshots | no |
| M11+ | Backlog | camera (G4), motion (G5), filament (G6), observability, power tools, delight | per group |

Order and overlap: `M0 → M1 → M2 → M3 → M4`. `M5` can start after M1-02 and run beside M2-M4. `M6` needs M3 and M5.
`M7` needs G1. `M8` software tasks can start after M3 (beside M6); its gate needs G2. `M9` needs M4 and, for Files,
M8-05. `M10` needs everything.

```
M0 ─► M1 ─► M2 ─► M3 ─► M4 ─────────────► M9 ─► M10
        └──────► M5 ──┐  └─► M8 (software) ─┘
                      └─► M6 ─ G1 ─► M7 ─ G2 ─► M8 gate G3
```

---

## M0 — Bootstrap and spikes

Outcome: a repository that builds, lints, tests and runs in CI; a hello CLI; a hello Glyphora screen; and the three
spikes whose failure would change the architecture (TUI ticks, native TLS + MQTT, native FTPS session reuse).

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M0-01 | Mill build with the ten modules and one `Versions` object | `mill`, `.mill-version`, `.mill-jvm-version`, `build.mill`, `{core,protocol,config,sim,uikit,cli,tui,app,desktop}/src/io/worxbend/bambu/<module>/package.scala` | `./mill __.compile` | — | A |
| M0-02 | Formatter and linter configuration | `.scalafmt.conf`, `.scalafix.conf` (10-arch §17.2) | `./mill mill.scalalib.scalafmt/checkFormatAll && ./mill __.fix --check` | M0-01 | A |
| M0-03 | Repository hygiene files | `LICENSE` (MIT), `SECURITY.md`, `CHANGELOG.md`, `AGENTS.md` (one line pointing to `CLAUDE.md`), `.gitignore` additions (`out/`, `dist/`, `*.local.conf`, `docs/hardware-log.local.md`) | `test -f LICENSE -a -f SECURITY.md -a -f AGENTS.md` | — | B |
| M0-04 | `core.AppInfo` and the first test | `core/src/io/worxbend/bambu/core/AppInfo.scala`, `core/test/src/io/worxbend/bambu/core/AppInfoSpec.scala` | `./mill core.test` | M0-01 | A |
| M0-05 | Hello CLI: programmatic picocli root, `--version`, `--help`, `version`, exit-code plumbing | `cli/src/io/worxbend/bambu/cli/{Cli,ExitCodes,AppContext}.scala`, `cli/src/io/worxbend/bambu/cli/dsl/CommandDsl.scala`, `app/src/io/worxbend/bambu/app/{Main,Wiring,Platform}.scala`, `app/test/src/io/worxbend/bambu/app/HelloCliSpec.scala` | `./mill app.test && ./mill app.run --version` | M0-04 | A |
| M0-06 | Hello Glyphora screen behind `bambu tui` | `uikit/src/io/worxbend/bambu/uikit/Seams.scala` (`TuiLauncher`, minimal `TuiDeps`), `tui/src/io/worxbend/bambu/tui/{Launcher,BambuTui}.scala`, `cli/src/io/worxbend/bambu/cli/commands/TuiCmd.scala`, `tui/test/src/io/worxbend/bambu/tui/HelloTuiSpec.scala` (Pilot: title visible, `q` exits) | `./mill tui.test` (manual look: `./mill app.run tui`) | M0-05 | A |
| M0-07 | Spike: ambient ticks without `tickRate` (spinner spins, toast expires, zero draws when idle) | `tui/test/src/io/worxbend/bambu/tui/spike/TickSpikeSpec.scala` (tag `slow`), result row in `docs/design/10-architecture.md` §0 | `./mill tui.test.testOnly '*TickSpikeSpec'` | M0-06 | C |
| M0-08 | Spike: **native** binary does a real TLS 1.2 handshake and an MQTT connect/subscribe/publish round trip against a loopback stub whose CA has no key-usage extension | `protocol/src/io/worxbend/bambu/protocol/mqtt/PahoMqtt.scala` (minimal), `protocol/resources/META-INF/native-image/org.eclipse.paho/org.eclipse.paho.client.mqttv3/reachability-metadata.json`, `sim/src/io/worxbend/bambu/sim/net/{MqttCodec,SimBroker}.scala` (minimal), `sim/resources/io/worxbend/bambu/sim/tls/sim-printer.p12`, `cli/src/io/worxbend/bambu/cli/commands/hidden/ProbeCmd.scala` (`__probe mqtt`), `scripts/spike-native.sh` | `scripts/spike-native.sh mqtt` (builds `./mill show native.nativeImage`, starts the stub from the jar, runs `<bin> __probe mqtt` under `timeout 30`; exit 0) | M0-05 | D |
| M0-09 | Spike: **native** FTPS client with TLS session reuse on the data channel against a loopback stub that requires it | `protocol/src/io/worxbend/bambu/protocol/ftps/PrinterFtpsClient.scala` (the reuse subclass), `sim/src/io/worxbend/bambu/sim/net/SimFtps.scala` (minimal), `__probe ftps` in `ProbeCmd.scala` | `scripts/spike-native.sh ftps` | M0-05 | E |
| M0-10 | CI: format, lint, compile, test, boundaries, jar smoke | `.github/workflows/checks.yml`, `scripts/check-boundaries.sh`, `scripts/smoke-cli.sh`, `desktop/src/io/worxbend/bambu/desktop/JvmMain.scala`, `scripts/bambu` | `scripts/check-boundaries.sh && ./mill desktop.writeAssembly && scripts/smoke-cli.sh --jar dist/bambu.jar`; then `gh run watch --exit-status "$(gh run list -w Checks -b main -L 1 --json databaseId -q '.[0].databaseId')"` | M0-06 | B |
| M0-11 | Docs consistency check | `scripts/check-docs.sh` (rules 1-4 of `docs/design/00-contracts.md` §7), step in `checks.yml` | `scripts/check-docs.sh` | M0-01 | F |
| M0-12 | CI job `native-smoke` | `.github/workflows/checks.yml` (job), `build.mill` (`native` options) | the `native-smoke` job of the latest run on `main` is green: `gh run view --json jobs -q '.jobs[] \| select(.name=="native-smoke") \| .conclusion' "$(gh run list -w Checks -b main -L 1 --json databaseId -q '.[0].databaseId')"` prints `success` | M0-08, M0-10 | D |
| M0-13 | Record spike results; decide `MiniMqtt` yes/no | `docs/design/10-architecture.md` §0 rows ("NOT TESTED" → result), ADR-06 note | `scripts/check-docs.sh` | M0-07, M0-08, M0-09 | F |

Exit criteria: all three spikes pass, or their documented fallback is chosen in M0-13 (`tickRate = 100.millis`;
`MiniMqtt` instead of Paho; the JVM jar as the only distribution). If M0-08 or M0-09 fails on native, **stop and tell
the owner** before M1: it changes OPEN-QUESTIONS D4.

Result (M0-13): all three spikes passed, so no fallback is used: no `tickRate`, Paho stays, the native binary stays the
headline download. This is loopback evidence on linux-amd64 only; the printer is first met at gate G1.

---

## M1 — Contracts and report pipeline

Outcome: the compiled contract of 10-arch §5 is real code; a report JSON becomes a typed `PrinterState` and a list of
events; commands encode to the exact wire JSON. Pure code, no threads, no sockets.

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M1-01 | Model sources, pasted from 10-arch §5.1-5.4, and the errors of §5.7 that `LinkState.Failed` carries | `core/src/io/worxbend/bambu/core/{model/{Identity,PrinterState,Ams,Hms},error/BambuError}.scala` | `./mill core.compile` | M0-04 | A |
| M1-02 | Command, event, port and session interfaces (§5.5, 5.6, 5.8, 5.9); `ErrorKind` exit-code test | `core/src/io/worxbend/bambu/core/{command/Command,event/PrinterEvent,event/EventHub,port/Ports,session/PrinterSession}.scala`, `core/test/src/io/worxbend/bambu/core/error/ErrorKindSpec.scala` | `./mill core.test.testOnly '*ErrorKindSpec'` | M1-01 | A |
| M1-03 | Docs equal code: extract §5 blocks and diff against `core/src` | `scripts/extract-contract.py`, `scripts/check-docs.sh` (rule 5) | `scripts/check-docs.sh` | M1-02, M0-11 | B |
| M1-04 | Report fixtures (derived from ha-bambulab mock data, MIT) and fixture hygiene grep | `core/test/resources/fixtures/reports/{a1-full,a1-version,p1p-noams-deltas}.json`, `core/test/resources/fixtures/README.md`, `scripts/check-boundaries.sh` | `scripts/check-boundaries.sh` | M0-10 | B |
| M1-05 | `Lenient` readers and `ReportDocument.merge` (deep merge, AMS trays by `id`, full-frame detection) | `core/src/io/worxbend/bambu/core/report/{Lenient,ReportDocument}.scala`, specs | `./mill core.test.testOnly '*ReportDocumentSpec'` | M1-01 | A |
| M1-06 | Stage table | `core/resources/io/worxbend/bambu/core/stage/stages.tsv`, `core/src/io/worxbend/bambu/core/report/StageTable.scala`, spec | `./mill core.test.testOnly '*StageTableSpec'` | M1-01 | C |
| M1-07 | HMS text table and its generator | `scripts/gen-hms.py`, `core/resources/io/worxbend/bambu/core/hms/hms_en.json`, `core/src/io/worxbend/bambu/core/report/HmsTable.scala`, spec | `./mill core.test.testOnly '*HmsTableSpec'` | M1-01 | D |
| M1-08 | Projector: link, job, progress, stage; golden JSON harness (`BAMBU_GOLDEN_UPDATE=1`) | `core/src/io/worxbend/bambu/core/report/{Projector,JobTracker,CanonicalJson}.scala`, `core/test/resources/fixtures/golden/*.json`, `ProjectorJobSpec.scala` | `./mill core.test.testOnly '*ProjectorJobSpec'` | M1-05, M1-06 | A |
| M1-09 | Projector: temperatures, fans, speed, lights, network, storage, home flags | `Projector.scala`, `ProjectorHardwareSpec.scala` | `./mill core.test.testOnly '*ProjectorHardwareSpec'` | M1-08 | A |
| M1-10 | Projector: AMS and external spool | `AmsProjector.scala`, `Projector.scala`, `ProjectorAmsSpec.scala` | `./mill core.test.testOnly '*ProjectorAmsSpec'` | M1-09 | A |
| M1-11 | Projector: HMS, `print_error`, capabilities, `ControlAuth` (the four `fun`/`flag3` combinations, including "neither present → `Open`") | `Projector.scala`, `ProjectorAuthSpec.scala` | `./mill core.test.testOnly '*ProjectorAuthSpec'` | M1-10, M1-07 | A |
| M1-12 | `Differ`: state pairs to ordered events; event goldens | `core/src/io/worxbend/bambu/core/report/Differ.scala`, `golden/*.events.txt`, spec | `./mill core.test.testOnly '*DifferSpec'` | M1-11 | A |
| M1-13 | `Redactor` (serial, host, access code, SSID, `sn` fields) | `core/src/io/worxbend/bambu/core/report/Redactor.scala`, spec | `./mill core.test.testOnly '*RedactorSpec'` | M1-01 | E |
| M1-14 | `Sequencer` and `CommandEncoder` with golden payloads for every `Command` | `core/src/io/worxbend/bambu/core/session/Sequencer.scala`, `core/src/io/worxbend/bambu/core/command/CommandEncoder.scala`, `core/test/resources/fixtures/golden/commands/*.json`, spec | `./mill core.test.testOnly '*CommandEncoderSpec'` | M1-02 | F |
| M1-15 | `CommandCatalog` (tier, readiness, ack mode, timeouts) equal to `docs/design/commands.tsv` | `core/src/io/worxbend/bambu/core/command/CommandCatalog.scala`, `CommandCatalogSpec.scala` | `./mill core.test.testOnly '*CommandCatalogSpec'` | M1-02 | G |
| M1-16 | `LocalEventHub` and `Mailbox` (conflation, overflow → `Lagged`, wake on empty → non-empty) | `core/src/io/worxbend/bambu/core/event/{LocalEventHub,Mailbox}.scala`, spec | `./mill core.test.testOnly '*MailboxSpec'` | M1-02 | H |
| M1-17 | Hidden `bambu __project <file>` | `cli/src/io/worxbend/bambu/cli/commands/hidden/ProjectCmd.scala`, `app/test/src/io/worxbend/bambu/app/ProjectCmdSpec.scala` | `./mill app.run __project core/test/resources/fixtures/reports/a1-full.json \| python3 -m json.tool > /dev/null` | M1-12, M0-05 | A |

---

## M2 — Fake printer (simulator stage A)

Outcome: an in-memory A1 mini that produces realistic report frames through the real merge and projection code,
reacts to commands, and replays recordings. From here on every feature is built and demonstrated against it.

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M2-01 | `SimClock`, `Scenario` DSL, `SimPrinter` base state and full/delta frame generation | `sim/src/io/worxbend/bambu/sim/{SimClock,Scenario,SimPrinter}.scala`, `sim/resources/io/worxbend/bambu/sim/base/a1mini-idle-full.json`, spec | `./mill sim.test.testOnly '*SimPrinterSpec'` | M1-12 | A |
| M2-02 | Command handling and thermal model (acks after 50-150 ms of simulated time, first-order heater lag, job state machine) | `SimPrinter.scala`, `SimCommandsSpec.scala` | `./mill sim.test.testOnly '*SimCommandsSpec'` | M2-01, M1-14 | A |
| M2-03 | Scenarios `benchy` (default) and `idle` (axes not homed) | `sim/src/io/worxbend/bambu/sim/Scenarios.scala`, spec | `./mill sim.test.testOnly '*ScenariosSpec'` | M2-02 | A |
| M2-04 | Scenarios `monitor-only` (`fun` bit 29, replies `84033543`) and `legacy-firmware` (no auth flags) | `Scenarios.scala`, `ScenarioAuthSpec.scala` | `./mill sim.test.testOnly '*ScenarioAuthSpec'` | M2-03 | A |
| M2-05 | Scenarios `runout` and `first-layer-fail` | `Scenarios.scala`, `ScenarioFailureSpec.scala` | `./mill sim.test.testOnly '*ScenarioFailureSpec'` | M2-04 | A |
| M2-06 | `SimConnector`: in-memory `MqttPort`, `FileStore` (SD tree with two sliced 3MFs), `CameraSource` (frames with `rgba`), `Discovery` | `sim/src/io/worxbend/bambu/sim/SimConnector.scala`, spec | `./mill sim.test.testOnly '*SimConnectorSpec'` | M2-02 | B |
| M2-07 | Scenario `flaky-wifi` (link drops every 40 s of simulated time) | `Scenarios.scala`, `SimConnector.scala`, spec | `./mill sim.test.testOnly '*FlakyWifiSpec'` | M2-05, M2-06 | A |
| M2-08 | `Recording` and `Replay` (JSONL, redacted by default) | `sim/src/io/worxbend/bambu/sim/{Recording,Replay}.scala`, spec | `./mill sim.test.testOnly '*ReplaySpec'` | M2-01 | C |
| M2-09 | Hidden `bambu __sim <scenario>`; generated `streams/sim-*.jsonl`; stream-replay invariants ("a value never flickers to absent") | `cli/src/io/worxbend/bambu/cli/commands/hidden/SimCmd.scala`, `core/test/resources/fixtures/streams/sim-*.jsonl`, `core/test/src/io/worxbend/bambu/core/report/StreamReplaySpec.scala` | `./mill core.test.testOnly '*StreamReplaySpec' && ./mill app.run __sim benchy --frames 5` | M2-03, M2-08 | C |
| M2-10 | Determinism: same seed and clock give byte-identical frames | `sim/test/src/io/worxbend/bambu/sim/DeterminismSpec.scala` | `./mill sim.test.testOnly '*DeterminismSpec'` | M2-03 | D |

---

## M3 — Session, guard, first CLI slice

Outcome: the single-writer session, the complete safety guard, and the first commands, all proven on `--demo`.
`bambu status --demo`, `bambu pause --demo=benchy` (exit 0, no prompt), `bambu stop --demo=benchy < /dev/null`
(exit 7), `bambu light off --demo=idle --dry-run` (prints the payload).

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M3-01 | `Io` executor, `Backoff`, `LinkMachine` | `core/src/io/worxbend/bambu/core/session/{Io,Backoff,LinkMachine}.scala`, specs | `./mill core.test.testOnly '*LinkMachineSpec'` | M1-02 | A |
| M3-02 | `SessionLoop.start`: connect sequence, first full frame, `awaitOnline`, close | `core/src/io/worxbend/bambu/core/session/SessionLoop.scala`, `SessionConnectSpec.scala` | `./mill core.test.testOnly '*SessionConnectSpec'` | M3-01, M2-06, M1-16 | A |
| M3-03 | `PendingAcks` and `send`: every `AckMode`, deadline → `Unconfirmed`, `84033543` → `Denied(DeveloperModeOff)` and `ControlAuth` flip | `core/src/io/worxbend/bambu/core/session/PendingAcks.scala`, `SessionLoop.scala`, `SessionSendSpec.scala` | `./mill core.test.testOnly '*SessionSendSpec'` | M3-02 | A |
| M3-04 | `pushall` throttle, quiet-link `StartPushing`, reconnect and resync on `flaky-wifi`, inbox overflow | `SessionLoop.scala`, `SessionResilienceSpec.scala` | `./mill core.test.testOnly '*SessionResilienceSpec'` | M3-03, M2-07 | A |
| M3-05 | `Limits` and `Limits.merge` (config can only lower) with a property test | `core/src/io/worxbend/bambu/core/session/Limits.scala`, spec | `./mill core.test.testOnly '*LimitsSpec'` | M1-02 | B |
| M3-06 | `DefaultCommandGuard`: Developer Mode, freshness, readiness; `golden/guard-matrix.tsv` for every command × state × auth | `core/src/io/worxbend/bambu/core/session/DefaultCommandGuard.scala`, `core/test/resources/fixtures/golden/guard-matrix.tsv`, `GuardMatrixSpec.scala` | `./mill core.test.testOnly '*GuardMatrixSpec'` | M1-15, M3-05 | B |
| M3-07 | Guard: tiers to `ConfirmRequest`/`ConfirmStyle`, overrides (`force`, `allowWhilePrinting`, `unsafeGcode`); named cases (pause allowed with no terminal; no motion in `PAUSE` even with `force`) | `DefaultCommandGuard.scala`, `GuardNamedCasesSpec.scala` | `./mill core.test.testOnly '*GuardNamedCasesSpec'` | M3-06 | B |
| M3-08 | Guard: `NotHomed`, `JogGate` (one in flight, travel budget), `GcodeClassifier`, `RawJson` recognition | `core/src/io/worxbend/bambu/core/session/JogGate.scala`, `core/src/io/worxbend/bambu/core/command/GcodeClassifier.scala`, specs | `./mill core.test.testOnly '*JogGateSpec' && ./mill core.test.testOnly '*GcodeClassifierSpec'` | M3-07 | B |
| M3-09 | CLI DSL, converters, `GlobalOpts` (plain inherited options, `validate`, deepest-match reads), `--demo[=SCENARIO]`; parse tests with every global before and after the subcommand | `cli/src/io/worxbend/bambu/cli/dsl/{CommandDsl,Converters}.scala`, `cli/src/io/worxbend/bambu/cli/GlobalOpts.scala`, `cli/test/src/io/worxbend/bambu/cli/GlobalOptsSpec.scala` | `./mill cli.test.testOnly '*GlobalOptsSpec'` | M0-05 | C |
| M3-10 | `AppContext`, `Wiring` with `SimConnector` for `--demo`, error rendering, exit-code mapping | `cli/src/io/worxbend/bambu/cli/{AppContext,Output,Errors}.scala`, `app/src/io/worxbend/bambu/app/Wiring.scala`, `app/test/src/io/worxbend/bambu/app/DemoWiringSpec.scala` | `./mill app.test.testOnly '*DemoWiringSpec'` | M3-09, M3-02 | C |
| M3-11 | `uikit`: theme, formatting, `StatusView` with snapshot goldens at three widths | `uikit/src/io/worxbend/bambu/uikit/{BambuTheme,Fmt}.scala`, `uikit/src/io/worxbend/bambu/uikit/views/StatusView.scala`, goldens | `./mill uikit.test` | M1-12 | D |
| M3-12 | `status` (human and JSON, `--field`), JSON schema file | `cli/src/io/worxbend/bambu/cli/commands/StatusCmd.scala`, `cli/src/io/worxbend/bambu/cli/render/JsonModel.scala`, `cli/test/resources/schema/status.schema.json`, spec | `./mill cli.test.testOnly '*StatusCmdSpec' && ./mill app.run status --demo=idle -o json \| python3 -m json.tool > /dev/null` | M3-10, M3-11 | C |
| M3-13 | `status --watch` (inline viewport when stdout is a terminal, NDJSON otherwise) | `StatusCmd.scala`, `StatusWatchSpec.scala` | `./mill cli.test.testOnly '*StatusWatchSpec'` | M3-12 | C |
| M3-14 | `cli.Tty` and `Confirm` for the three styles; stream-contract test under a pty | `cli/src/io/worxbend/bambu/cli/{Tty,Confirm}.scala`, `scripts/pty-contract.py`, spec | `./mill cli.test.testOnly '*ConfirmSpec' && python3 scripts/pty-contract.py` | M3-10 | E |
| M3-15 | `pause`, `resume`, `stop` with `AckOpts`, `--dry-run`, the unconfirmed rule (exit 4 / exit 0) | `cli/src/io/worxbend/bambu/cli/commands/{PauseCmd,ResumeCmd,StopCmd,AckOpts}.scala`, spec | `./mill cli.test.testOnly '*JobControlSpec'` | M3-14, M3-07, M3-03 | C |
| M3-16 | `speed`, `light` | `cli/src/io/worxbend/bambu/cli/commands/{SpeedCmd,LightCmd}.scala`, spec | `./mill cli.test.testOnly '*SpeedLightSpec'` | M3-15 | C |
| M3-17 | `temp show/set/off` | `cli/src/io/worxbend/bambu/cli/commands/TempCmd.scala`, `uikit/src/io/worxbend/bambu/uikit/views/TempCard.scala`, spec | `./mill cli.test.testOnly '*TempCmdSpec'` | M3-15 | C |
| M3-18 | `__tiers`, `help safety`, `help exit-codes`; CLI safety matrix generated from the catalog | `cli/src/io/worxbend/bambu/cli/commands/hidden/TiersCmd.scala`, `cli/src/io/worxbend/bambu/cli/commands/HelpTopics.scala`, `cli/test/src/io/worxbend/bambu/cli/SafetyMatrixSpec.scala` | `./mill cli.test.testOnly '*SafetyMatrixSpec'` | M3-17, M3-08 | C |
| M3-19 | Smoke lines for the demo commands (exit codes under `timeout`) | `scripts/smoke-cli.sh` | `./mill desktop.writeAssembly && scripts/smoke-cli.sh --jar dist/bambu.jar` | M3-18 | C |

---

## M4 — TUI slice on the simulator

Outcome: `./mill app.run tui --demo` shows the dashboard following a simulated print; pause, stop, light and speed go
through the same guard as the CLI.

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M4-01 | Final seams: `TuiDeps` (12 fields), `CommandRunner`, `Ticker`, `UiStateStore`, real field lists for `UiPrefs`, `UiSettings`, `LaunchOptions`; `ManualTicker` test double | `uikit/src/io/worxbend/bambu/uikit/Seams.scala`, `uikit/test/src/io/worxbend/bambu/uikit/ManualTicker.scala`; update 10-arch §3.1 if a field changed | `./mill uikit.compile && scripts/check-docs.sh` | M0-06 | A |
| M4-02 | `RenderBridge` and its flood test | `tui/src/io/worxbend/bambu/tui/{RenderBridge,RenderQueue}.scala`, `RenderBridgeSpec.scala` | `./mill tui.test.testOnly '*RenderBridgeSpec'` | M4-01, M1-16 | A |
| M4-03 | `UiState`, `Msg`, `Update` skeleton, `Effects.offload` | `tui/src/io/worxbend/bambu/tui/state/{UiState,Msg,Update,Effects,Derive}.scala`, `UpdateSpec.scala` | `./mill tui.test.testOnly '*UpdateSpec'` | M4-02, M3-02 | A |
| M4-04 | Theme `molten`, glyph tiers (Unicode, ASCII), contrast and glyph-width tests | `uikit/src/io/worxbend/bambu/uikit/{BambuTheme,Glyphs}.scala` (shared with print mode since M3), `tui/test/src/io/worxbend/bambu/tui/theme/ThemeSpec.scala` | `./mill tui.test.testOnly '*ThemeSpec'` | M0-06 | B |
| M4-05 | Shell (top bar, key bar) and text-only Dashboard; golden frames at 120x36 and 80x24 on `benchy` | `tui/src/io/worxbend/bambu/tui/chrome/{Shell,TopBar,KeyBar}.scala`, `tui/src/io/worxbend/bambu/tui/screens/DashboardScreen.scala`, `tui/test/resources/golden/dashboard-*.txt` | `./mill tui.test.testOnly '*DashboardGoldenSpec'` | M4-03, M4-04 | A |
| M4-06 | Keymap: reserved global set and `KeymapSpec` (every screen × overlay builds; no screen key in the reserved set) | `tui/src/io/worxbend/bambu/tui/keys/Keymap.scala`, `KeymapSpec.scala` | `./mill tui.test.testOnly '*KeymapSpec'` | M4-05 | A |
| M4-07 | Intent → guard → confirm modals (three styles) → `send` on `deps.io`; `p`, `X`, `L`, `v`, `ctrl+r`; flow tests (one `p` sends one `Pause`; `sto` + enter sends nothing) | `tui/src/io/worxbend/bambu/tui/chrome/Confirm.scala`, `Update.scala`, `FlowSpec.scala` | `./mill tui.test.testOnly '*FlowSpec'` | M4-06, M3-07 | A |
| M4-08 | Alert strip, monitor-only banner, connecting and connection-lost states (`monitor-only`, `flaky-wifi`) | `tui/src/io/worxbend/bambu/tui/chrome/AlertStrip.scala`, `tui/src/io/worxbend/bambu/tui/screens/modals/ConnectionLost.scala`, goldens | `./mill tui.test.testOnly '*ConnectionStatesSpec'` | M4-07 | A |
| M4-09 | Help overlay, toasts, command log with `CliEcho`; contract test that every echoed line parses | `tui/src/io/worxbend/bambu/tui/chrome/Help.scala`, `tui/src/io/worxbend/bambu/tui/state/CliEcho.scala`, `app/test/src/io/worxbend/bambu/app/CliEchoContractSpec.scala` | `./mill app.test.testOnly '*CliEchoContractSpec'` | M4-07 | C |
| M4-10 | `tui` command wiring (`--screen`, `--motion`, `--no-splash`), PTY smoke | `cli/src/io/worxbend/bambu/cli/commands/TuiCmd.scala`, `app/src/io/worxbend/bambu/app/Wiring.scala`, `scripts/smoke-pty.py`, `scripts/requirements.txt` | `./mill desktop.writeAssembly && python3 scripts/smoke-pty.py --jar dist/bambu.jar` | M4-08 | A |

---

## M5 — Configuration and profiles

Can run beside M2-M4 (start after M1-02). Outcome: profiles, settings, credentials and logs exactly as 10-arch §14.

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M5-01 | `AppPaths` (XDG) and `AtomicFile`; test trait that points `XDG_*` at a temp dir | `config/src/io/worxbend/bambu/config/{AppPaths,AtomicFile,EnvNames}.scala`, specs | `./mill config.test.testOnly '*AppPathsSpec'` | M1-02 | A |
| M5-02 | `reference.conf`, `ConfigLoader`, `Settings`; `config.example.conf` parses and validates | `config/resources/io/worxbend/bambu/config/reference.conf`, `config/src/io/worxbend/bambu/config/{ConfigLoader,Settings}.scala`, `config.example.conf`, spec | `./mill config.test.testOnly '*SettingsSpec'` | M5-01 | A |
| M5-03 | Profiles: read `profiles.d/*.conf` and `profiles { }`, validation (IPv4 or hostname, serial), `ProfileWriter` | `config/src/io/worxbend/bambu/config/{Profiles,ProfileWriter}.scala`, spec | `./mill config.test.testOnly '*ProfilesSpec'` | M5-02 | A |
| M5-04 | `StateStore` (`state.json`: current profile, pins, learned quirks, `ui`) with the `ui` map behind `uikit.UiStateStore` (`config` cannot see `uikit`; `app` adapts it in M9-08) | `config/src/io/worxbend/bambu/config/StateStore.scala`, spec | `./mill config.test.testOnly '*StateStoreSpec'` | M5-01 | B |
| M5-05 | `Credentials` resolver and `SecretTool`; table test over the six steps with a fake `secret-tool` on `PATH`; permission refusal | `config/src/io/worxbend/bambu/config/{Credentials,SecretTool}.scala`, `config/test/resources/bin/secret-tool`, spec | `./mill config.test.testOnly '*CredentialsSpec'` | M5-03 | A |
| M5-06 | Profile selection: table test over the eight steps of 10-arch §14.2 | `Profiles.scala`, `ProfileSelectionSpec.scala` | `./mill config.test.testOnly '*ProfileSelectionSpec'` | M5-04, M5-03 | A |
| M5-07 | picocli default-value provider (env and config defaults; the never-from-config list) | `cli/src/io/worxbend/bambu/cli/Defaults.scala`, spec | `./mill cli.test.testOnly '*DefaultsSpec'` | M5-02, M3-09 | C |
| M5-08 | `config path/view/validate` | `cli/src/io/worxbend/bambu/cli/commands/ConfigCmd.scala`, spec | `./mill cli.test.testOnly '*ConfigCmdSpec'` | M5-07 | C |
| M5-09 | `profile add/list/use/show/remove/set-code` (no network yet: `--no-verify`) | `cli/src/io/worxbend/bambu/cli/commands/ProfileCmd.scala`, spec | `./mill cli.test.testOnly '*ProfileCmdSpec'` | M5-06, M5-05, M3-14 | C |
| M5-10 | Logging: `Log`, ring, file sink, redaction; test that the fixture access code never appears with `--debug` | `core/src/io/worxbend/bambu/core/log/{Log,LogSink,RingSink}.scala`, `app/test/src/io/worxbend/bambu/app/RedactionSpec.scala` | `./mill app.test.testOnly '*RedactionSpec'` | M1-13, M3-10 | D |
| M5-11 | `completion bash/zsh` (static) with goldens | `cli/src/io/worxbend/bambu/cli/commands/CompletionCmd.scala`, goldens | `./mill cli.test.testOnly '*CompletionSpec'` | M3-18 | E |

---

## M6 — Real printer, read-only (gate G1)

Outcome: the real network adapters, proven first against loopback servers, then against the owner's printer in a
session that sends only `get_version` and `pushall`.

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M6-01 | TLS trust: bundled CA file with provenance, `PrinterTrustManager` (CA + CN, pin, trust-on-first-use), `TlsContexts`, `CertInfo` | `protocol/resources/io/worxbend/bambu/protocol/tls/{bbl-ca.pem,SOURCE.txt}`, `protocol/src/io/worxbend/bambu/protocol/tls/*.scala`, test certificates, spec | `./mill protocol.test.testOnly '*TrustManagerSpec'` | M0-08 | A |
| M6-02 | `SimBroker` complete (TLS, auth, QoS 0/1, records SNI and protocol) | `sim/src/io/worxbend/bambu/sim/net/{MqttCodec,SimBroker}.scala`, spec | `./mill sim.test.testOnly '*SimBrokerSpec'` | M0-08, M2-06 | B |
| M6-03 | `PahoMqtt` adapter complete; loopback tests (bad code → `AuthRejected`, drop → `onConnectionLost`, SNI as `quirks.sni` promises) | `protocol/src/io/worxbend/bambu/protocol/mqtt/{PahoMqtt,JulBridge}.scala`, spec | `./mill protocol.test.testOnly '*PahoMqttSpec'` | M6-01, M6-02 | A |
| M6-04 | `LanConnector` (MQTT now; files and camera return `Unsupported` until M8 / M11) and real wiring | `protocol/src/io/worxbend/bambu/protocol/LanConnector.scala`, `app/src/io/worxbend/bambu/app/Wiring.scala`, spec | `./mill protocol.test.testOnly '*LanConnectorSpec'` | M6-03, M5-06 | A |
| M6-05 | `SimServer` and `bambu sim serve`; loopback lines in the smoke script | `sim/src/io/worxbend/bambu/sim/net/SimServer.scala`, `cli/src/io/worxbend/bambu/cli/commands/SimCmd.scala`, `scripts/smoke-cli.sh` | `./mill desktop.writeAssembly && scripts/smoke-cli.sh --jar dist/bambu.jar --loopback` | M6-04 | A |
| M6-06 | `profile trust`, verification in `profile add`, `setup` wizard (manual host entry, Developer Mode explanation, storage choice) | `cli/src/io/worxbend/bambu/cli/commands/{ProfileCmd,SetupCmd}.scala`, spec against `SimServer` | `./mill cli.test.testOnly '*SetupSpec'` | M6-05, M5-09 | C |
| M6-07 | `doctor` and the capability matrix | `cli/src/io/worxbend/bambu/cli/commands/DoctorCmd.scala`, `uikit/src/io/worxbend/bambu/uikit/views/DoctorView.scala`, spec | `./mill cli.test.testOnly '*DoctorSpec'` | M6-05 | D |
| M6-08 | `mqtt dump` (`--save`, `--record`, redaction on by default) and `mqtt pushall` | `cli/src/io/worxbend/bambu/cli/commands/{MqttCmd,MqttDumpCmd,MqttPushAllCmd}.scala`, spec | `./mill cli.test.testOnly '*MqttDumpSpec'` | M6-05, M2-08 | E |
| M6-09 | Live suite skeleton: `LiveSpec` base and the read-only tests (cancelled unless `BAMBU_LIVE=1`) | `protocol/test/src/io/worxbend/bambu/protocol/live/*LiveSpec.scala` | `./mill protocol.test.testOnly '*LiveSpec'` (reports the tests as cancelled) | M6-04 | F |
| M6-10 | Native smoke against `sim serve` | `.github/workflows/checks.yml`, `scripts/smoke-cli.sh --bin` | the `native-smoke` job is green (command as M0-12) | M6-05, M0-12 | A |
| M6-11 | Stretch: `discover` (`SsdpParser`, `SsdpListener`, `SimSsdp`) and step 1 of `setup` | `protocol/src/io/worxbend/bambu/protocol/discovery/*.scala`, `sim/src/io/worxbend/bambu/sim/net/SimSsdp.scala`, `cli/src/io/worxbend/bambu/cli/commands/DiscoverCmd.scala` | `./mill protocol.test.testOnly '*SsdpSpec'` | M6-04 | G |
| **G1** | **OWNER: first contact, read-only** (checklist below) | `docs/hardware-log.md` | every box of G1 ticked and committed | M6-01..M6-10 | — |
| M6-12 | Fold G1 findings in: real fixtures (`reports/a1mini-*.json`, `streams/a1mini-*.jsonl`, redacted), goldens, quirk defaults (SNI, auth flags), supported-firmware line | `core/test/resources/fixtures/**`, `config/resources/io/worxbend/bambu/config/reference.conf`, `docs/hardware-log.md`, `docs/OPEN-QUESTIONS.md` (answers) | `./mill __.test && scripts/check-boundaries.sh` | G1 | A |

---

## M7 — Control on hardware (gate G2)

The commands exist since M3; this milestone proves them on the printer in a fixed, increasingly risky order.

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M7-01 | Live write tests behind `BAMBU_LIVE_WRITE=1` (light off/on/restore, `Cooldown` when idle; refuse unless idle) | `protocol/test/src/io/worxbend/bambu/protocol/live/WriteLiveSpec.scala` | `./mill protocol.test.testOnly '*WriteLiveSpec'` (cancelled without the variable) | M6-12 | A |
| M7-02 | Developer Mode experience verified against G1 facts: error block, `doctor` text, TUI banner | `cli/src/io/worxbend/bambu/cli/Errors.scala`, `tui/src/io/worxbend/bambu/tui/chrome/AlertStrip.scala`, goldens | `./mill cli.test.testOnly '*DeveloperModeSpec' && ./mill tui.test.testOnly '*ConnectionStatesSpec'` | M6-12 | B |
| **G2** | **OWNER: control** (checklist below) | `docs/hardware-log.md` | every box of G2 ticked and committed | M7-01, M7-02 | — |
| M7-03 | Fold G2 findings in: temperature path (learned quirk), ack modes and time-outs per command, QoS; update catalog, `commands.tsv`, goldens, simulator behaviour | `core/src/io/worxbend/bambu/core/command/CommandCatalog.scala`, `docs/design/commands.tsv`, `sim/src/io/worxbend/bambu/sim/SimPrinter.scala`, `docs/hardware-log.md` | `./mill __.test && scripts/check-docs.sh` | G2 | A |

---

## M8 — Files and print (gate G3)

Software tasks M8-01..M8-08 need no printer and can start after M3, beside M6.

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M8-01 | `ListParser` (Unix listing, year-less timestamps) with fixtures | `protocol/src/io/worxbend/bambu/protocol/ftps/ListParser.scala`, spec | `./mill protocol.test.testOnly '*ListParserSpec'` | M1-02 | A |
| M8-02 | `SimFtps` complete (implicit TLS, `requireSessionReuse`, spurious 426) | `sim/src/io/worxbend/bambu/sim/net/SimFtps.scala`, spec | `./mill sim.test.testOnly '*SimFtpsSpec'` | M0-09, M2-06 | B |
| M8-03 | `FtpsFileStore`; loopback tests, including "fails without `installReuse()`" | `protocol/src/io/worxbend/bambu/protocol/ftps/{PrinterFtpsClient,FtpsFileStore}.scala`, spec | `./mill protocol.test.testOnly '*FtpsFileStoreSpec'` | M8-01, M8-02, M6-01 | A |
| M8-04 | `FileGuard`; `files ls` and `files download` | `core/src/io/worxbend/bambu/core/session/FileGuard.scala`, `cli/src/io/worxbend/bambu/cli/commands/FilesCmd.scala`, `uikit/src/io/worxbend/bambu/uikit/views/FilesTable.scala`, spec | `./mill cli.test.testOnly '*FilesReadSpec'` | M3-18, M2-06 | C |
| M8-05 | `files upload` and `files rm` (progress on stderr, partial failure exit 12, not-in-use rule) | `FilesCmd.scala`, `FilesWriteSpec.scala` | `./mill cli.test.testOnly '*FilesWriteSpec'` | M8-04 | C |
| M8-06 | 3MF reader (plate enumeration, `slice_info`, hardening against XXE and zip bombs) and `inspect` | `core/src/io/worxbend/bambu/core/threemf/*.scala`, `cli/src/io/worxbend/bambu/cli/commands/InspectCmd.scala`, test helper that builds tiny 3MFs, spec | `./mill core.test.testOnly '*ThreeMfSpec' && ./mill cli.test.testOnly '*InspectSpec'` | M1-02 | D |
| M8-07 | `print`: preflight, filament mapping, upload, `project_file`, observe; `--dry-run`; checklist confirmation | `cli/src/io/worxbend/bambu/cli/commands/PrintCmd.scala`, spec on `benchy`/`idle` | `./mill cli.test.testOnly '*PrintCmdSpec'` | M8-05, M8-06 | C |
| M8-08 | `doctor --ftp [--write-test]`; `LanConnector.files`; live read-only FTPS test | `DoctorCmd.scala`, `LanConnector.scala`, `protocol/test/src/io/worxbend/bambu/protocol/live/FtpsLiveSpec.scala` | `./mill cli.test.testOnly '*DoctorSpec' && scripts/smoke-cli.sh --jar dist/bambu.jar --loopback` | M8-03, M6-07 | A |
| **G3** | **OWNER: files and one supervised print** (checklist below) | `docs/hardware-log.md` | every box of G3 ticked and committed | M8-07, M8-08, G2 | — |
| M8-09 | Fold G3 findings in: `project-url` quirk, session-reuse enforcement, Developer Mode needs of FTPS, SD layout | `config/resources/io/worxbend/bambu/config/reference.conf`, `docs/design/commands.tsv`, fixtures, `docs/hardware-log.md` | `./mill __.test && scripts/check-docs.sh` | G3 | A |

---

## M9 — TUI v0.1 screens

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M9-01 | Job screen (stage track, layers, speed selector, options read-only) | `tui/src/io/worxbend/bambu/tui/screens/JobScreen.scala`, `tui/src/io/worxbend/bambu/tui/widgets/{StageTrack,SpeedDial}.scala`, goldens | `./mill tui.test.testOnly '*JobScreenSpec'` | M4-09 | A |
| M9-02 | Temps screen (`TimeChart`, gauges, entry, presets `P`, cool down `c`) | `tui/src/io/worxbend/bambu/tui/screens/TempsScreen.scala`, `tui/src/io/worxbend/bambu/tui/widgets/{TempGauge,TempSpark,TimeChart}.scala`, `tui/src/io/worxbend/bambu/tui/state/TempHistory.scala`, goldens | `./mill tui.test.testOnly '*TempsScreenSpec'` | M4-09 | B |
| M9-03 | Files screen (table, transfers, delete) | `tui/src/io/worxbend/bambu/tui/screens/FilesScreen.scala`, `tui/src/io/worxbend/bambu/tui/widgets/RemoteFileTable.scala`, goldens | `./mill tui.test.testOnly '*FilesScreenSpec'` | M4-09, M8-05 | C |
| M9-04 | Preflight sheet and print start from the TUI (checklist style) | `tui/src/io/worxbend/bambu/tui/screens/modals/Preflight.scala`, `FlowSpec.scala` | `./mill tui.test.testOnly '*PreflightFlowSpec'` | M9-03, M8-07 | C |
| M9-05 | Log screen (events and tool log in one list, filter, export) | `tui/src/io/worxbend/bambu/tui/screens/LogScreen.scala`, goldens | `./mill tui.test.testOnly '*LogScreenSpec'` | M4-09, M5-10 | D |
| M9-06 | `Motion` gate (`full`, `off`) and the six v0.1 animations; widget tests through `…At(elapsed)` | `tui/src/io/worxbend/bambu/tui/motion/Motion.scala`, `tui/src/io/worxbend/bambu/tui/widgets/{HeroBar,BigDigits}.scala`, specs | `./mill tui.test.testOnly '*MotionSpec'` | M4-09 | E |
| M9-07 | `Compact` layout for all five screens; resize sweep never throws or overflows | `tui/src/io/worxbend/bambu/tui/state/Derive.scala`, screens, `ResizeSweepSpec.scala` | `./mill tui.test.testOnly '*ResizeSweepSpec'` | M9-01, M9-02, M9-03, M9-05 | A |
| M9-08 | Preferences persisted through `UiStateStore` (motion level, last screen) | `tui/src/io/worxbend/bambu/tui/state/UiState.scala`, `app/src/io/worxbend/bambu/app/Wiring.scala`, spec | `./mill app.test.testOnly '*UiPrefsSpec'` | M5-04, M9-06 | E |
| M9-09 | **OWNER** re-check of G2/G3 actions from the TUI (pause, resume, stop, temperature, upload, print) | `docs/hardware-log.md` | boxes ticked and committed | M9-04, G3 | — |

---

## M10 — Release v0.1.0

| ID | Title | Files | Acceptance | Depends | Lane |
|---|---|---|---|---|---|
| M10-01 | `SnapshotMain`: every screen from deterministic scenarios to `docs/assets/*.svg` and `.txt`; drift check | `tui/test/src/io/worxbend/bambu/tui/SnapshotMain.scala`, `scripts/{capture-snapshots,check-snapshots}.sh`, `docs/assets/` | `scripts/check-snapshots.sh` | M9-07 | A |
| M10-02 | Packaging: tarballs, jar launcher, installer, completions | `scripts/{package.sh,install.sh,test-install.sh,bambu}` (`--jvm` packs only the JVM tarball) | `scripts/package.sh --jvm && tar -tzf dist/*_jvm.tar.gz \| grep -q bambu.jar` | M5-11 | B |
| M10-03 | Release workflow (native amd64 and arm64, JVM tarball, glibc ceiling check, tag equals `Versions.project`) | `.github/workflows/release.yml` | `actionlint .github/workflows/release.yml` | M10-02 | B |
| M10-04 | Nightly `slow` suite (frame-budget soak) | `.github/workflows/nightly.yml`, `tui/test/src/io/worxbend/bambu/tui/FrameBudgetSpec.scala` | `./mill tui.test.testOnly '*FrameBudgetSpec'` | M9-06 | C |
| M10-05 | README: install, quick start, Developer Mode guide with its consequences, supported-firmware line from G1, screenshots from M10-01, simulator results reported separately from hardware results | `README.md`, `docs/assets/` | `scripts/check-docs.sh && scripts/check-snapshots.sh` | M10-01, M8-09 | A |
| M10-06 | Changelog and tag | `CHANGELOG.md`, `build.mill` (`Versions.project = "0.1.0"`) | `git tag v0.1.0 && git push origin v0.1.0 && gh release view v0.1.0` | M10-03, M10-05, M10-07, M9-09 | A |
| M10-07 | Licences of what the tarballs contain (Scala, Glyphora, JLine, picocli, ujson, Paho, Commons Net and IO, Typesafe Config, the JDK in the native image) in each of them; the assembly drops those of the jars | `scripts/{package.sh,check-licences.py,test-install.sh}`, `THIRD-PARTY-LICENSES/` | `scripts/package.sh --jvm && tar -tzf dist/*_jvm.tar.gz \| grep -q THIRD-PARTY` | M10-02 | B |

---

## Hardware gates (owner-run checklists)

Rules for every gate:

1. Only the owner runs these, at the printer, able to reach the power switch. No agent, no CI job, no script loop.
2. Every software task listed as the gate's dependency is green, and the same commands were first run against
   `bambu sim serve` (loopback) with the artifact that will be used on the printer. Commands with a profile use the
   one that it prints. `setup` and `profile add` know only the ports of a real printer: for those let a forwarder listen
   on 127.0.0.1:8883 (`socat TCP-LISTEN:8883,bind=127.0.0.1,fork,reuseaddr TCP:127.0.0.1:<mqtt port>`), give 127.0.0.1
   as the address and say yes to the certificate. Use an empty `XDG_CONFIG_HOME` and `XDG_STATE_HOME` for all of it.
3. Work down the list in order. Stop at the first surprise, write it into `docs/hardware-log.md`, and do not continue
   past it until the surprise is understood.
4. `docs/hardware-log.md` holds findings with placeholders only (`<PRINTER_IP>`, `<SERIAL>`); raw captures stay
   redacted (`mqtt dump` redacts by default; never pass `--no-redact` for anything that will be committed).
5. Ticking the boxes and committing the log is the gate. The follow-up task (M6-12, M7-03, M8-09) turns findings into
   fixtures, defaults and documentation.

### G1 — first contact, read-only

Sends only `info.get_version` and `pushing.pushall`. Printer idle, nothing on the bed required. Walked through against
`bambu sim serve` with the jar and the native binary, except for what needs Bambu Studio or port 990.

- [ ] Facts H1, H5 and H7 of `docs/OPEN-QUESTIONS.md` read from the printer's own screen and noted (no tool needed).
- [ ] `openssl s_client -connect <PRINTER_IP>:8883 -tls1_2 -showcerts </dev/null` saved (H8): chain and CN. TLS 1.2 is
      what the tool speaks; some firmware of other models is said to hang on 1.3.
- [ ] `bambu setup`: profile saved and in use, pin stored, capability matrix shown. (Or
      `bambu profile add mini --host <PRINTER_IP> --serial <SERIAL> --access-code --store file --use`, which shows no
      matrix; `doctor` does.) If either asks whether to trust the certificate, compare its `sha256` with that of the first
      certificate that `openssl` has saved (`openssl x509 -noout -fingerprint -sha256`), and note it for H8.
- [ ] `bambu doctor --verbose`: every check `✔`, or a `⚠` that is understood; with Developer Mode off that check is a `✘`
      and the exit code 9. Note `sni` (H2), `signedBy` or `whyUnsigned` (H8), `control`, `fun` and `flag3` (H3).
- [ ] `bambu status` and `bambu status -o json`: values match the printer's screen.
- [ ] `bambu mqtt dump --record g1-idle.jsonl --duration 2m`: capture an idle stream (H11: `msg` field, cadence).
- [ ] H6 (announcement ports and interval) stays open: M6-11 is not in, so there is no `bambu discover` yet.
- [ ] `bambu tui` for ten minutes: no flicker to zero, no stale banner while the printer is reachable; `q` restores
      the terminal.
- [ ] Start a print **from Bambu Studio or the printer screen** (not from this tool) and record
      `bambu mqtt dump --record g1-print.jsonl --redact-names --duration 10m` while watching `bambu status --watch` in a
      second terminal (H12: is a second connection accepted?). Without `--redact-names` the job name stays in the file.
- [ ] `BAMBU_LIVE=1 BAMBU_LIVE_HOST=<PRINTER_IP> BAMBU_LIVE_SERIAL=<SERIAL> BAMBU_LIVE_ACCESS_CODE_FILE=<file> ./mill protocol.test.testOnly '*LiveSpec'`
      (the file with mode 0600; add `BAMBU_LIVE_TLS_PIN=sha256:<hex>`, the `key` of `doctor --verbose`, if the certificate
      had to be trusted by hand). `FtpsLiveSpec` also logs in for files, lists `/` and reads one file.
- [ ] Repeat `bambu doctor` and `bambu status` with the native binary (H14); `./mill show native.nativeImage` builds it and
      prints where it is.
- [ ] If Developer Mode is off: note exactly what `doctor` reports (H3, H4) **before** changing anything on the printer.

### G2 — control

Needs `ControlAuth.Open` (Developer Mode on, see OPEN-QUESTIONS D7 for the consequences). Order matters.

- [ ] `bambu light off`, `bambu light on` (works without Developer Mode; proves the request path).
- [ ] Idle printer: `bambu temp set --bed 40`, watch the target on the printer screen, then `bambu temp off` (W1: which
      temperature path worked; `-v` prints it).
- [ ] Idle printer: `bambu temp set --nozzle 60`, then `bambu temp off`.
- [ ] Start a small sacrificial print from Bambu Studio. Then: `bambu speed silent`, `bambu speed standard`.
- [ ] `bambu pause` (expect `PAUSE` within the time-out; note the delay), `bambu resume` (W2).
- [ ] `bambu pause --no-input < /dev/null` from a non-interactive shell: exits 0 without asking.
- [ ] `bambu stop` (type `stop`): job ends; note the resulting `gcode_state` and `print_error`.
- [ ] `BAMBU_LIVE=1 BAMBU_LIVE_WRITE=1 … ./mill protocol.test.testOnly '*WriteLiveSpec'` with the printer idle.
- [ ] Turn Developer Mode off again (if the owner wants to test it): `bambu pause` must fail with exit 9 and the
      Developer Mode text, without the printer doing anything.

### G3 — files and one supervised print

- [ ] `bambu files ls /`, `bambu files ls -l /cache` (H13: directory layout).
- [ ] `bambu files download <a small existing file> --to /tmp`: size check passes.
- [ ] `bambu doctor --ftp --write-test`: the 1-byte file is stored, verified and deleted (W4, and the session-reuse
      answer: `BAMBU_LIVE_FTPS_NO_REUSE=1 … ./mill protocol.test.testOnly '*FtpsLiveSpec'`).
- [ ] `bambu files upload <small sliced .gcode.3mf>`, then `bambu files rm` of the same file.
- [ ] `bambu inspect <file.gcode.3mf>` matches what Bambu Studio shows for the plate.
- [ ] Bed clear, owner watching: `bambu print <small file> --dry-run` (read the payload), then without `--dry-run`.
      Note which `url` form started the job (`-v`), and whether bed levelling ran (W3).
- [ ] Let it finish or `bambu stop` it. Note the final state.

### G4 — camera (backlog M11)

- [ ] `bambu camera snapshot /tmp/a1.jpg`, then `file /tmp/a1.jpg` (H10: resolution, baseline or progressive).
- [ ] `bambu camera show --follow` for five minutes in the JVM build; note the frame interval and CPU.
- [ ] Open Bambu Studio's camera view at the same time: which viewer loses?
- [ ] Repeat the snapshot with Developer Mode off (H4).

### G5 — motion (backlog M12)

Bed clear, nothing printed, hand on the power switch. Every item is one command, then look.

- [ ] `bambu status --field device.homed` right after power-on, then `bambu home`, then again (H9).
- [ ] `bambu jog x+1`, `bambu jog x-1`, `bambu jog y+1`, `bambu jog y-1`, `bambu jog z+1`, `bambu jog z-1`: note the
      physical direction of each (W6: sign convention on a bed-slinger).
- [ ] `bambu jog z+1` immediately after a power cycle (before homing): must be refused with `not_homed`.
- [ ] Nozzle at 220 °C with filament loaded: `bambu extrude 5`.

### G6 — filament (backlog M13)

- [ ] With the AMS Lite attached (if H7 says there is one): `bambu filament list` matches the spools.
- [ ] `bambu filament unload`, then `bambu filament load 1`; watch every step on the printer.
- [ ] External spool load only after reading the payload with `--dry-run` (W5: the `target` value is unverified).

---

## Backlog (M11 and later)

Not scheduled. Each group names the gate or question that must be answered first. Tasks are written out when a group
is picked up, in the same table form, appended to this file.

| Group | Contents (design references) | Gated by |
|---|---|---|
| M11 Camera | `Jpeg6000Source`, `SimCamera`, `camera snapshot/show/record/status`, TUI Camera screen and dashboard thumbnail (20-cli §8.8, 30-tui §3.6) | G4; OPEN-QUESTIONS D4 (JVM-only preview or a pure JPEG decoder) |
| M12 Motion and calibration | `home`, `jog`, `extrude`, `retract`, `calibrate`, TUI Control screen (the guard, `JogGate` and the matrix already exist since M3) | G5 |
| M13 Filament | `filament list/load/unload/set/rfid/retry/continue/abort/profiles`, `nozzle`, TUI Filament screen, `--while-paused` | G6; H7 |
| M14 Observability | `wait`, `events` and hooks, `hms list/explain`, `info`, job history, snapshot cache and `status --cached`, `status -o line/waybar/template`, TUI Events screen | G1 captures |
| M15 Power tools | `gcode`, `mqtt sub/pub/version`, TUI MQTT inspector, `config get/set/unset/edit`, fish and dynamic completion, `options`, `skip` | G2; per-command hardware checks |
| M16 Look and delight | themes `frost` and `phosphor`, user theme files, the remaining 23 animations, `reduced` as the default over SSH, command line `:`, Settings and Picker screens, `Standard` and `Tiny` layouts, frame HUD | OPEN-QUESTIONS D9, D10 (reference terminal, default look) |
| M17 Files extras | `files tree/du/mv/mkdir/inspect`, `timelapse *`, `logs *`, `discover` with follow-IP (if M6-11 slipped) | G3 findings |
| Commands that need a new core case first | `hms dismiss`, TUI "clear error", `filament settings` (`00-contracts.md` §6) | wire command verified on hardware |

Optional upstream work in Glyphora (the owner's library; none of it blocks this project): publish 0.21.x and re-run
the API sweep (OPEN-QUESTIONS D1); a render-thread mailbox (`Signal.fedBy`); a manual ambient ticker for tests;
per-screen key scopes; prompts on `/dev/tty`; a pure-Scala baseline JPEG decoder; `lineGauge` factory, time-series
chart helper, dashed borders, sixel (30-tui §7).

## Definition of done for any task

1. The acceptance command exits 0.
2. `./mill mill.scalalib.scalafmt/checkFormatAll`, `./mill __.fix --check`, `./mill __.compile`, `./mill __.test`,
   `scripts/check-boundaries.sh` and `scripts/check-docs.sh` are green.
3. New behaviour has a test that would fail without it; anything a human reads has a golden.
4. If the task changed a type in 10-arch §5, a tier, a key or a command name, the owning document and
   `commands.tsv` were changed in the same commit.
5. No real serial, IP or access code anywhere in the diff.
6. One commit, pushed to `main`.
