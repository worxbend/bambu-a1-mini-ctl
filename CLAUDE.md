# bambu-a1-mini-ctl — agent guide

Local-network (no cloud) control for a Bambu Lab A1 mini: a rich picocli CLI and an animated Glyphora TUI in one
binary, `bambu`. Status: M0 to M6, M8, M9, M10-01..04 and M10-07 are done in software, without M6-11 (`discover`); no
printer has been contacted yet. Gate G1 is the owner's next step; M7, M6-12, M8-09, M9-09, the rest of M10-05 and the
v0.1.0 tag wait for gates. The licence of a new or updated library goes into `THIRD-PARTY-LICENSES/`.
`git log --oneline` shows the last finished task id, `docs/ROADMAP.md` what comes next.

## Hard rules

1. **Never send anything to a real printer or scan the LAN.** No connect, no probe, no "quick check". Hardware steps
   are owner-run checklists (gates G1..G6 in `docs/ROADMAP.md`); when you reach one, stop and report `waiting for gate`.
   Develop and test against the simulator: `--demo[=SCENARIO]`, `SimConnector`, `bambu sim serve` (loopback only).
2. **Never commit an access code, serial number or IP address** — not in code, tests, fixtures, goldens, docs, logs or
   commit messages. Use `<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>`; the simulator's serial is `03SIM0000000000`.
3. **Small commits, pushed straight to `main`.** `main` is the only branch: no feature branches, no force-push. One
   roadmap task = one commit, subject `<task id>: <title>`. Rebase on `main` before pushing.
4. **The build stays green.** Before every push: format, lint, compile, test, boundary and docs checks (below).
5. **Safety logic lives only in `core`.** A UI can never construct `Approved`; it calls `guard.evaluate`, shows the
   `ConfirmRequest` core returns, then `session.send(approved)`. Do not add tiers, limits or overrides in `cli`/`tui`.
6. Do not invent names: types come from 10-arch §5, command names from 20-cli; retired names: `00-contracts.md` §3.

## Stack (exact versions in one `Versions` object in `build.mill`)

Scala 3.10.0 · JDK 25 (Temurin) · Mill 1.3.0 · Glyphora `com.worxbend::tui-dsl:0.20.0` and `tui-test:0.20.0` ·
picocli 4.7.7 (programmatic `CommandSpec` API, no annotations) · Eclipse Paho `mqttv3` 1.2.5 · Apache Commons Net
3.13.0 · ujson 4.4.3 · Typesafe Config 1.4.10 · ScalaTest 3.2.20 · GraalVM CE 25.0.2 for the native image.
Package root `io.worxbend.bambu`. Strict compiler flags, scalafmt and scalafix as in 10-arch §17.

## Modules (dependencies point left to right; enforced by `scripts/check-boundaries.sh`)

| Module | Holds | May import |
|---|---|---|
| `core` | model, commands, events, errors, ports, report pipeline, session, guard, 3MF | JDK, ujson |
| `protocol` | TLS trust, Paho MQTT, FTPS, camera, discovery adapters | core, Paho, Commons Net |
| `config` | HOCON settings, profiles, credentials, `state.json` | core, Typesafe Config |
| `sim` | simulated printer, scenarios, replay, loopback servers | core |
| `uikit` | Glyphora theme, shared views, the TUI seams (`TuiDeps`, `CommandRunner`, …) | core, Glyphora |
| `cli` | picocli tree, rendering, prompts (`Tty`), exit codes | core, config, protocol, sim, uikit, picocli |
| `tui` | `BambuTui`, screens, `RenderBridge`, keymap, motion | core, uikit |
| `app` | `Main`, wiring | cli, tui |
| `desktop` | JVM entry point, ImageIO JPEG decoder (only place for `java.awt` / `javax.imageio`) | app |
| `native` | native-image settings, no sources | app |

## Commands (as planned; they work from the roadmap task named)

```
./mill __.compile                                   # M0-01
./mill __.test                                      # all tests; live suites cancel themselves
./mill tui.test.slow                                # real-time tests, not part of __.test
./mill core.test.testOnly '*ReportDocumentSpec'     # one spec
./mill mill.scalalib.scalafmt/checkFormatAll        # format check   (fix one module: ./mill core.reformat)
./mill __.fix --check                               # scalafix       (fix: ./mill __.fix)
scripts/check-boundaries.sh && scripts/check-docs.sh
./mill app.run --version                            # M0-05
./mill app.run status --demo=idle -o json           # M3-12
./mill app.run tui --demo                           # M4-10; scenarios: benchy idle monitor-only runout first-layer-fail flaky-wifi
./mill desktop.writeAssembly && scripts/smoke-cli.sh --jar dist/bambu.jar --loopback
scripts/smoke-pty.py --jar dist/bambu.jar           # dashboard in a pseudo-terminal; needs scripts/requirements.txt
scripts/capture-snapshots.sh                        # after a change to a screen; look at docs/assets in a browser
scripts/package.sh --jvm && scripts/test-install.sh # tarball in dist/, installer in a temporary HOME
./mill show native.nativeImage                      # native binary (slow; CI job native-smoke)
# assert the tool's own exit codes in tests or scripts/smoke-cli.sh, not through ./mill app.run
```

## Conventions

- Tests: ScalaTest `AnyFunSuite`, files `*Spec.scala`, fixtures under `<module>/test/resources/fixtures/`, goldens
  updated with `BAMBU_GOLDEN_UPDATE=1` (Glyphora frames: `GLYPHORA_GOLDEN_UPDATE`). No sleeps: use `SimClock`,
  `ManualTicker`, `AnimationClock.freezeAt`. No test binds a non-loopback address or reads the real `XDG_*` dirs.
- Expected failures are values: `Either[BambuError, A]`; exit codes come from `ErrorKind`. Only `app.Main` exits.
- Blocking I/O runs on `core.session.Io`; never on a render thread or Glyphora's `Async` pool.
- CLI: stdout is data only; questions go to `/dev/tty` through `cli.Tty`; render with `Console.render` to the picocli
  writers (never `Console.print`); global options are plain inherited options.
- TUI: views read signals, only `Update` writes them; keys follow the reserved set of 30-tui §6.8 (`KeymapSpec`).
- A task that changes a type, tier, config key or command name updates the owning document and `commands.tsv` in
  the same commit (10-arch §5 must equal the sources). Mark unchecked claims UNVERIFIED; never guess protocol behaviour.

## Where things are

- What to do next, scope, gates: `docs/ROADMAP.md`
- Who decides what, glossary, retired names: `docs/design/00-contracts.md`
- Types, safety, config, simulator, build files: `docs/design/10-architecture.md` · commands and output:
  `docs/design/20-cli.md` · screens, keys, animation: `docs/design/30-tui.md`
- Protocol facts: `docs/research/03-protocol-mqtt.md`, `docs/research/04-protocol-files-camera-discovery.md`
- Owner decisions and printer facts still open: `docs/OPEN-QUESTIONS.md` · index of all docs: `docs/README.md`
