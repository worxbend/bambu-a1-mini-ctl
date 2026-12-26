# 10 — Architecture

Design date: 2026-12-25. Inputs: `docs/research/01..05`. Sibling specs: `docs/design/20-cli.md` (command tree, output
contract), `docs/design/30-tui.md` (screens, motion). This document owns everything below the user interface: build,
modules, the printer client, the domain model, safety, configuration, simulator, tests, packaging and CI.

**Who owns what** (after the review pass; the short form is `docs/design/00-contracts.md`):

| Topic | Single source | The other docs |
|---|---|---|
| Types and signatures (`PrinterState`, `BambuError`, `Verdict`, `Approved`, `Subscription`, `TuiDeps`, …) | section 5 and 3.1 here (compiled) | import the names verbatim |
| Tier, readiness, wire form of every command | catalog in 7.4 (`docs/design/commands.tsv`) | reference rows by CLI path |
| Safety rules, limits, overrides | section 8 | link, never restate differently |
| Exit codes | `ErrorKind` in 5.7, table in section 9 | 20-cli §4 adds examples only |
| Files, config keys, env variables, resolution orders, timeouts | section 14 | link |
| Simulator and scenario names | section 13 | name scenarios from 13.2 |
| Command names, flags, output formats, prompts | `20-cli.md` | this doc and 30-tui use its spellings |
| Screens, keys, motion | `30-tui.md` | — |
| Order of work | `docs/ROADMAP.md` | sections 18 here, 12 in 20-cli, 8 in 30-tui are maps into it |

**Names assumed throughout** (one constant each, so a rename is cheap):

| Thing | Value | Where it is defined |
|---|---|---|
| Binary | `bambu` | `AppInfo.Binary` (and the `dist/` names in `build.mill`) |
| Package root | `io.worxbend.bambu` | — |
| Application directory name (XDG) | `bambu-a1-mini-ctl` | `AppInfo.DirName` (not `bambu`: `tobiasbischoff/bambu-cli` already owns `~/.config/bambu/`) |
| Environment prefix | `BAMBU_` | `EnvNames` |
| Repository | `worxbend/bambu-a1-mini-ctl`, branch `main` | — |

Placeholders: `<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>`. No real value of any of them may appear in this repo.

## 0. What was verified while writing this

A scratch build of the exact `build.mill` in section 17 plus the exact contract sources in section 5 was compiled and
run on this machine (Temurin 25.0.5.1, Mill 1.3.0, Scala 3.10.0). It lives at
`$SCRATCH/archcheck` (ephemeral). Nothing touched a printer or the LAN; the only
network call was an MQTT connect to the closed loopback port `127.0.0.1:1`. After the review pass the changed
contract sources of section 5 (four-value `Tier`, `ConfirmStyle`, `NotHomed`, the new `ErrorKind`s and errors,
`RawImage`, `controlAuthOnFullFrame`) were re-extracted from this document into that build and pass
`./mill core.compile`, `core.checkFormat` and `core.fix --check` again.

| Claim | Status |
|---|---|
| Mill 1.3.0 + Scala 3.10.0 + `-release:25` + `-Werror` strict flags compile all ten modules | **VERIFIED** (`./mill __.compile`) |
| Glyphora `tui-dsl`/`tui-test` **0.20.0** (built with Scala 3.9.0) is usable from Scala 3.10.0, including a `Pilot` headless test | **VERIFIED** (`./mill __.test`) |
| scalafmt 3.11.5 and mill-scalafix 0.6.2 with the configs in section 17, `noVars`/`noNulls` on | **VERIFIED** (`checkFormatAll`, `__.fix --check`) |
| All dependencies in section 4 resolve from Maven Central only | **VERIFIED** |
| Assembly jar runs: picocli programmatic tree, `--version`, unknown flag exits 2, bash completion generation | **VERIFIED** (23 MB jar) |
| GraalVM CE 25.0.2 native image through Mill `NativeImageModule` links in about 30 s | **VERIFIED** (38 MB with `-Os`) |
| Native: picocli **programmatic** API (`CommandSpec.wrapWithoutInspection`, `AutoComplete.bash`) needs **no reflect config** | **VERIFIED** |
| Native: Mill does **not** pull the GraalVM reachability-metadata repository; Paho fails with `MissingResourceException ... nls.logcat` until metadata is vendored | **VERIFIED** (failure, then fix) |
| Native: Paho 1.2.5 with the vendored metadata of section 16.3 **constructs** a client, loads its TLS network module and reports `32103 Unable to connect to server` with message text | **VERIFIED, construction only** (loopback, refused port; the probe log is six lines: no handshake, no subscribe, no publish ever ran) |
| Native: a real TLS 1.2 handshake through `PrinterTrustManager` and an MQTT session with Paho, against `SimBroker` on loopback | **VERIFIED** (M0-08, `scripts/spike-native.sh mqtt`, GraalVM CE 25.0.2, linux-amd64): TLSv1.2 with ECDHE-RSA-AES256-GCM although the server also offers 1.3; PKIX through CAs without keyUsage, plus the CN check; subscribe; 40 kB published with QoS 0 and QoS 1 and received back unchanged; keep-alive pings; a wrong serial and a wrong access code are refused. The metadata of 16.3 was enough. Connection-loss reporting ran on the JVM only (`PahoMqttSpec`) |
| Native: Commons Net listing parsers, the FTPS session-reuse subclass and the JSSE session cache, against a `SimFtps` on loopback that refuses data connections without reuse | **VERIFIED** (M0-09, `scripts/spike-native.sh ftps`, same binary): LIST, STOR and RETR of 2 MB, SIZE and DELE, every data connection resumed, with server session tickets on and off and Extended Master Secret on and off. With reuse turned off the same client gets `522`. Commons Net needs no metadata |
| Paho applies its own SNI after the socket factory ran (`SSLNetworkModule.start()`: `new SSLParameters`, `setServerNames([SNIHostName(host)])`, `setSSLParameters`) | **VERIFIED** by `javap` on the 1.2.5 jar; consequences in 10.1 |
| picocli 4.7.7 `--demo` with `arity 0..1` + `fallbackValue`, inherited, programmatic API | **VERIFIED** (13.2) |
| Native: classpath resources via `reachability-metadata.json` glob, the 5-cert BBL CA bundle through `CertificateFactory`, `PKIXParameters`, `SSLContext("TLSv1.2")` with an `X509ExtendedTrustManager` (constructed, no handshake), StAX, virtual threads, ujson, Typesafe Config `parseString`, Glyphora `Console.render` | **VERIFIED** |
| Native: any reachable `javax.imageio.ImageIO` call **crashes the process** (`NoClassDefFoundError: java/awt/GraphicsEnvironment` raised through JNI as a fatal error, not catchable), adds 14 MB and five `libawt*.so` sidecar files | **VERIFIED** (this drives ADR-13) |
| Startup: native `--version` about 4 ms, native full probe about 9 ms; JVM jar `--version` about 90 ms | **VERIFIED** (10-run loops) |
| Real TLS handshake, MQTT session, FTPS and camera against a printer | **NOT TESTED** (needs hardware; section 19) |
| Glyphora ambient ticks without `config.tickRate`: a spinner animates, a toast expires, a still screen is never repainted | **VERIFIED** (M0-07, `TickSpikeSpec`, real time): spinner 25 draws in 2 s (one per 80 ms), a 1000 ms toast gone after 1045 ms, 0 draws in 3 s when idle, after the spinner and after the toast. Same behaviour from the JLine backend under a pseudo-terminal: 0 bytes written in 3 s when idle. No `tickRate` fallback needed |
| `linux-arm64` native build | **NOT TESTED**: nothing has been built or run on arm64, neither the native image nor the jar; the first release does it |

Two traps found on the way, both encoded in section 17:

1. `-Wnonunit-statement` and `-Wvalue-discard` reject fluent Glyphora `Pilot` calls in tests (`pilot.press("q")` returns
   the pilot). The test trait drops those two flags.
2. scalafmt's `rewrite.scala3.removeOptionalBraces` rewrote `() => { val _ = expr }` into `() => val _ = expr`, which
   does not parse. Never discard a value inside a one-line lambda; call a `Unit` method or bind a named `def`.

---

## 1. System picture

```
                         ┌────────────────────────────── one process ───────────────────────────────┐
 argv ─► app.Main ─► cli (picocli tree) ──┬─► one-shot command ──► uikit views ─► stdout / stderr
                                          │                         ▲
                                          └─► `bambu tui` ─► tui.BambuTui (Glyphora) ─┘ render thread
                                                               │ RenderBridge (coalesced hop)
        ┌──────────────────────────────────────────────────────┴───────────────────────────────┐
        │ core.session.PrinterSession  (single-writer loop on one virtual thread)                │
        │   inbox ─► decode ─► ReportDocument.merge ─► Projector ─► Differ ─► EventHub ─► subscribers
        │   CommandGuard ─► CommandEncoder ─► seq ids ─► pending acks ─► CommandOutcome          │
        └───────┬──────────────────┬───────────────────┬────────────────────┬───────────────────┘
          MqttPort            FileStore           CameraSource          Discovery        (core.port)
        ┌───────┴──────┐   ┌───────┴───────┐   ┌───────┴───────┐   ┌────────┴───────┐
        │ protocol     │   │ protocol      │   │ protocol      │   │ protocol       │   real printer
        │ PahoMqtt     │   │ FtpsFileStore │   │ Jpeg6000      │   │ SsdpListener   │   8883 / 990 / 6000 / udp 2021
        ├──────────────┤   ├───────────────┤   ├───────────────┤   ├────────────────┤
        │ sim  (in-memory ports, or loopback TLS servers)  ── scripted scenarios / JSONL replay │   no printer
        └───────────────────────────────────────────────────────────────────────────────────────┘
                     PrinterTrustManager (one SSLContext per printer profile, all three TCP channels)
```

Rules that hold everywhere:

- `core` knows no socket, no terminal, no picocli, no Glyphora. It is the only place where report JSON is interpreted
  and the only place where request JSON is produced.
- The CLI and the TUI get the same `PrinterSession`, the same `EventHub`, the same `CommandGuard`. Neither can publish
  a command that bypasses the guard (section 8.1 makes that a compile-time property).
- The printer never sees a second connection from the same process: one MQTT session, one FTPS control connection,
  one camera stream, each shared by every pane and command.

---

## 2. Decisions (ADR style)

Each entry: **Decision** / **Why** / **Rejected**. "Research NN" refers to `docs/research/NN-*.md`.

### ADR-01 Language: Scala 3.10.0 on JDK 25, one language for the whole tool

- **Decision.** Scala `3.10.0`, `-release:25`, strict flags (`-Werror -Wunused:all -Wvalue-discard
  -Wnonunit-statement -Wsafe-init`). No Java sources.
- **Why.** Glyphora is Scala 3 only and requires JDK 25 (research 01 §0). Scala 3.10.0 is what the owner's newest repo
  uses (research 02 §4) and it consumes the 3.9.0-built Glyphora 0.20.0 artifacts (verified, section 0). A single
  language keeps the domain model shared between CLI and TUI with no interop layer.
- **Rejected.** Java core + Scala TUI (two idioms, no shared ADTs); Scala 3.9.0 (works, but older than the house
  baseline; fall back to it only if a Glyphora macro ever fails on 3.10); Scala 3.10.1 (newer than anything the owner
  runs, unvalidated).

### ADR-02 Build tool: Mill 1.3.0, single `build.mill`, committed `./mill` wrapper

- **Decision.** Mill `1.3.0` (`.mill-version` plus the `//| mill-version` header), `.mill-jvm-version` = `temurin:25`,
  Mill-native layout (`<module>/src`, `<module>/test/src`, `<module>/resources`), `mill-scalafix 0.6.2`,
  scalafmt `3.11.5`.
- **Why.** Every Scala repo of the owner uses Mill; 1.3.0 is the newest proven one and has `NativeImageModule` built
  in (research 02 §1, §4). Verified end to end here.
- **Rejected.** sbt, Gradle, Maven (installed, but against house style and with unverified Scala 3.10 support);
  Mill 1.4.x (cached locally, not used by any owner repo yet; bump later in one line).

### ADR-03 Ten modules, ports and adapters

- **Decision.** `core`, `protocol`, `config`, `sim`, `uikit`, `cli`, `tui`, `app`, `desktop`, `native` (section 3).
- **Why.** The owner's CLI repos are multi-module ports-and-adapters (research 02 §3, §4). The split puts each
  third-party dependency in exactly one module (section 4), which is what makes the simulator, the headless tests and
  a later transport swap cheap.
- **Rejected.** The single-module airgradient layout (one 1273-line file is listed as a thing not to copy, research
  02 §8.6); the `core/protocol/config/cli/tui/app` six-pack of research 02 §8.2 without `sim`, `uikit`, `desktop`
  (no home for the fake printer, for views shared by print mode and TUI, or for JVM-only code).
- **Review note.** The review proposed folding `config` into `core` and `uikit` into `tui` for the first milestone.
  Not done: the ten-module build is the one that was compiled and linted (section 0), an empty module costs
  nothing, and folding would put Typesafe Config into `core` and make `cli` depend on `tui` for shared views. What
  the review was right about is **scope**, and that is frozen in `docs/ROADMAP.md` (v0.1 scope box): modules exist
  from M0, but most stay nearly empty until their milestone.

### ADR-04 Glyphora 0.20.0, confined to `uikit` and `tui`

- **Decision.** Pin `com.worxbend::tui-dsl:0.20.0` and test-only `tui-test:0.20.0` from Maven Central. Copy upstream
  examples from tag `v0.20.0`, never from `main`.
- **Why.** 0.21.x returns 404 on Central (research 01 §0.1); a build that depends on `publishLocal` is not
  reproducible in CI. Everything this architecture needs exists in 0.20.0 (`RenderThread.capture`, `Console.render`,
  `Pilot`, `pixelImage`, `ImageLoader.fromBytes`).
- **Rejected.** `publishLocal` of 0.21.1 or `main`; GitHub Packages (needs a PAT in CI).
- **Follow-up for the owner (OPEN-QUESTIONS D1).** Glyphora is the owner's library and the local checkout is about
  120 commits past tag `v0.21.1`, while Central stops at 0.20.0. Building against the old surface and re-implementing
  gaps locally is only the default so that work is not blocked. Preferred: publish 0.21.x (or newer) to Central, then
  bump `Versions.glyphora` (one constant), re-run the API sweep of research 01 against that tag and apply the
  migration notes (research 01 §0.1: `ImageIoLoader`, `framework.` keymap prefix). Things re-implemented locally that
  belong upstream are listed in 30-tui §7; check that list before writing a new widget in `uikit`/`tui`.

### ADR-05 picocli 4.7.7 through the programmatic `CommandSpec` API; zero reflection config

- **Decision.** No `@Command`/`@Option` annotations. The `cli` module builds the tree with
  `CommandSpec.wrapWithoutInspection(runnable)`, `OptionSpec.builder`, `PositionalParamSpec.builder`,
  `ArgGroupSpec.builder` and `CommandSpec.addMixin`, behind a small in-repo Scala DSL (`cli.dsl`, about 250 lines)
  so declaring a command reads like data. picocli types never leave `cli`.
- **Why.** It is the owner's proven route (dotbot-scala ships native binaries this way, research 02 §3.2-3.3), it
  keeps Glyphora's "no reflect-config" property for the whole binary, and it was verified natively here including
  completion generation. The annotation route needs `ReflectionConfigGenerator` wired as a build step plus a native
  smoke per command; one forgotten entry is a runtime `InitializationException`.
- **Rejected.** Annotations + generated `reflect-config.json` (research 05 §A3.9 option 1; workable, kept as the
  documented fallback if the DSL proves too limiting); the tracing agent (only as complete as the tests); Java
  command classes with `picocli-codegen` (splits the CLI across two languages).
- **Rules that follow.** Every `ISetter` must accept `null` as "reset" (research 05 §A3.2), otherwise option values
  leak between palette invocations in the TUI. Commands write only to the `PrintWriter`s of their `CommandLine`.
  `Help.Ansi.AUTO` uses reflection for `Console.isTerminal`; the CLI resolves colour itself and passes
  `Ansi.ON`/`Ansi.OFF` explicitly, so that path is never needed.

### ADR-06 MQTT: Eclipse Paho mqttv3 1.2.5 behind `MqttPort`, reachability metadata vendored

- **Decision.** `org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5` wrapped by `protocol.mqtt.PahoMqtt`
  implementing `core.port.MqttPort`. Paho's own auto-reconnect is **off**; the session loop owns reconnect.
  `MemoryPersistence` always. The metadata file of section 16.3 is committed.
- **Why.** One dependency-free jar, MQTT 3.1.1, a custom `SocketFactory` for trust (the SSL context of 10.1).
  A full session over TLS is verified in the native image against the loopback broker (section 0).
  The printer protocol needs one subscription and QoS 0/1 publishes; nothing more.
- **Rejected.** HiveMQ 1.4.2 (Netty + RxJava + dagger, no native metadata, `Unsafe` banner risk on a TUI, research
  05 §A4); Vert.x MQTT (whole Vert.x); in-house client from day one (zero config, but unproven keep-alive and framing
  against real hardware on day one is the wrong risk to take first).
- **`MiniMqtt`: decided no (M0-13).** The native spike passed, so Paho stays and no in-house client is written.
- **Escalation path, if hardware forces it.** `protocol.mqtt.MiniMqtt`, an own client behind `MqttPort`, estimated at
  about 300 lines; nothing above the port changes. **Remaining triggers:** the first hardware session shows Paho
  mishandling Wi-Fi drops, or the printer turns out to require an SNI value Paho cannot be made to send (10.1).
  `sim.net.MqttCodec` is a starting point, not a drop-in: it has only the server's half, and `protocol` may not depend
  on `sim`, so the codec would have to move.

### ADR-07 JSON: ujson 4.4.3, mutable document inside the session loop, immutable projection outside

- **Decision.** The merged `print` report is a `ujson.Obj` owned by one thread. Every accepted message produces a new
  immutable `PrinterState`. Extractors are hand-written and lenient (number or numeric string, research 03 §4).
- **Why.** A1-class printers send deltas with firmware-dependent typing; an AST with in-place deep merge fits, and
  unknown keys survive for `status --raw`. The owner already ships ujson natively.
- **Rejected.** Macro codecs straight to case classes (strict, lose unknown keys); circe (cats for one function).

### ADR-08 Concurrency: direct style, virtual threads, single-writer session loop, no effect system

- **Decision.** `java.util.concurrent` + virtual threads. All mutable client state (document, pending acks, sequence
  counter, link FSM) is confined to one virtual thread fed by a bounded inbox. Blocking calls return
  `Either[BambuError, A]`. Blocking session, transfer and wait calls run on core's own virtual-thread executor
  (`core.session.Io`, threads named `bambu-io-N`); the TUI never parks them on Glyphora's `Async` pool, which is a
  bounded pool of platform threads (`max(2, availableProcessors)` workers, 256 queued submissions, admission throws
  when full; Glyphora 0.20.0 `runtime/Async.scala:92,230`) meant for short tasks (30-tui §6.2).
- **Why.** Glyphora has no effect system and the owner's Glyphora app uses none (research 02 §1). Single-writer
  removes locks from the merge path and makes the session deterministic under a fake clock.
- **Rejected.** ZIO / cats-effect (second runtime next to Glyphora's render thread); Ox (fine, but one more
  dependency for what plain virtual threads already do here); shared mutable state with locks.

### ADR-09 No daemon in v1; one connection owner per process

- **Decision.** Each process opens its own short-lived or long-lived session. The TUI shares its session with every
  pane and with palette-invoked commands. No Unix-socket daemon.
- **Why.** The broker's client limit is small but unknown (research 03 §8.1); a typical setup is one TUI plus an
  occasional one-shot, which fits. A daemon doubles the surface (IPC protocol, lifecycle, stale sockets).
- **Rejected for now.** obsctl-style daemon (research 02 §6). **Seam kept:** `PrinterSession` and `PrinterConnector`
  are traits; a later `IpcConnector` can hand out sessions backed by a daemon without touching CLI or TUI code.
- **Mitigations now.** Unique client id `bambu-<pid>-<8 hex>`; one-shots disconnect in a `finally`; when the TUI is
  running, `bambu` one-shots still work but `doctor` reports "N other LAN clients may be connected" on `Busy`.

### ADR-10 Authorization: require LAN Only + Developer Mode, never sign

- **Decision.** Control features require Developer Mode. Without it the tool runs monitor-only. No X.509 signing, no
  bundled Bambu Connect key, no cloud calls. There is no signing seam: the one place that a signature would go through is
  `SessionLoop.publish`, and an interface with an identity as its only implementation would test nothing.
- **Why.** Research 03 §7.3: signing needs the cloud or a leaked key; Developer Mode is the vendor's opt-out.
- **Rejected.** Cloud certificate flow (contradicts "local, no cloud"); shipping the leaked key.

### ADR-11 FTPS: Commons Net 3.13.0 + the port-spoof session-reuse subclass

- **Decision.** `commons-net:commons-net:3.13.0` and `commons-io:commons-io:2.22.0` (declared explicitly: missing it
  is a `NoClassDefFoundError`, research 04 §1.6). `protocol.ftps.PrinterFtpsClient` is the class from research 04
  §1.6, ported to Scala unchanged in behaviour. Always resume the TLS session on the data channel.
- **Why.** It is the only technique that passed the reuse-enforcing loopback server on JDK 25 with no reflection,
  no `--add-opens` and no JVM flags, which also makes it native-image friendly.
- **Rejected.** Reflection into `SSLSessionContextImpl` (needs `--add-opens`); BouncyCastle JSSE (+9 MB, a second
  TLS stack to pin); shelling out to `curl` (debug aid only, documented in `doctor --verbose`).

### ADR-12 Camera: own reader for the port-6000 protocol, latest-wins

- **Decision.** `protocol.camera.Jpeg6000Source` implements the 80-byte auth + 16-byte-header framing of research 04
  §2.1 on an `SSLSocket`. Frames are never queued: one `AtomicReference`. One stream per process.
- **Why.** The protocol is 60 lines; no library exists. About 1 fps makes queuing pointless.
- **Rejected.** go2rtc/ffmpeg helpers (RTSP is X1-only); a frame queue.

### ADR-13 JPEG decoding is a port; `javax.imageio` lives only in the JVM-only `desktop` module

- **Decision.** `uikit` defines `JpegDecoder` (`decode(bytes): Either[String, RgbaImage]`). `desktop` provides
  `ImageIoJpegDecoder` and the jar entry point `JvmMain`. `app.Main` (what the native image links) wires **no**
  decoder; nothing in `core`, `protocol`, `uikit`, `cli`, `tui`, `app` may import `javax.imageio` or `java.awt`
  (CI greps for it, section 16.5).
- **Why.** Verified: a reachable `ImageIO` call kills a native binary with an uncatchable fatal error.
- **Consequences.** In the native binary the camera pane works through (a) iTerm2 inline images, which take the JPEG
  bytes untouched, (b) an optional external renderer (`chafa`, `kitten icat`) when configured, otherwise it shows
  "live preview needs the JVM build or a kitty/iTerm2 path" with the frame age and a save-snapshot key.
  `camera snapshot -o file.jpg` writes raw bytes and works everywhere. Removing the gap later = a pure-Scala
  baseline JPEG decoder in `uikit` (about 600 lines) or an upstream Glyphora decoder (research 01 §15 #5).
- **Stated plainly for users.** The live camera *preview* of a real printer is a JVM-build feature until a pure
  decoder exists. In the native binary the TUI Camera screen shows "camera preview needs the JVM build;
  `bambu camera snapshot -o f.jpg` works", `doctor` reports `jpeg decoder: not in this build`, and `--demo` still
  shows a picture because simulated frames carry pixels (13.3). Which artifact is the default download is
  OPEN-QUESTIONS D4.
- **Rejected.** Shipping `libawt*.so` next to the binary (fragile, +14 MB, still crashed here); making the JVM jar the
  only distribution.

### ADR-14 TLS trust: bundled CA + `CN == serial`, then SPKI pin, TOFU prompt as fallback, TLS 1.2 only

- **Decision.** One `X509ExtendedTrustManager` per printer profile, shared by MQTT, FTPS and camera (section 10).
- **Why.** Research 04 §6.2: pure TOFU would hand the access code to whoever answers first; CA-only would accept any
  Bambu device. The Extended variant is also what allows `"HTTPS"` endpoint identification, which FTPS session
  resumption needs on servers without Extended Master Secret.
- **Rejected.** Verification off with an optional pin (what the owner's Go camera agent does; listed as a thing to
  improve, research 02 §8.6).

### ADR-15 Configuration: HOCON, three files, the tool never rewrites a hand-edited file

- **Decision.** `com.typesafe:config:1.4.10`. `config.conf` (hand-edited), `profiles.d/<name>.conf` (written by
  `bambu setup` / `bambu profile add`, one profile per file), `credentials.conf` (mode 0600). Machine state (current
  profile, learned TLS pins, last known host, learned quirks, TUI preferences) goes to
  `$XDG_STATE_HOME/.../state.json` through ujson. Section 14 is the only place that defines files and keys.
- **Why.** HOCON gives comments, durations, includes and `withFallback` layering; the library is pure Java with no
  dependencies and worked natively here. The owner already uses it (dotbot, nerd-fonts). Rendering HOCON back drops
  comments, so the tool only ever writes whole files it owns.
- **Rejected.** TOML (weak JVM libraries, research 05 §A7); YAML (indentation, no layering); JSON (no comments);
  PureConfig (derivation adds nothing here).
- **Constraint.** Only `ConfigFactory.parseFile` / `parseString` / `parseResources`; never `ConfigFactory.load()`
  (classpath scanning and system-property merging are not wanted and not native-tested).

### ADR-16 Access code: resolver chain, never a plain flag

- **Decision.** One resolver, one order: an explicit flag source (`--access-code-stdin`, `--access-code-file`, or the
  value-less `--access-code` prompt), then `BAMBU_ACCESS_CODE_FILE`, then `BAMBU_ACCESS_CODE`, then the profile's
  `access-code.source` (`command`, `keyring` through `secret-tool`, `file`, `env`), then a terminal prompt.
  A failed keyring never falls through to a plaintext file. Section 14.4.
- **Why.** Research 04 §6.3. No JNI keyring library: `secret-tool` as a subprocess is dependency-free and native-safe.

### ADR-17 Logging: a small in-house logger, no framework

- **Decision.** `core.log.Log` (levels, sinks, redaction) with a rotating file sink, an in-memory ring and an
  optional stderr sink. Paho's JUL output is bridged with one `java.util.logging.Handler`. Section 12.
- **Why.** No owner repo uses a logging framework (research 02 §2.5, §3.4); the requirements are narrow (never touch
  the TTY while the TUI runs, redact secrets, feed a log pane). About 200 lines, nothing to configure for native.
- **Rejected.** scribe 3.19.1 (research 05 §A8; fine technically, but a dependency plus macros for what fits in one
  file); SLF4J + Logback (XML configuration, larger native surface).

### ADR-18 The simulator is a first-class module shipped in the binary

- **Decision.** Module `sim`: a stateful fake A1 mini that plays scripted scenarios or replays recorded JSONL, exposed
  both as in-memory ports (`--demo[=SCENARIO]`, tests; built first) and as loopback TLS servers (`bambu sim serve`,
  adapter tests; built with the adapter each one tests). Section 13.
- **Why.** No A1 mini capture exists yet (research 03 §10 #8) and hardware time is scarce. The TUI must be developed,
  demoed, screenshotted and tested with no printer. The owner's airgradient app does the same with `--demo`.
- **Rejected.** Test-only fakes (no demo mode, no README captures); an external Mosquitto in CI (not hermetic).

### ADR-19 Safety lives in `core` and is enforced by the type system

- **Decision.** `PrinterSession.send` accepts only an `Approved` value. Only `CommandGuard` can construct one, and it
  does so after checking authorization state, printer state, preconditions, limits and (for `Confirm` and `Typed`
  commands) a confirmation callback. Core also decides *how* a confirmation is presented
  (`ConfirmRequest.style`); a UI draws it and can do nothing else. Raw G-code and raw JSON are classified and pass
  through the same guard. Section 8.
- **Why.** Research 03 §8.2 lists real ways to damage a print or the machine. A rule enforced in two UIs is a rule
  that drifts; a rule in the only path to `publish` cannot be skipped.

### ADR-20 Errors are values

- **Decision.** Every fallible API returns `Either[BambuError, A]`. Exceptions are caught at adapter boundaries and
  mapped. `ErrorKind` carries the process exit code (section 9).
- **Why.** Matches Glyphora's `Either` style, makes CLI exit codes and TUI toasts derive from one ADT.

### ADR-21 Distribution: native binary first, runnable jar second

- **Decision.** Releases ship `bambu` native binaries for `linux-amd64` and `linux-arm64`, plus `bambu.jar`
  (assembly of `desktop`) with a launcher script. Section 16.
- **Why.** 4 ms against 90 ms startup matters for completion hooks and prompt segments; the jar is the fallback for
  other platforms and the only build with the full camera pane.

### ADR-22 Tests: ScalaTest 3.2.20, one forked JVM per test class, no test ever reaches a real printer by default

- **Decision.** `AnyFunSuite`, files named `*Spec.scala`, `testForkGrouping = discoveredTestClasses().map(Seq(_))`.
  Live tests are opt-in through environment variables and are cancelled, not failed, when those are absent.
- **Why.** Glyphora's `RenderThread` registry and `AnimationClock` are process-global (research 02 §2.6).

---

## 3. Modules

### 3.1 Dependency graph

```
desktop ──► app ──► cli ──► config ──► core
  (JVM)      │       ├────► protocol ─► core
native ──────┘       ├────► sim ──────► core
(image of app)       └────► uikit ────► core
             └────► tui ──► uikit
                     └────► core
```

| Module | Package | Owns | May depend on | Third-party |
|---|---|---|---|---|
| `core` | `io.worxbend.bambu.core` | domain model, report document + merge, projector, differ, command ADT + encoder + catalog, guard, session loop, event hub, ports, errors, logger, 3MF reader, HMS table | — | ujson |
| `protocol` | `…bambu.protocol` | `PrinterTrustManager`, `PahoMqtt`, `PrinterFtpsClient` / `FtpsFileStore`, `Jpeg6000Source`, `SsdpListener`, `LanConnector` | core | Paho, Commons Net, Commons IO |
| `config` | `…bambu.config` | XDG paths, HOCON decoding, profiles, credential resolvers, state file, atomic writes | core | Typesafe Config |
| `sim` | `…bambu.sim` | `SimPrinter`, scenarios, JSONL replay/record format, `SimConnector` (in-memory), `SimServer` (loopback TLS MQTT/FTPS/camera/SSDP), MQTT codec | core | — |
| `uikit` | `…bambu.uikit` | Glyphora theme, formatting, view components shared by print mode and TUI, `JpegDecoder` port | core | Glyphora `tui-dsl` |
| `cli` | `…bambu.cli` | picocli DSL and tree, output renderers, exit-code mapping, `BuildInfo`, `AppContext` (the one per-invocation context: settings, profile, session provider, writers, tty facts), `Tty` helper, completion generators | core, config, protocol, sim, uikit | picocli |
| `tui` | `…bambu.tui` | `BambuTui`, screens, `RenderBridge`, key maps, motion | core, uikit | (Glyphora through uikit) |
| `app` | `…bambu.app` | `Main` (AWT-free), wiring of connector, TUI launcher and palette runner | cli, tui | — |
| `desktop` | `…bambu.desktop` | `JvmMain`, `ImageIoJpegDecoder` | app | — (JDK `java.desktop`) |
| `native` | — | `NativeImageModule` settings only, no sources | app | — |

Boundary rules, enforced by `scripts/check-boundaries.sh` in CI (plain `grep`, like obsctl's boundary spec):

1. `picocli.` is imported only under `cli/`.
2. `io.worxbend.tui.` is imported only under `uikit/` and `tui/` (and in `cli/` solely `io.worxbend.tui.dsl.Console`
   and view types needed to call `uikit`).
3. `org.eclipse.paho.` and `org.apache.commons.net.` are imported only under `protocol/`.
4. `com.typesafe.config.` is imported only under `config/`.
5. `javax.imageio.` and `java.awt.` are imported only under `desktop/`.
6. `tui/` never imports `…bambu.protocol`, `…bambu.config` or `…bambu.cli`. It receives a `TuiDeps` value.
7. `ujson.write` of a request object happens only in `core/…/command/CommandEncoder.scala` (reviewed by hand: a grep cannot tell a
   request object from other JSON).

How the two halves meet without depending on each other (`cli` does not depend on `tui`):

```scala
// uikit/Seams.scala: tiny seams both sides know. This is the whole TUI <-> rest-of-the-app contract.
trait TuiLauncher:   def launch(deps: TuiDeps): Int                                   // implemented in tui
trait CommandRunner:                                                                  // implemented in cli (backlog)
  /** Runs one CLI command line against the TUI's live session. Blocking; call it from `deps.io`. */
  def run(argv: Vector[String]): CommandRunner.Result
  /** Completion candidates for the word under the cursor (same source as shell completion, 20-cli §10). */
  def complete(argv: Vector[String], word: String): Vector[String]
object CommandRunner: final case class Result(exitCode: Int, out: String, err: String)

/** App-owned timers. Production: `Ticker.System`, one scheduled thread. Tests: `ManualTicker`, advanced by hand. */
trait Ticker:
  def every(interval: FiniteDuration)(tick: () => Unit): AutoCloseable
  def after(delay: FiniteDuration)(run: () => Unit): AutoCloseable

trait JpegDecoder:   def decode(jpeg: Array[Byte]): Either[String, RgbaImage]          // RgbaImage is Glyphora's
trait LogRingSource: def content(): RingSink.Content                                   // core.log's, oldest first

/** Changed inside the TUI and remembered; `None` = never changed. */
final case class UiPrefs(theme: Option[String], motion: Option[MotionLevel], glyphs: Option[GlyphTier],
    lastScreen: Option[String], cameraRenderer: Option[String])
trait UiStateStore:  def load(): UiPrefs; def save(prefs: UiPrefs): Unit               // backed by state.json `ui`
enum MotionLevel:    case Full, Reduced, Off
enum GlyphTier:      case Unicode, Nerd, Ascii

/** In effect: command line over environment over `state.json` over `config.conf` (section 14.2). */
final case class UiSettings(
    session: SessionSettings,             // time limits, safety limits and quirks of the profile
    zone: ZoneId,                         // to show times in
    colors: ColorDepth,                   // Glyphora's; decided once, by the CLI
    theme: String, glyphs: GlyphTier, motion: MotionLevel, frameCap: Int, mouse: Boolean, splash: Boolean,
    experimental: Boolean,
    presets: Map[String, TemperaturePreset],
)

/** For this start only: `--screen`, `--no-splash`, `--record`, `--demo`. */
final case class LaunchOptions(screen: Option[String], noSplash: Boolean, record: Option[Path], demo: Option[DemoRun])
/** The TUI calls `whenOnline` once the first complete state is there; `speed` holds from then on. */
final case class DemoRun(scenario: String, speed: Int, whenOnline: () => Unit)

final case class TuiDeps(
    connector: PrinterConnector,          // real (protocol) or sim; the TUI opens its session through core with it
    profiles: Vector[PrinterTarget],      // resolved by config; secrets already inside `Secret`
    initial: String,                      // profile name to open first
    settings: UiSettings,
    launch: LaunchOptions,
    runner: Option[CommandRunner],        // None until the command line `:` exists (backlog)
    workingDir: Path,                     // where the tool was started: uploads come from there, downloads go there
    jpeg: Option[JpegDecoder],            // None in the native binary (ADR-13)
    log: LogRingSource,
    prefs: UiStateStore,
    ticker: Ticker,
    clock: Clock,                         // core.port.Clock: the time that the printer lives in
    io: java.util.concurrent.Executor,    // core's virtual-thread executor for blocking work (ADR-08)
    closeAtExit: AutoCloseable => Unit,   // closes it when the process ends, also when a signal ends it
)

// app: the only place that sees both
object Main:
  def main(args: Array[String]): Unit = System.exit(Wiring.run(args.toVector, Platform(jpeg = None)))
// desktop
object JvmMain:                          // `jpeg = None` until the camera milestone (M11) adds the decoder
  def main(args: Array[String]): Unit = System.exit(Wiring.run(args.toVector, Platform(jpeg = Some(ImageIoJpegDecoder))))
```

`Wiring.run` builds `AppContext`, hands `cli.Cli.run(ctx, launcher = tui.Launcher, argv)` the launcher, and returns the
exit code. The TUI's command line (`:`) executes CLI commands through `CommandRunner` against the **same** session
(the runner is created with a `SessionProvider` that returns the TUI's live session instead of opening a new one).
Profile management from the TUI (add, remove, re-trust, set-code) also goes through `CommandRunner`
(`profile add …`), so `tui` needs no `ProfileStore` port and never touches credentials.

`RgbaImage` is `io.worxbend.tui.core.RgbaImage`. The case classes above have defaults in the source where a default makes
sense. The CLI gets the connector, the target, the clock and the session settings from `SessionProvider.connect`, which
returns a `PrinterAccess`; `SessionProvider.open` starts a session with the same value.

Names that do **not** exist, so nobody goes looking for them (they appeared in earlier drafts of the sibling docs):
a snapshot type other than `PrinterState`; an error type other than `BambuError`; any `publish(cmd)` or
`send(cmd, confirmed)` on the session; a second per-invocation context besides `AppContext`; a second bridge class
besides `tui.RenderBridge`; a camera decoder trait other than `uikit.JpegDecoder`. `docs/design/00-contracts.md` has
the full old-name → real-name table and `scripts/check-docs.sh` (ROADMAP M0-11) greps the docs for the old names.

### 3.2 Directory tree

```
bambu-a1-mini-ctl/
├── build.mill                      section 17.1
├── mill                            committed wrapper (copy from worxbend/nerd-fonts-installer-scala)
├── .mill-version                   1.3.0
├── .mill-jvm-version               temurin:25
├── .scalafmt.conf  .scalafix.conf  section 17.2
├── .gitignore  LICENSE (MIT)  THIRD-PARTY-LICENSES/ (of what the tarballs contain)  README.md  CLAUDE.md (agent guide; AGENTS.md points to it)  CHANGELOG.md  SECURITY.md
├── config.example.conf             section 14.3; used by CI smokes
├── core/
│   ├── resources/
│   │   ├── META-INF/native-image/io.worxbend/bambu-core/reachability-metadata.json
│   │   └── io/worxbend/bambu/core/
│   │       ├── hms/hms_en.json                 generated by scripts/gen-hms.py, committed
│   │       ├── filament/filaments.json         id -> name map
│   │       └── stage/stages.tsv                stg_cur table (research 03 §4.2)
│   ├── src/io/worxbend/bambu/core/
│   │   ├── AppInfo.scala PlainText.scala Results.scala
│   │   ├── model/       Identity.scala PrinterState.scala Ams.scala Hms.scala           section 5.1
│   │   ├── command/     Command.scala CommandCatalog.scala CommandEncoder.scala GcodeClassifier.scala
│   │   ├── event/       PrinterEvent.scala EventHub.scala LocalEventHub.scala Mailbox.scala
│   │   ├── error/       BambuError.scala
│   │   ├── port/        Ports.scala
│   │   ├── report/      Lenient.scala ReportDocument.scala Projector.scala AmsProjector.scala Differ.scala JobTracker.scala
│   │   │                StageTable.scala HmsTable.scala Redactor.scala CanonicalJson.scala Resources.scala
│   │   ├── session/     PrinterSession.scala SessionLoop.scala MqttLink.scala SessionChannels.scala
│   │   │                SessionTimer.scala LinkMachine.scala Backoff.scala
│   │   │                Sequencer.scala PendingAcks.scala CommandGoal.scala DefaultCommandGuard.scala FileGuard.scala Limits.scala
│   │   │                Io.scala HeaterWatch.scala JogGate.scala FreshReport.scala
│   │   │                ConfirmText.scala RawJsonShape.scala
│   │   ├── threemf/     ThreeMf.scala SliceInfo.scala PlateInfo.scala
│   │   ├── files/       LocalFile.scala RemoteName.scala CardFiles.scala PrintFile.scala   section 8.5
│   │   ├── history/     JobHistory.scala
│   │   ├── cache/       SnapshotCache.scala                                             section 10.7 (backlog)
│   │   └── log/         Log.scala LogSink.scala FileSink.scala RingSink.scala LogExport.scala
│   └── test/
│       ├── resources/fixtures/  reports/*.json  streams/*.jsonl  threemf/*.3mf  golden/*.json
│       └── src/io/worxbend/bambu/core/…Spec.scala
├── protocol/
│   ├── resources/
│   │   ├── META-INF/native-image/org.eclipse.paho/org.eclipse.paho.client.mqttv3/reachability-metadata.json
│   │   ├── META-INF/native-image/io.worxbend/bambu-protocol/reachability-metadata.json
│   │   └── io/worxbend/bambu/protocol/tls/bbl-ca.pem      5 certs + model intermediates; SOURCE.txt beside it
│   ├── src/io/worxbend/bambu/protocol/
│   │   ├── LanConnector.scala
│   │   ├── tls/         PrinterTrustManager.scala TlsContexts.scala CertInfo.scala (SniOverrideSocket.scala only if 10.1 needs it)
│   │   ├── mqtt/        PahoMqtt.scala JulBridge.scala
│   │   ├── ftps/        PrinterFtpsClient.scala FtpsFileStore.scala ListParser.scala
│   │   ├── camera/      Jpeg6000Source.scala
│   │   └── discovery/   SsdpListener.scala SsdpParser.scala IpFollower.scala
│   └── test/src/…       adapter specs against sim.SimServer; LiveSpec (opt-in)
├── config/
│   ├── resources/io/worxbend/bambu/config/reference.conf   defaults, loaded with parseResources
│   ├── src/io/worxbend/bambu/config/
│   │   AppPaths.scala ConfigLoader.scala Settings.scala Section.scala Profiles.scala ProfileWriter.scala
│   │   Credentials.scala SecretTool.scala HelperProcess.scala StateStore.scala AtomicFile.scala EnvNames.scala
│   └── test/src/…
├── sim/
│   ├── resources/io/worxbend/bambu/sim/
│   │   ├── base/a1mini-idle-full.json  a1mini-version.json   synthetic full report and version reply; SOURCE.txt
│   │   ├── camera/frame-0{1..8}.jpg                      drawn by the simulator, encoded by scripts/sim-camera.sh
│   │   └── tls/sim-printer.p12                           throwaway key, CN = 03SIM0000000000 (scripts/sim-tls.sh)
│   ├── src/io/worxbend/bambu/sim/
│   │   SimPrinter.scala SimMachine.scala SimCommands.scala ReportDelta.scala Scenario.scala Scenarios.scala
│   │   Replay.scala Recording.scala SimConnector.scala SimCard.scala SimImages.scala SimClock.scala net/MqttCodec.scala net/SimBroker.scala net/SimFtps.scala net/SimCamera.scala net/SimSsdp.scala net/SimServer.scala
│   │   net/TlsListener.scala tls/SimTls.scala
│   └── test/src/…
├── uikit/
│   ├── src/io/worxbend/bambu/uikit/
│   │   Seams.scala (TuiLauncher, CommandRunner, Ticker, JpegDecoder, UiStateStore, TuiDeps) BambuTheme.scala Fmt.scala
│   │   views/  StatusView.scala JobCard.scala TempCard.scala AmsStrip.scala HmsList.scala FilesTable.scala …
│   └── test/src/…       Snapshot.render goldens
├── cli/
│   ├── src/io/worxbend/bambu/cli/
│   │   Cli.scala AppContext.scala ExitCodes.scala Output.scala Confirm.scala Tty.scala
│   │   dsl/  CommandDsl.scala Converters.scala
│   │   commands/…                                         see 20-cli.md
│   │   completion/  FishCompletion.scala
│   └── test/src/…       help goldens, parse matrix, safety matrix
├── tui/
│   ├── src/io/worxbend/bambu/tui/
│   │   Launcher.scala BambuTui.scala RenderBridge.scala UiState.scala
│   │   screens/…                                          see 30-tui.md
│   └── test/src/…       Pilot specs, golden frames; SnapshotMain (renders docs/assets)
├── app/
│   ├── src/io/worxbend/bambu/app/  Main.scala Wiring.scala Platform.scala
│   └── test/src/…       end-to-end: argv -> exit code against SimConnector
├── desktop/
│   └── src/io/worxbend/bambu/desktop/  JvmMain.scala ImageIoJpegDecoder.scala
├── native/                          (no sources)
├── scripts/
│   package.sh  check-licences.py  test-install.sh  check-boundaries.sh  smoke-cli.sh  pty-contract.py  smoke-pty.py  pty_run.py  capture-snapshots.sh  check-snapshots.sh
│   sim-tls.sh  sim-camera.sh  spike-native.sh  gen-hms.py  bambu (jar launcher)  install.sh  requirements.txt  library-checksums.txt
├── docs/
│   guide/ (for users)  research/  design/  assets/ (renderer SVG + txt captures)  hardware-log.md (first-contact findings)
└── .github/                         issue forms, pull request template
    └── workflows/checks.yml  workflows/release.yml  workflows/nightly.yml       section 16.5, 17.4-17.5
```

---

## 4. Dependencies (exact)

All from `https://repo.maven.apache.org/maven2` only (`def repositories` pins it; CI also sets
`COURSIER_REPOSITORIES`). Versions checked against Central on 2026-12-25 by the research docs and resolved here.

| Module | Mill coordinate | Purpose | Native-image notes |
|---|---|---|---|
| core | `mvn"com.lihaoyi::ujson:4.4.3"` | report tree, request JSON, state file | none needed (verified) |
| protocol | `mvn"org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5"` | MQTT 3.1.1 client | vendored metadata, section 16.3 (verified) |
| protocol | `mvn"commons-net:commons-net:3.13.0"` | implicit FTPS | constructing `FTPSClient` verified; transfers untested natively |
| protocol | `mvn"commons-io:commons-io:2.22.0"` | runtime need of commons-net | — |
| config | `mvn"com.typesafe:config:1.4.10"` | HOCON | `parseString` verified; avoid `load()` |
| uikit | `mvn"com.worxbend::tui-dsl:0.20.0"` | Glyphora (brings core, terminal, widgets, runtime, macros; JLine 4.4.5) | none needed (verified) |
| cli | `mvn"info.picocli:picocli:4.7.7"` | parser, help, completion | none needed with the programmatic API (verified) |
| tests | `mvn"org.scalatest::scalatest:3.2.20"` | all modules | — |
| tests | `mvn"com.worxbend::tui-test:0.20.0"` | `uikit.test`, `tui.test` only | — |
| build | `com.goyeau::mill-scalafix::0.6.2`, `ch.epfl.scala:scalafix-interfaces:0.14.9` | lint | — |
| toolchain | scalafmt `3.11.5`; GraalVM `graalvm-community:25.0.2` | format; native image | — |

JDK modules used: `java.base`, `java.logging` (Paho), `java.xml` (3MF StAX), `java.desktop` (`desktop` module only).

Deliberately absent: any effect system, any logging framework, BouncyCastle, Netty, a keyring library, a YAML/TOML
parser, `picocli-codegen`, `picocli-shell-jline3` (the REPL question is the CLI doc's; if adopted it must exclude
`org.jline:jline` and add `jline-reader`/`jline-console`/`jline-builtins` `4.4.5`, research 05 §A3.8).

---

## 5. Domain model and contracts (compiled)

These files are the contract between all modules. They were compiled as shown, under the strict flags, formatted by
scalafmt and checked by scalafix. Paste them as the first commit of `core`; implementations follow in later commits.

### 5.1 `core/src/io/worxbend/bambu/core/model/Identity.scala`

```scala
package io.worxbend.bambu.core.model

/** Printer serial. Safe inside an MQTT topic: construction rejects wildcards, `/`, whitespace and control characters. */
opaque type Serial = String

object Serial:
  def parse(raw: String): Either[String, Serial] =
    val s = raw.trim
    if s.isEmpty || s.length > 32 then Left("serial must be 1..32 characters")
    else if !s.forall(c => (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) then
      Left("serial must be ASCII alphanumeric")
    else Right(s)

  extension (s: Serial)
    def value: String        = s
    def redacted: String     = s.take(3) + "*" * math.max(0, s.length - 3)
    def reportTopic: String  = s"device/$s/report"
    def requestTopic: String = s"device/$s/request"

/** LAN access code or any other credential. Never printed, never part of equality. */
final class Secret private (private val chars: Array[Char]):
  def reveal: String            = String(chars)
  def toCharArray: Array[Char]  = chars.clone()
  def length: Int               = chars.length
  override def toString: String = "Secret(***)"

object Secret:
  def of(raw: String): Secret = Secret(raw.toCharArray)

enum PrinterModel(val code: String, val label: String):
  case A1Mini             extends PrinterModel("N1", "Bambu Lab A1 mini")
  case A1                 extends PrinterModel("N2S", "Bambu Lab A1")
  case Other(raw: String) extends PrinterModel(raw, raw)

  /** `A1 mini`: nobody needs to be told who makes it. */
  def shortLabel: String = label.stripPrefix("Bambu Lab ")

  /** `A1 mini (N1)`: with what a sliced file calls it. */
  def labelWithCode: String = this match
    case Other(raw) => raw
    case known      => s"${known.shortLabel} (${known.code})"

  /** Neither has a chamber sensor, an auxiliary or chamber fan, or an Ethernet port, whatever the report says. */
  def isA1Family: Boolean = this == A1Mini || this == A1

object PrinterModel:
  def fromCode(code: String): PrinterModel = code match
    case "N1"  => A1Mini
    case "N2S" => A1
    case other => Other(other)

/** One entry of `info.get_version` -> `module[]`. `ota` carries the user-visible firmware version. */
final case class FirmwareModule(name: String, softwareVersion: String, hardwareVersion: String, productName: String)

final case class Identity(
    serial: Serial,
    model: PrinterModel,
    name: Option[String],
    firmware: Option[String],
    modules: Vector[FirmwareModule],
)

/** What this profile points at; everything a connector needs to open the three channels. */
final case class PrinterTarget(
    profile: String,
    host: String,
    serial: Serial,
    model: PrinterModel,
    accessCode: Secret,
    trust: TrustPolicy,
)

enum TrustPolicy:
  /** Bundled BBL CA chain + leaf CN == serial; learns an SPKI pin on first success. */
  case Ca

  /** Leaf SubjectPublicKeyInfo SHA-256 (lower-case hex, 64 chars) must match. */
  case Pin(spkiSha256: String)

  /** Accept anything. Loud warning on every run; discovery IP-follow disabled. */
  case Insecure
```

### 5.2 `core/src/io/worxbend/bambu/core/model/PrinterState.scala`

`Option` everywhere means "the printer has not told us"; the UI renders a placeholder, never a zero.

```scala
package io.worxbend.bambu.core.model

import io.worxbend.bambu.core.error.BambuError

import java.time.Instant

import scala.concurrent.duration.FiniteDuration

/** Session-level connection state. Not derived from the report; owned by the session loop. */
enum LinkState:
  case Disconnected
  case Connecting(attempt: Int)

  /** CONNACK 0 and SUBSCRIBE done; waiting for the first full report. */
  case Syncing
  case Online
  case Reconnecting(attempt: Int, nextAttemptAt: Instant, cause: String)

  /** Terminal until the user acts: bad access code, trust failure, serial mismatch. Never auto-retried. */
  case Failed(error: BambuError)
  case Closed

/** `gcode_state`. Unknown values are carried, never thrown. */
enum GcodeState:
  case Idle, Prepare, Slicing, Running, Pause, Finish, Failed, Init, Offline
  case Unknown(raw: String)

  /** A job owns the machine: motion G-code, calibration and new jobs are off limits. */
  def isBusy: Boolean = this match
    case Prepare | Slicing | Running | Pause => true
    case _                                   => false

  def isPrinting: Boolean = this == Running

enum StageKind:
  case Idle, Printing, Preparing, Heating, Calibrating, FilamentChange, Paused, Cooling, Other

/** `stg_cur` with its table entry. Never used alone to decide "printing": gate on [[GcodeState]]. */
final case class Stage(code: Int, label: String, kind: StageKind)

enum PrintType:
  case Idle, Local, Cloud, System
  case Unknown(raw: String)

enum JobPhase:
  case Preparing, Printing, Paused, Finished, Failed

  /** Nothing more comes of the job. */
  def isEnded: Boolean = this == Finished || this == Failed

final case class Job(
    /** `subtask_name`, else the base name of `gcode_file`. */
    name: String,
    /** The name may still change: it is the file name, or was not sent again since this job began. */
    nameIsFallback: Boolean,
    file: Option[String],
    printType: PrintType,
    phase: JobPhase,
    plate: Option[Int],
    /** 0..100. Forced to 0 while Preparing: the wire keeps the previous job's value there. */
    percent: Option[Int],
    preparePercent: Option[Int],
    layer: Option[Int],
    totalLayers: Option[Int],
    /** `mc_remaining_time` is minutes on the wire. */
    remaining: Option[FiniteDuration],
    startedAt: Option[Instant],
    /** When this process first observed the job; survives missing `gcode_start_time`. */
    observedSince: Instant,
    gcodeLine: Option[Long],
    skippedObjects: Vector[Int],
    subtaskId: Option[String],
):
  def eta(now: Instant): Option[Instant] = remaining.map(r => now.plusSeconds(r.toSeconds))

final case class Heater(current: Option[Double], target: Option[Double]):
  def isOn: Boolean      = target.exists(_ > 0.0)
  def isHeating: Boolean = (for c <- current; t <- target yield t > 0.0 && c < t - 2.0).getOrElse(false)

/** `chamber` is `None` on the A1 mini (no sensor; the wire reports a constant). */
final case class Temperatures(nozzle: Heater, bed: Heater, chamber: Option[Double])

/** Percent 0..100 in steps of 10 (wire: string 0..15). `None` = fan not fitted or not reported. */
final case class Fans(part: Option[Int], heatbreak: Option[Int], aux: Option[Int], chamber: Option[Int])

enum SpeedLevel(val wire: Int):
  case Silent    extends SpeedLevel(1)
  case Standard  extends SpeedLevel(2)
  case Sport     extends SpeedLevel(3)
  case Ludicrous extends SpeedLevel(4)

final case class Speed(level: Option[SpeedLevel], magnitudePercent: Option[Int])

enum LightMode:
  case On, Off, Flashing

final case class Lights(chamber: Option[LightMode])

final case class CameraSettings(recording: Option[Boolean], timelapse: Option[Boolean], resolution: Option[String])

final case class Network(wifiSignalDbm: Option[Int], ip: Option[String], wired: Option[Boolean])

enum SdCard:
  case Absent, Normal, Abnormal, ReadOnly

final case class Nozzle(diameterMm: Option[Double], kind: Option[String])

/** `home_flag`, read as unsigned 32 bit. */
final case class HomeFlags(raw: Long):
  private def bit(n: Int): Boolean = ((raw >> n) & 1L) == 1L
  def xHomed: Boolean              = bit(0)
  def yHomed: Boolean              = bit(1)
  def zHomed: Boolean              = bit(2)
  def allHomed: Boolean            = (raw & 0x7L) == 0x7L
  def withoutHome: HomeFlags       = HomeFlags(raw & ~0x7L)
  def autoRecovery: Boolean        = bit(4)
  def recording: Boolean           = bit(5)
  def autoRefill: Boolean          = bit(10)
  def soundAllowed: Boolean        = bit(17)
  def tangleDetected: Boolean      = bit(20)
  def sdCard: SdCard               = ((raw >> 8) & 0x3L).toInt match
    case 0 => SdCard.Absent
    case 1 => SdCard.Normal
    case 2 => SdCard.Abnormal
    case _ => SdCard.ReadOnly

/** Whether the printer will accept unsigned control commands. */
enum ControlAuth:
  /** Developer Mode on, or firmware older than Authorization Control (a full frame with neither `fun` nor `flag3`). */
  case Open

  /** `fun` bit 29 (or `flag3 & 0x10`): `print.*` commands are rejected with err_code 84033543. */
  case SignatureRequired

  /** Only before the first full frame of a connection (bounded by `firstReportTimeout`). Guarded commands wait. */
  case Unknown

/** Capability bitfields, kept from the last full frame. */
final case class Capabilities(fun: Option[Long], fun2: Option[Long], flag3: Option[Long]):
  private def funBit(n: Int): Boolean    = fun.exists(f => ((f >> n) & 1L) == 1L)
  def signatureRequired: Option[Boolean] = fun.map(_ => funBit(29)).orElse(flag3.map(f => (f & 0x10L) != 0L))
  def bedTempCommand: Boolean            = funBit(39)
  def skipObjects: Boolean               = funBit(49)

  /**
   * Decision taken on every full frame: `fun` decides when present, else `flag3`, else the firmware predates
   * Authorization Control and control is open. Never yields [[ControlAuth.Unknown]].
   */
  def controlAuthOnFullFrame: ControlAuth =
    if signatureRequired.contains(true) then ControlAuth.SignatureRequired else ControlAuth.Open

final case class FirmwareUpdate(status: Option[String], updateAvailable: Option[Boolean], progressPercent: Option[Int])

/** How much of the report has been seen. The UI renders placeholders, never zeros, while `complete` is false. */
final case class Freshness(
    complete: Boolean,
    lastFullAt: Option[Instant],
    lastMessageAt: Option[Instant],
    messages: Long,
):
  def age(now: Instant): Option[FiniteDuration] =
    lastMessageAt.map(t => FiniteDuration(math.max(0L, now.toEpochMilli - t.toEpochMilli), "ms"))

/** Immutable projection of the merged report document. One value per accepted message. */
final case class PrinterState(
    identity: Identity,
    link: LinkState,
    freshness: Freshness,
    gcodeState: GcodeState,
    stage: Option[Stage],
    job: Option[Job],
    temperatures: Temperatures,
    fans: Fans,
    speed: Speed,
    ams: Ams,
    lights: Lights,
    camera: CameraSettings,
    network: Network,
    sdCard: Option[SdCard],
    nozzle: Nozzle,
    hms: Vector[HmsError],
    printError: Option[PrintError],
    homeFlags: Option[HomeFlags],
    control: ControlAuth,
    capabilities: Capabilities,
    firmwareUpdate: FirmwareUpdate,
    /** Whatever `xcam` keys the printer reports; rendered as-is. */
    xcam: Map[String, Boolean],
):
  def isOnline: Boolean              = link == LinkState.Online
  def canControl: Boolean            = isOnline && control == ControlAuth.Open
  def activeErrors: Vector[HmsError] = hms.filterNot(_.isRoutine)

object PrinterState:
  /** A printer that has not said anything yet. */
  def unknown(target: PrinterTarget): PrinterState =
    empty(Identity(target.serial, target.model, name = None, firmware = None, modules = Vector.empty))

  def empty(identity: Identity): PrinterState = PrinterState(
    identity = identity,
    link = LinkState.Disconnected,
    freshness = Freshness(complete = false, None, None, 0L),
    gcodeState = GcodeState.Unknown(""),
    stage = None,
    job = None,
    temperatures = Temperatures(Heater(None, None), Heater(None, None), None),
    fans = Fans(None, None, None, None),
    speed = Speed(None, None),
    ams = Ams.empty,
    lights = Lights(None),
    camera = CameraSettings(None, None, None),
    network = Network(None, None, None),
    sdCard = None,
    nozzle = Nozzle(None, None),
    hms = Vector.empty,
    printError = None,
    homeFlags = None,
    control = ControlAuth.Unknown,
    capabilities = Capabilities(None, None, None),
    firmwareUpdate = FirmwareUpdate(None, None, None),
    xcam = Map.empty,
  )
```

### 5.3 `core/src/io/worxbend/bambu/core/model/Ams.scala`

```scala
package io.worxbend.bambu.core.model

/**
 * A filament source. Wire form is the "global tray index": `unit * 4 + slot`, 254 external, 255 none. The units of the
 * single-slot AMS HT are numbered from 128, and their number is the index.
 */
enum TrayRef:
  case NoTray
  case External
  case Slot(unit: Int, slot: Int)

  def globalIndex: Int = this match
    case NoTray                                   => 255
    case External                                 => 254
    case Slot(unit, _) if unit >= TrayRef.FirstHt => unit
    case Slot(unit, slot)                         => unit * 4 + slot

object TrayRef:
  private val FirstHt = 128
  private val LastHt  = 135

  def fromGlobal(index: Int): TrayRef = index match
    case 255                              => NoTray
    case 254                              => External
    case i if i >= 0 && i < FirstHt       => Slot(i / 4, i % 4)
    case i if i >= FirstHt && i <= LastHt => Slot(i, 0)
    case _                                => NoTray

final case class Rgba(r: Int, g: Int, b: Int, a: Int):
  def hex: String = String.format(java.util.Locale.ROOT, "#%02X%02X%02X", r, g, b)

object Rgba:
  /** Wire form `RRGGBBAA`. */
  def parse(raw: String): Option[Rgba] =
    val s = raw.stripPrefix("#")
    if s.length != 8 && s.length != 6 then None
    else
      scala.util
        .Try:
          val v = s.grouped(2).map(Integer.parseInt(_, 16)).toVector
          Rgba(v(0), v(1), v(2), if v.length == 4 then v(3) else 255)
        .toOption

final case class Tray(
    ref: TrayRef,
    /** False for an empty slot (`{"id":"N"}` only). */
    loaded: Boolean,
    material: Option[String],
    brand: Option[String],
    color: Option[Rgba],
    extraColors: Vector[Rgba],
    /** `tray_info_idx`, e.g. `GFA00`. */
    filamentId: Option[String],
    /** -1 on the wire means unknown and maps to `None`. */
    remainPercent: Option[Int],
    nozzleTempMin: Option[Int],
    nozzleTempMax: Option[Int],
    /** `tray_uuid` is not all zeros. */
    rfidTagged: Boolean,
    pressureAdvanceK: Option[Double],
)

enum AmsKind:
  case Lite, Standard, Pro2, Ht
  case Unknown(hardware: String)

final case class AmsUnit(
    id: Int,
    kind: AmsKind,
    humidityIndex: Option[Int],
    humidityPercent: Option[Int],
    temperature: Option[Double],
    trays: Vector[Tray],
)

enum FilamentStep:
  case HeatingNozzle, Cutting, PullingBack, PushingNew, Purging, CheckingPosition
  case Other(code: Int)

/** Decoded `ams_status`: high byte main state, low byte step. */
enum AmsActivity:
  case Idle, RfidIdentifying, Assist, Calibrating, SelfCheck, Debug
  case FilamentChange(step: FilamentStep)
  case Unknown(raw: Int)

final case class Ams(
    units: Vector[AmsUnit],
    /** `vt_tray` / `vir_slot`: the only source on an A1 mini without AMS. */
    external: Option[Tray],
    active: TrayRef,
    target: TrayRef,
    activity: AmsActivity,
    /** `hw_switch_state != 0`. */
    filamentAtToolhead: Option[Boolean],
):
  def tray(ref: TrayRef): Option[Tray] = ref match
    case TrayRef.External         => external
    case TrayRef.Slot(unit, slot) => units.find(_.id == unit).flatMap(_.trays.lift(slot))
    case TrayRef.NoTray           => None

object Ams:
  val empty: Ams = Ams(Vector.empty, None, TrayRef.NoTray, TrayRef.NoTray, AmsActivity.Idle, None)
```

### 5.4 `core/src/io/worxbend/bambu/core/model/Hms.scala`

```scala
package io.worxbend.bambu.core.model

import java.util.Locale

enum HmsSeverity:
  case Fatal, Serious, Common, Info
  case Unknown(level: Int)

enum HmsModule:
  case MotionController, Mainboard, Ams, Toolhead, Xcam
  case Unknown(id: Int)

/** One `hms[]` entry. `text` comes from the bundled table (A1MINI first, then generic), `None` when unknown. */
final case class HmsError(attr: Long, code: Long, text: Option[String]):
  private def h(v: Long): String = String.format(Locale.ROOT, "%04X", java.lang.Long.valueOf(v & 0xffffL))

  /** `0300_0100_0001_0007` */
  def id: String = s"${h(attr >> 16)}_${h(attr)}_${h(code >> 16)}_${h(code)}"

  def severity: HmsSeverity = ((code >> 16) & 0xffffL).toInt match
    case 1 => HmsSeverity.Fatal
    case 2 => HmsSeverity.Serious
    case 3 => HmsSeverity.Common
    case 4 => HmsSeverity.Info
    case n => HmsSeverity.Unknown(n)

  def module: HmsModule = ((attr >> 24) & 0xffL).toInt match
    case 0x03 => HmsModule.MotionController
    case 0x05 => HmsModule.Mainboard
    case 0x07 => HmsModule.Ams
    case 0x08 => HmsModule.Toolhead
    case 0x0c => HmsModule.Xcam
    case n    => HmsModule.Unknown(n)

  /** `0C00_0300_0003_000B` ("inspecting first layer") is progress, not a fault. */
  def isRoutine: Boolean = id == "0C00_0300_0003_000B"

  def wikiUrl: String = s"https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/$id"

/** `print_error`, 0 = none (mapped to `None` before it gets here). */
final case class PrintError(code: Long, text: Option[String]):
  /** `0700_8006` */
  def id: String =
    val hex = String.format(Locale.ROOT, "%08X", java.lang.Long.valueOf(code & 0xffffffffL))
    s"${hex.take(4)}_${hex.drop(4)}"

  /** Printer waits for Retry/Continue after an external-spool load. */
  def awaitsFilamentConfirm: Boolean = code == 0x07ff8007L || code == 0x07fe8007L
```

### 5.5 `core/src/io/worxbend/bambu/core/command/Command.scala`

```scala
package io.worxbend.bambu.core.command

import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.FilamentMapping

import scala.concurrent.duration.FiniteDuration

enum Axis:
  case X, Y, Z

enum Fan(val gcodeIndex: Int):
  case Part    extends Fan(1)
  case Aux     extends Fan(2)
  case Chamber extends Fan(3)

/** `ams_control.param` */
enum FilamentAction(val wire: String):
  case Retry    extends FilamentAction("resume")
  case Continue extends FilamentAction("done")
  case Pause    extends FilamentAction("pause")
  case Reset    extends FilamentAction("reset")
  case Abort    extends FilamentAction("abort")

/** `calibration.option` bits. */
enum CalibrationStep(val bit: Int):
  case BedLeveling extends CalibrationStep(1)
  case Vibration   extends CalibrationStep(2)
  case MotorNoise  extends CalibrationStep(3)

/** `print_option` keys; one key per message. */
enum PrintOption(val wire: String):
  case AutoRecovery   extends PrintOption("auto_recovery")
  case AirPrintDetect extends PrintOption("air_print_detect")
  case TangleDetect   extends PrintOption("filament_tangle_detect")
  case NozzleBlob     extends PrintOption("nozzle_blob_detect")
  case Sound          extends PrintOption("sound_enable")
  case AutoRefill     extends PrintOption("auto_switch_filament")

enum BedType(val wire: String):
  case Auto     extends BedType("auto")
  case Cool     extends BedType("cool_plate")
  case Eng      extends BedType("eng_plate")
  case Hot      extends BedType("hot_plate")
  case Textured extends BedType("textured_plate")

enum NozzleKind(val wire: String):
  case StainlessSteel extends NozzleKind("stainless_steel")
  case HardenedSteel  extends NozzleKind("hardened_steel")

/** Path on the printer's SD card as seen over FTP: absolute, normalised, no CR/LF, no `..`. */
opaque type RemotePath = String

object RemotePath:

  val Root: RemotePath = "/"

  def parse(raw: String): Either[String, RemotePath] =
    if raw.exists(c => c == '\r' || c == '\n' || c == '\u0000') then Left("path contains control characters")
    else
      val parts = raw.split('/').toVector.filter(p => p.nonEmpty && p != ".")
      if parts.contains("..") then Left("path must not contain '..'")
      else Right(parts.mkString("/", "/", ""))

  extension (p: RemotePath)
    def value: String = p
    def name: String  = p.substring(p.lastIndexOf('/') + 1)

    /** `/` is its own. */
    def parent: RemotePath = if p.lastIndexOf('/') <= 0 then "/" else p.substring(0, p.lastIndexOf('/'))

    /** `project_file.url` for A1 / A1 mini / P1 / X1. */
    def sdcardUrl: String = s"file:///sdcard$p"

    /** Fallback form used by newer models; tried only on explicit request. */
    def ftpUrl: String = s"ftp://$p"

/** Everything `project_file` needs. Built from a parsed 3MF plus the user's choices. */
final case class ProjectFile(
    path: RemotePath,
    /** 1-based plate index; becomes `Metadata/plate_<n>.gcode`. */
    plate: Int,
    subtaskName: String,
    /** Becomes `use_ams` and `ams_mapping`. The guard compares it with what the printer has loaded. */
    filaments: FilamentMapping,
    bedType: BedType,
    bedLeveling: Boolean,
    flowCalibration: Boolean,
    vibrationCalibration: Boolean,
    timelapse: Boolean,
    skipObjects: Vector[Int],
    /** `printer_model_id` of the 3MF (`N1`), `None` when it names none. For the guard, never sent. */
    slicedFor: Option[String],
    /** The nozzle diameters the 3MF was sliced for, empty when it names none. For the guard, never sent. */
    slicedForNozzles: Vector[Double],
)

final case class FilamentSetting(
    filamentId: String,
    material: String,
    colorRgba: String,
    nozzleTempMin: Int,
    nozzleTempMax: Int,
)

/** Every operation the tool can ask of the printer. The wire JSON is produced only by `CommandEncoder`. */
sealed trait Command extends Product, Serializable

object Command:
  // ---- queries: never guarded, allowed in monitor-only mode
  case object PushAll      extends Command
  case object GetVersion   extends Command
  case object StartPushing extends Command

  // ---- job
  case object Pause                                 extends Command
  case object Resume                                extends Command
  case object Stop                                  extends Command
  final case class SetSpeed(level: SpeedLevel)      extends Command
  final case class SkipObjects(ids: Vector[Int])    extends Command
  final case class StartProject(file: ProjectFile)  extends Command
  final case class StartGcodeFile(path: RemotePath) extends Command

  // ---- hardware
  final case class SetLight(mode: LightMode)                       extends Command
  final case class SetNozzleTemp(celsius: Int)                     extends Command
  final case class SetBedTemp(celsius: Int)                        extends Command
  case object Cooldown                                             extends Command
  final case class SetFan(fan: Fan, percent: Int)                  extends Command
  final case class Home(axes: Set[Axis])                           extends Command
  final case class Jog(axis: Axis, millimetres: Double, feed: Int) extends Command
  final case class Extrude(millimetres: Double, feed: Int)         extends Command
  case object MotorsOff                                            extends Command

  // ---- filament
  final case class LoadFilament(tray: TrayRef, nozzleTemp: Int)             extends Command
  final case class UnloadFilament(nozzleTemp: Int)                          extends Command
  final case class Filament(action: FilamentAction)                         extends Command
  final case class SetTrayFilament(tray: TrayRef, setting: FilamentSetting) extends Command
  final case class ReadRfid(tray: TrayRef.Slot)                             extends Command

  // ---- calibration and options
  final case class Calibrate(steps: Set[CalibrationStep])                        extends Command
  final case class SetPrintOption(option: PrintOption, enabled: Boolean)         extends Command
  final case class SetXcam(module: String, enabled: Boolean, haltPrint: Boolean) extends Command
  final case class SetRecording(enabled: Boolean)                                extends Command
  final case class SetTimelapse(enabled: Boolean)                                extends Command
  final case class SetNozzle(diameterMm: Double, kind: NozzleKind)               extends Command

  // ---- escape hatches: classified line by line / key by key before they pass the guard
  final case class RawGcode(lines: Vector[String]) extends Command
  final case class RawJson(payload: ujson.Obj)     extends Command

/** How much ceremony a command needs. One enum for core, CLI and TUI; the catalog in 7.4 assigns it. */
enum Tier:
  /** Reads, light, speed, pause, cool-down. Runs without ceremony, with or without a terminal. */
  case Safe

  /**
   * Changes machine state but is recoverable. Runs; yes/no only when the command's caution condition holds
   * (default: a job is active).
   */
  case Caution

  /** Heats, homes, starts or deletes. Always a yes/no (or checklist) confirmation stating the consequence. */
  case Confirm

  /** Irreversible or unguarded (stop, raw JSON, unsafe G-code, anything sent with `force`). The user types a word. */
  case Typed

/** State the printer must be in. Checked against a fresh snapshot by the guard. */
enum Readiness:
  case Always
  case NotBusy
  case JobActive
  case JobPaused
  case JobRunning

/** How completion is established. */
enum AckMode:
  /** Reply with the same `sequence_id` carries `result`. */
  case Reply

  /** No reliable reply: success = the state predicate of the command turns true. */
  case Observe

  /** Reply first, then the state predicate (commands that are accepted long before they take effect). */
  case ReplyThenObserve

  /** Nothing to wait for (`pushall` answers with a status frame). */
  case NoWait

final case class CommandMeta(
    /** Top-level key of the request object: print, system, camera, xcam, pushing, info. */
    wireClass: String,
    tier: Tier,
    readiness: Readiness,
    /** False for the commands that work with Authorization Control active (queries, `ledctrl`). */
    needsDeveloperMode: Boolean,
    qos: Int,
    ack: AckMode,
    /** How long to wait for the reply, or for the state in mode `Observe`. Zero for `NoWait`. */
    timeout: FiniteDuration,
    /** How much longer to wait for the state after the reply. Zero unless `ReplyThenObserve`. */
    observeTimeout: FiniteDuration,
)

/** Exactly one request object, ready to publish. A command may encode to several (e.g. filament + K reset). */
final case class WirePayload(sequenceId: String, wireClass: String, body: ujson.Obj, qos: Int):
  def json: ujson.Obj = ujson.Obj(wireClass -> body)

final case class CommandReply(
    sequenceId: String,
    command: String,
    result: String,
    reason: String,
    errCode: Option[Long],
    /** From publishing the request to this reply. `None` when no request was waiting for it. */
    latency: Option[FiniteDuration] = None,
):
  def isSuccess: Boolean = result.equalsIgnoreCase("success")

enum CommandOutcome:
  /** Printer replied `result: success`. */
  case Acknowledged(reply: CommandReply)

  /** The expected state change was seen (with or without a reply). */
  case Confirmed(reply: Option[CommandReply])

  /** Published, but neither reply nor state change arrived in time. Not an error: several commands never reply. */
  case Unconfirmed(waited: FiniteDuration)

  /** `--dry-run`: what would have been published. Nothing was sent. */
  case DryRun(payloads: Vector[WirePayload])
```

### 5.6 `core/src/io/worxbend/bambu/core/event/PrinterEvent.scala` and `EventHub.scala`

```scala
package io.worxbend.bambu.core.event

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.*

import java.time.Instant

/** Coarse "what changed", so a consumer can skip work: the TUI repaints panels, `--watch --field` filters. */
enum Section:
  case Link, Job, Stage, Temperatures, Fans, Speed, Ams, Lights, Camera, Network, Storage, Hms, Control, Firmware, Other

enum TransferKind:
  case Upload, Download

sealed trait PrinterEvent extends Product, Serializable:
  def at: Instant

object PrinterEvent:
  // ---- state (conflated per subscriber: only the newest is kept)
  final case class StateUpdated(at: Instant, state: PrinterState, changed: Set[Section], full: Boolean)
      extends PrinterEvent

  // ---- discrete transitions (queued in order; never conflated)
  final case class LinkChanged(at: Instant, from: LinkState, to: LinkState)            extends PrinterEvent
  final case class GcodeStateChanged(at: Instant, from: GcodeState, to: GcodeState)    extends PrinterEvent
  final case class StageChanged(at: Instant, from: Option[Stage], to: Stage)           extends PrinterEvent
  final case class JobStarted(at: Instant, job: Job)                                   extends PrinterEvent
  final case class LayerChanged(at: Instant, layer: Int, total: Option[Int])           extends PrinterEvent
  final case class JobPaused(at: Instant, job: Job, stage: Option[Stage])              extends PrinterEvent
  final case class JobResumed(at: Instant, job: Job)                                   extends PrinterEvent
  final case class JobEnded(at: Instant, job: Job, phase: JobPhase)                    extends PrinterEvent
  final case class HmsRaised(at: Instant, error: HmsError)                             extends PrinterEvent
  final case class HmsCleared(at: Instant, error: HmsError)                            extends PrinterEvent
  final case class PrintErrorRaised(at: Instant, error: PrintError)                    extends PrinterEvent
  final case class FilamentActivity(at: Instant, activity: AmsActivity, tray: TrayRef) extends PrinterEvent
  final case class ControlAuthChanged(at: Instant, from: ControlAuth, to: ControlAuth) extends PrinterEvent

  // ---- our own actions (feeds the TUI command log and `-v` output)
  final case class CommandSent(at: Instant, command: Command, payloads: Vector[WirePayload]) extends PrinterEvent
  final case class CommandFinished(at: Instant, command: Command, result: Either[BambuError, CommandOutcome])
      extends PrinterEvent
  final case class TransferProgress(
      at: Instant,
      kind: TransferKind,
      path: String,
      bytes: Long,
      total: Option[Long],
      done: Boolean,
  ) extends PrinterEvent

  // ---- diagnostics
  /** `mc_print.push_info` log line from the printer. */
  final case class PrinterLog(at: Instant, line: String) extends PrinterEvent

  /** This subscriber was too slow; `dropped` discrete events were discarded. State is still current. */
  final case class Lagged(at: Instant, dropped: Int) extends PrinterEvent
```

```scala
package io.worxbend.bambu.core.event

import io.worxbend.bambu.core.model.PrinterState

import scala.concurrent.duration.FiniteDuration

trait Subscription extends AutoCloseable:
  /** Non-blocking. The TUI drains with this from `onTick` / a coalesced render-thread hop. */
  def poll(): Option[PrinterEvent]

  /** Up to `max` queued events, oldest first; a pending `StateUpdated` is always last. */
  def drain(max: Int): Vector[PrinterEvent]

  /**
   * Blocks the calling (virtual) thread. `None` on timeout, after `close()`, and at once when the
   * session has ended and everything was read. CLI `watch` / `wait` use this.
   */
  def take(timeout: FiniteDuration): Option[PrinterEvent]

  /**
   * Called on the publisher's thread each time the mailbox goes from empty to non-empty, and at once if events are
   * already waiting. Must not block. Whoever was woken reads until the mailbox is empty: there is no second call before.
   */
  def onAvailable(wake: () => Unit): Unit

trait EventHub:
  /** Latest state; safe from any thread. */
  def state: PrinterState

  /** A new subscriber first receives `LinkChanged` + `StateUpdated(full = true)` for the current state. */
  def subscribe(capacity: Int = 1024): Subscription
```

### 5.7 `core/src/io/worxbend/bambu/core/error/BambuError.scala`

```scala
package io.worxbend.bambu.core.error

import scala.concurrent.duration.FiniteDuration

/** Coarse category. The CLI maps it to a process exit code; the TUI maps it to a toast level and a recovery action. */
enum ErrorKind(val exitCode: Int):
  case Internal     extends ErrorKind(1)
  case Usage        extends ErrorKind(2)
  case Config       extends ErrorKind(3)
  case Unreachable  extends ErrorKind(4)
  case Auth         extends ErrorKind(5)
  case Rejected     extends ErrorKind(6)
  case NotConfirmed extends ErrorKind(7)
  case JobFailed    extends ErrorKind(8)

  /** Authorization Control is active (Developer Mode off): the command was not sent, or came back with 84033543. */
  case DeveloperMode extends ErrorKind(9)

  /** The model, firmware or build lacks the capability (aux fan on an A1 mini, JPEG decoding in the native binary). */
  case Unsupported extends ErrorKind(10)

  /** Chain not trusted, `CN != serial`, or pin mismatch. Never retried automatically. */
  case TlsTrust extends ErrorKind(11)

  /** A multi-target operation finished with some failures (`files rm a b c`). */
  case Partial extends ErrorKind(12)

  /** A user-set deadline (`--timeout`, `wait --deadline`) passed while still connected. Same number as timeout(1). */
  case Deadline    extends ErrorKind(124)
  case Interrupted extends ErrorKind(130)

enum Channel(val label: String):
  case Mqtt      extends Channel("MQTT")
  case Ftps      extends Channel("FTPS")
  case Camera    extends Channel("camera")
  case Discovery extends Channel("discovery")

/** What is wrong with the certificate of a printer. */
enum TrustProblem:

  /** No authority of Bambu Lab stands behind it, or it is out of date. */
  case UnknownIssuer

  /** It is genuine, but names another serial number. */
  case OtherDevice

  /** Its key is not the one that is pinned. */
  case KeyChanged

/** Why a command was refused locally, before anything was published. */
enum GuardViolation:
  case DeveloperModeOff
  case PrinterBusy(state: String)
  case NothingToControl(state: String)
  case ColdExtrusion(nozzle: Double, minimum: Double)
  case OverLimit(what: String, requested: Double, limit: Double)
  case BlockedGcode(line: String, reason: String)
  case StaleState(age: FiniteDuration)
  case NotOnline
  case SdCardMissing
  case WrongPrinterModel(expected: String, actual: String)

  /** Diameters in millimetres. `installed` is what the printer reports, `slicedFor` is empty when the file has none. */
  case WrongNozzle(installed: Option[Double], slicedFor: Vector[Double])

  /** A spool holds another material than the file was sliced for. `why` names both. */
  case WrongFilament(why: String)

  /** A place no longer holds the filament that the user has agreed to. `why` names it. */
  case FilamentChanged(why: String)
  case FileInUse(path: String)

  /** A jog was asked for an axis whose `home_flag` bit is clear (`axes` = the unhomed letters, e.g. "XY"). */
  case NotHomed(axes: String)

sealed trait BambuError extends Product, Serializable:
  def kind: ErrorKind
  def message: String

  /** One actionable sentence, shown under the message. */
  def hint: Option[String] = None

object BambuError:
  // ---- command line
  /** Something about the arguments that shows only once the command runs, such as an unknown `--field`. */
  final case class WrongUsage(message: String, override val hint: Option[String] = None) extends BambuError:
    def kind = ErrorKind.Usage

  // ---- configuration
  final case class ConfigInvalid(source: String, detail: String) extends BambuError:
    def kind    = ErrorKind.Config
    def message = s"invalid configuration in $source: $detail"

  /** An empty name means that nothing selected a profile. */
  final case class ProfileNotFound(name: String, known: Vector[String]) extends BambuError:
    def kind          = ErrorKind.Config
    def message       =
      if name.nonEmpty then s"no printer profile named '$name'"
      else if known.isEmpty then "no printer configured"
      else "no printer selected"
    override def hint = Some(if known.isEmpty then "run: bambu setup" else s"known: ${known.mkString(", ")}")
  final case class SecretUnavailable(source: String, detail: String, override val hint: Option[String] = None)
      extends BambuError:
    def kind    = ErrorKind.Config
    def message = s"access code not available from $source: $detail"
  final case class InsecurePermissions(path: String, mode: String)      extends BambuError:
    def kind          = ErrorKind.Config
    def message       = s"$path is readable by others ($mode)"
    override def hint = Some(s"chmod 600 $path")

  // ---- transport
  final case class Unreachable(channel: Channel, endpoint: String, detail: String) extends BambuError:
    def kind    = ErrorKind.Unreachable
    def message = s"cannot reach $endpoint: $detail"
  final case class Timeout(operation: String, after: FiniteDuration)               extends BambuError:
    def kind    = ErrorKind.Unreachable
    def message = s"$operation timed out after ${after.toMillis} ms"
  final case class ConnectionLost(channel: Channel, detail: String)                extends BambuError:
    def kind    = ErrorKind.Unreachable
    def message = s"${channel.label} connection lost: $detail"
  final case class Busy(channel: Channel, detail: String)                          extends BambuError:
    def kind          = ErrorKind.Unreachable
    def message       = s"the printer refused the connection: $detail"
    override def hint = Some("close other LAN clients (Bambu Studio, Home Assistant) and retry")

  /** The FTPS server takes only data connections that resume the TLS session of the control connection. */
  final case class DataChannelRefused(reply: String) extends BambuError:
    def kind          = ErrorKind.Unreachable
    def message       = s"data channel TLS was refused (session reuse): $reply"
    override def hint = Some("please report this with 'bambu doctor --ftp --json'")

  // ---- authentication and trust
  final case class AuthRejected(channel: Channel) extends BambuError:
    def kind          = ErrorKind.Auth
    def message       = "the printer rejected the access code or the serial number"
    override def hint =
      Some("re-read the access code on the printer screen (Settings > WLAN); it changes when LAN Only is toggled")

  /**
   * Nothing was sent: the certificate is checked before the access code goes out.
   *
   * @param presentedSpkiSha256
   *   the key that was shown, in the form of `TrustPolicy.Pin`
   * @param certificate
   *   subject and issuer of the certificate that was shown
   */
  final case class TrustRejected(
      detail: String,
      presentedSpkiSha256: Option[String],
      problem: TrustProblem = TrustProblem.UnknownIssuer,
      certificate: Option[String] = None,
  ) extends BambuError:
    def kind    = ErrorKind.TlsTrust
    def message = s"TLS certificate not trusted: $detail"
  final case class SerialMismatch(expected: String, actual: String) extends BambuError:
    def kind    = ErrorKind.Auth
    def message = s"connected printer reports serial $actual, profile expects $expected"

  // ---- refused commands
  final case class Denied(violation: GuardViolation, command: String)                      extends BambuError:
    def kind    = violation match
      case GuardViolation.DeveloperModeOff => ErrorKind.DeveloperMode
      case _                               => ErrorKind.Rejected
    def message = s"$command refused: $violation"
  final case class CommandRejected(command: String, reason: String, errCode: Option[Long]) extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"printer rejected $command: $reason${errCode.fold("")(c => s" (err_code $c)")}"
  final case class Throttled(what: String, retryIn: FiniteDuration)                        extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"$what is rate limited; retry in ${retryIn.toSeconds} s"
  final case class Unsupported(feature: String, why: String)                               extends BambuError:
    def kind    = ErrorKind.Unsupported
    def message = s"$feature is not available: $why"

  /** A Caution/Confirm/Typed command was published but neither its reply nor its state change arrived (7.4). */
  final case class NotConfirmedByPrinter(command: String, waited: FiniteDuration) extends BambuError:
    def kind          = ErrorKind.Unreachable
    def message       = s"$command was sent but the printer did not confirm it within ${waited.toMillis} ms"
    override def hint = Some("check the printer; run: bambu status")

  // ---- confirmation
  final case class ConfirmationRequired(action: String) extends BambuError:
    def kind          = ErrorKind.NotConfirmed
    def message       = s"$action needs confirmation"
    override def hint = Some("pass --yes, or run in a terminal")

  /** An option that asks a question was given where nobody can answer it. */
  final case class TerminalRequired(what: String) extends BambuError:
    def kind          = ErrorKind.NotConfirmed
    def message       = s"$what needs a terminal"
    override def hint = Some("run it in a terminal, or use --access-code-stdin or --access-code-file")
  case object ConfirmationDeclined                extends BambuError:
    def kind    = ErrorKind.NotConfirmed
    def message = "cancelled"

  // ---- files, protocol, bugs
  final case class FileFailure(path: String, detail: String, replyCode: Option[Int]) extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"$path: $detail${replyCode.fold("")(c => s" (FTP $c)")}"

  /** A local file that no printer can start: it is not sliced, or lacks the plate that was asked for. */
  final case class NotPrintable(file: String, why: String, override val hint: Option[String] = None) extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"$file $why"

  final case class ProtocolViolation(channel: Channel, detail: String)        extends BambuError:
    def kind    = ErrorKind.Internal
    def message = s"${channel.label}: unexpected data from printer: $detail"
  final case class JobEnded(name: String, outcome: String)                    extends BambuError:
    def kind    = ErrorKind.JobFailed
    def message = s"job '$name' ended: $outcome"
  final case class DeadlineExceeded(operation: String, after: FiniteDuration) extends BambuError:
    def kind    = ErrorKind.Deadline
    def message = s"$operation did not finish within ${after.toSeconds} s"
  final case class PartialFailure(succeeded: Int, failed: Vector[String])     extends BambuError:
    def kind    = ErrorKind.Partial
    def message = s"$succeeded succeeded, ${failed.size} failed: ${failed.mkString(", ")}"
  final case class Unexpected(where: String, cause: Throwable)                extends BambuError:
    def kind    = ErrorKind.Internal
    def message = s"internal error in $where: ${cause.getClass.getSimpleName}: ${cause.getMessage}"
```

### 5.8 `core/src/io/worxbend/bambu/core/port/Ports.scala`

```scala
package io.worxbend.bambu.core.port

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget

import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

import scala.concurrent.duration.FiniteDuration

type Result[A] = Either[BambuError, A]

/** Minimal MQTT 3.1.1 surface. Implementations: Paho (protocol), in-memory (sim). Callbacks run on a foreign thread. */
trait MqttPort extends AutoCloseable:
  def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit]
  def subscribe(topic: String, qos: Int): Result[Unit]
  def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit]
  def onMessage(handler: (String, Array[Byte]) => Unit): Unit
  def onConnectionLost(handler: BambuError => Unit): Unit
  def isConnected: Boolean

final case class RemoteEntry(
    path: RemotePath,
    directory: Boolean,
    size: Long,
    modified: Option[Instant],
    /** False when only the day of `modified` is known, as in a listing of files older than half a year. */
    timeKnown: Boolean = true,
)

type Progress = (Long, Option[Long]) => Unit

/** SD-card access. One operation at a time; implementations serialise callers. */
trait FileStore extends AutoCloseable:
  def list(dir: RemotePath): Result[Vector[RemoteEntry]]
  def size(path: RemotePath): Result[Option[Long]]
  def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long]
  def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit]
  def delete(path: RemotePath): Result[Unit]
  def makeDirectory(path: RemotePath): Result[Unit]

/** Decoded pixels, row-major, one `0xAARRGGBB` int per pixel. Plain arrays so `core` needs no image library. */
final case class RawImage(width: Int, height: Int, argb: Array[Int])

/**
 * `jpeg` is what the printer sent (always present; `camera snapshot` writes it untouched). `rgba` is filled by
 * sources that already hold pixels (the simulator), so the TUI can show them without a `JpegDecoder`.
 */
final case class CameraFrame(jpeg: Array[Byte], receivedAt: Instant, sequence: Long, rgba: Option[RawImage] = None)

/** Latest-wins frame source. At most one live stream per process. */
trait CameraStream extends AutoCloseable:
  def latest: Option[CameraFrame]
  def onFrame(wake: () => Unit): Unit
  def failure: Option[BambuError]

trait CameraSource:
  def open(): Result[CameraStream]
  def snapshot(timeout: FiniteDuration): Result[CameraFrame]

final case class Announcement(
    serial: String,
    host: String,
    modelCode: Option[String],
    name: Option[String],
    rssiDbm: Option[Int],
    connectMode: Option[String],
    bindState: Option[String],
    firmware: Option[String],
    headers: Map[String, String],
    senderMatchesLocation: Boolean,
    seenAt: Instant,
)

trait Discovery:
  /** Passive listen on UDP 2021 + 1990 for `window`. Never transmits. */
  def listen(window: FiniteDuration, onAnnouncement: Announcement => Unit): Result[Vector[Announcement]]

trait Clock:
  def now(): Instant
  def nanoTime(): Long

/** Opens the channels for one printer. Real implementation in `protocol`, fake in `sim`; chosen once in `app`. */
trait PrinterConnector:
  def mqtt(target: PrinterTarget): Result[MqttPort]
  def files(target: PrinterTarget): Result[FileStore]
  def camera(target: PrinterTarget): CameraSource
  def discovery: Discovery
```

### 5.9 `core/src/io/worxbend/bambu/core/session/PrinterSession.scala`

```scala
package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.EventHub
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.CameraSource
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Result

import scala.concurrent.duration.*

enum SessionMode:
  /** CLI one-shot: connect once, fail fast, no reconnect. */
  case OneShot

  /** TUI / `--watch` / `wait`: reconnect with backoff until closed. */
  case LongLived

/**
 * Sees every message of a session as it is, with all secrets, before anything else reads it: for recordings. It is
 * called on the thread of the session, one message after the other, so it must be quick and must not fail.
 */
trait SessionTap:
  def received(payload: ujson.Obj): Unit
  def sent(payload: ujson.Obj): Unit

object SessionTap:
  object Silent extends SessionTap:
    def received(payload: ujson.Obj): Unit = ()
    def sent(payload: ujson.Obj): Unit     = ()

final case class SessionSettings(
    mode: SessionMode,
    connectTimeout: FiniteDuration = 5.seconds,
    keepAlive: FiniteDuration = 30.seconds,
    firstReportTimeout: FiniteDuration = 8.seconds,
    commandTimeout: FiniteDuration = 5.seconds,
    refreshMinInterval: FiniteDuration = 30.seconds,
    quietAfter: FiniteDuration = 60.seconds,
    backoffInitial: FiniteDuration = 1.second,
    backoffMax: FiniteDuration = 30.seconds,
    maxStateAge: FiniteDuration = 10.seconds,
    /** `None`: those of the printer's model with the default safety settings. */
    limits: Option[Limits] = None,
    quirks: WireQuirks = WireQuirks(),
    /** The first `sequence_id`. `Sequencer.anywhere()` for a printer that has other clients. */
    firstSequence: Int = Sequencer.First,
    tap: SessionTap = SessionTap.Silent,
)

/** How a confirmation is presented. Core chooses the style; a UI only chooses how to draw it. */
enum ConfirmStyle:
  case YesNo

  /** The user types `word` exactly (`stop`, `send`, `publish`, `force`, a file count). Never a job name. */
  case TypedWord(word: String)

  /** Every item must be ticked before the confirm action is enabled (print preflight). */
  case Checklist(items: Vector[String])

/** What the human must see and agree to before a Confirm or Typed command is released. */
final case class ConfirmRequest(
    title: String,
    consequence: String,
    style: ConfirmStyle,
)

/** Proof that a command passed the guard against a specific state. Only `CommandGuard` can create one. */
final class Approved private[session] (
    val command: Command,
    val basedOn: PrinterState,
    private[session] val overrides: GuardOverrides = GuardOverrides(),
)

/** Options that relax the guard; each one is an explicit user decision carried from a flag or a dialog. */
final case class GuardOverrides(
    force: Boolean = false,
    allowWhilePrinting: Boolean = false,
    unsafeGcode: Boolean = false,
)

/** How long `send` waits for the printer. */
enum AckWait:
  /** As long as the command catalog says. */
  case ByCatalog

  /** `--ack-timeout` and `--observe-timeout`; what is not given comes from the catalog. */
  case AtMost(reply: Option[FiniteDuration], observe: Option[FiniteDuration])

  /** `--no-wait`: the command counts as acknowledged once it is sent. */
  case NoWait

enum Verdict:
  case Allowed(approved: Approved)
  case NeedsConfirmation(request: ConfirmRequest, confirm: () => Approved)
  case Refused(violation: GuardViolation)

trait CommandGuard:
  def evaluate(command: Command, state: PrinterState, overrides: GuardOverrides): Verdict

trait PrinterSession extends AutoCloseable:
  def target: PrinterTarget
  def events: EventHub

  /** Newest state; safe from any thread. Its `freshness` is exact, while that of `events.state` waits for a change. */
  def state: PrinterState
  def guard: CommandGuard

  /** Blocks until Online with a complete state, or the first terminal failure. Returns at once when that is so. */
  def awaitOnline(timeout: FiniteDuration): Result[PrinterState]

  /**
   * Publishes and waits according to the command's `AckMode`. Blocking; call from a virtual thread, never from one that
   * draws. A command is published at most once: when the connection breaks meanwhile the result is `ConnectionLost`, and
   * nobody knows whether the printer has heard it.
   */
  def send(
      approved: Approved,
      dryRun: Boolean = false,
      waiting: AckWait = AckWait.ByCatalog,
  ): Result[CommandOutcome]

  /** `pushall`, rate limited by `refreshMinInterval`. */
  def refresh(): Result[Unit]

  /**
   * Blocks until `predicate` holds for a state newer than the call, or timeout. It goes on waiting while the session
   * reconnects. `predicate` runs on the session's thread and must be quick.
   */
  def awaitState(timeout: FiniteDuration)(predicate: PrinterState => Boolean): Result[PrinterState]

  /** Deep copy of the merged report document, unknown keys included (`status --raw`). */
  def rawDocument(): ujson.Value

  /** Opens a connection; the caller closes it when done, the session at the latest when it is closed itself. */
  def files: Result[FileStore]
  def camera: CameraSource

object PrinterSession:
  def describe(error: BambuError): String = error.hint.fold(error.message)(h => s"${error.message}\n  hint: $h")
```

---

## 6. From bytes to `PrinterState`

All of this is `core.report`, pure and synchronous, called only from the session loop.

### 6.1 Decoding

- `Lenient.parse(bytes)`: UTF-8; on malformed input retry as ISO-8859-1 (some firmware emits non-UTF-8 file names,
  research 03 §1). A payload that is not a JSON object is logged at debug and dropped; it never ends the session. So is
  one of more than 4 MiB or nested deeper than 64 levels, which would exhaust the stack. At most 100 entries of `hms`
  are read.
- `Lenient` accessors, used by every extractor: `int`, `long`, `double`, `bool`, `str`, `hexLong`. Each accepts a JSON
  number **or** a numeric string, trims units (`"-48dBm"`), rejects non-finite doubles, returns `Option`, never throws.

### 6.2 Routing by top-level key

| Key | Condition | Handling |
|---|---|---|
| `print` | `command == "push_status"` or no `command` | status path (6.3) |
| `print`, `system`, `camera`, `xcam`, `pushing`, `upgrade` | has `result` and a `command` other than `push_status` | reply path (section 7.4) |
| `info` | `command == "get_version"` | reply path as well, a `result` is not needed; `module[]` → `Identity`; compare `ota.sn` with the profile serial; on mismatch the link becomes `Failed(SerialMismatch)` |
| `mc_print` | `command == "push_info"` | `PrinterLog` event |
| anything else | — | debug log, kept in the raw document under `_other.<key>` |

A reply is ours when its `sequence_id`, its top-level key and its `command` are those of a request that is still waited
for. The number alone proves little: the printer numbers its reports too, Bambu Studio uses 20000-29999, and a second
`bambu` process uses the same range as the first, although it starts somewhere else (7.4).

### 6.3 `ReportDocument`: the merge rules

One `ujson.Obj` per session, reset on every (re)connect. `apply(delta: ujson.Obj, full: Boolean)`:

| Value at key | Delta frame | Full frame |
|---|---|---|
| scalar | replace | replace |
| object (`ams`, `ipcam`, `upgrade_state`, `online`, `xcam`, `upload`, `net`, `device`) | merge key by key, recursively | merge key by key (keys absent from the full frame are kept; they may be full-only fields from another frame type) |
| `ams.ams[]` | merge elements by `id`; inside each, merge `tray[]` by `id`; a short tray means "only these keys changed" | **replace the array** (a tray reduced to `{"id":"N"}` is an empty slot) |
| `hms`, `lights_report`, `stg`, `s_obj`, `vir_slot`, `filam_bak`, every other array | replace whole array | replace whole array |
| `null` | ignored (never overwrites) | ignored |

After either, a tray whose `tray_exist_bits` bit is clear keeps only `id` and `state`, as a full frame would send it. A
delta reports a removed spool by that bit alone; without this the next spool in the slot would inherit its filament.

"Full" is decided by `FullFrame.is(print)`: `msg == 0`, **or** `msg` absent while the reply to our `pushall` is still due
and the frame carries `gcode_state` (a delta can overtake that reply), **or** (fallback when the A1 mini sends neither signal, research 03 §10 #6) the frame carries all of
`gcode_state`, `nozzle_temper`, `bed_temper`, `ams`, `home_flag`. `Freshness.complete` turns true on the first full
frame and stays true until the next reconnect.

Research 05 §A6 proposed "arrays always replace"; research 03 §3 is more specific and wins. The AMS tray rule is the
first thing to pin with a fixture from the real printer (section 19, item 6).

### 6.4 `Projector.project(doc, previous, now): PrinterState`

Call it once for every applied frame: a value that depends on history is built from `previous` and the frame applied
last (`ReportDocument.frame`). `Projector.receive(doc, previous, payload, now)` does the routing of 6.2 for the messages
that change the state (status frames and the version reply) and then merges and projects. `link` is never touched: the
session owns it.

One extractor per `PrinterState` field. Non-obvious rules, each with its own unit test:

| Field | Rule (source: research 03 unless noted) |
|---|---|
| temperatures | prefer `device.extruder/bed.info` when present, else flat `nozzle_temper` etc. (§4.3); decided per frame, so flat deltas after a `device` full frame are not lost; `chamber` is `None` on `A1Mini` and `A1`, which have no sensor |
| fans | `ceil((v / 15 * 100) / 10) * 10` from string 0..15 (§4.4); aux and chamber are `None` on `A1Mini` and `A1` |
| speed | `spd_lvl` 1..4; show `spd_mag` as reported (§4.5) |
| stage | `StageTable.lookup(stg_cur)`; unknown → `Stage(n, s"stage $n", Other)`; 255 and -1 → idle; 0 ("printing") → idle while `gcode_state` is `IDLE`, `FINISH` or `FAILED` (§4.2) |
| control | on a full frame: `capabilities.controlAuthOnFullFrame` (`fun` bit 29, else `flag3 & 0x10`, else `Open`); on a delta: the same when the delta carries a readable `fun` or `flag3` (an empty `fun` says nothing), otherwise keep the previous value; `Unknown` only before the first full frame (7.6, §4.13) |
| sdCard | `home_flag` bits 8-9, else legacy `sdcard` bool (§4.12) |
| ams.active/target | `tray_now`/`tray_tar` through `TrayRef.fromGlobal` (§4.7) |
| ams.units[].kind | from the `get_version` module name (`ams_f1/<id>` → `Lite`, `ams/` → `Standard`, `n3f/` → `Pro2`, `n3s/` → `Ht`), not assumed; `Unknown("")` until that reply arrives (§4.7) |
| ams.units[] | units whose `ams_exist_bits` bit is clear are left out; humidity and temperature are `None` on a `Lite`, which has no sensors; `trays` is indexed by slot (§4.7) |
| ams tray `loaded` | the tray has more than an `id` **and** its `tray_exist_bits` bit is not clear: a delta cannot say that a spool was removed in any other way. An empty slot has no other value |
| ams.external | `vt_tray`, else first of `vir_slot` (§4.8); `loaded` when it has a material; `remainPercent` only with an RFID tag, because both mocks report 0 for a spool in use |
| hms | `{attr, code}` pairs + `HmsTable.text(id, model)` (§4.6). `hms_en.json` holds the most common text of every code over all models (`generic`) and the A1 mini texts that differ (`A1MINI`) |
| printError | `print_error != 0`, text from `HmsTable.errorText(id, model)` |
| network | `ip`: `net.info[0].ip` little-endian packed IPv4 (§4.9), 0 → `None`; `wired`: `home_flag` bit 18, but `None` on `A1Mini` and `A1`: they have no Ethernet port and still set it (§4.12) |
| job | `JobTracker` (6.5) |

### 6.5 `JobTracker` (ported from the owner's Go agent, research 02 §7.4)

- A new job starts on `* → PREPARE` (but `SLICING → PREPARE` is one job), or `IDLE|FINISH|FAILED → RUNNING`. Counters
  reset; `observedSince = now`.
- The merged document still holds the numbers of the previous job, so counters (percent, layers, remaining time, start
  time, skipped objects) come only from frames that arrived since the job began. Name, file and plate come from the
  document, because a reprint of the same file does not send them again; so does `total_layer_num` once printing starts.
- While a job is prepared, a full frame still repeats the counters of the previous job, so they are taken only from
  deltas then (`gcode_file_prepare_percent` excepted). Unknown is better than wrong.
- A different non-empty `subtask_name` also starts a new job, but not while the name is only a guess
  (`nameIsFallback`): the `gcode_file` name, or the document's `subtask_name` if none was sent since the job began. The
  name can arrive after `RUNNING` (research 03 §4.1); then the job is renamed and `JobStarted` does not repeat.
- `IDLE` clears the job regardless of residual values in the delta.
- On `FINISH` / `FAILED` the job takes the numbers of that frame and is then frozen: name and final numbers are never overwritten afterwards.
  Only a **full** frame that ends with another name or the other outcome replaces it: that is a later job, which ran while we
  were disconnected.
- `percent` is forced to 0 in `PREPARE` / `SLICING` (§4.1).
- `phase`: `PREPARE|SLICING` → `Preparing`, `RUNNING` → `Printing`, `PAUSE` → `Paused`, `FINISH` → `Finished`,
  `FAILED` → `Failed`.

### 6.6 `Differ.diff(previous, next, at): (Set[Section], Vector[PrinterEvent])`

Produces the discrete events of section 5.6 from two snapshots (structural equality per section). `at` stamps the
events: a link change comes without a message, so the time cannot be taken from the state.

- Order within one step: link, control, `gcode_state`, job started, stage, layer, filament, HMS cleared, HMS raised,
  print error, job resumed / paused / ended. A reader sees the cause of a pause or a failure before the pause itself.
- The first observation (`previous.gcodeState` is still `Unknown("")`) is not a transition: it yields only link, control,
  HMS and print-error events. Nobody is told that a job started because the tool was started.
- After a reconnect the session keeps the last state as `previous`, so whatever happened meanwhile becomes events. A
  job that both started and ended meanwhile yields only `JobEnded`.
- `job → IDLE` without `FINISH` or `FAILED` yields no `JobEnded`: the outcome is unknown.
- Routine HMS entries (`isRoutine`) change the section but raise nothing.

 `StateUpdated` is
published only when at least one section changed or the frame was full; identical deltas publish nothing, which is
what keeps the TUI idle at zero cost on a quiet printer. `Freshness.lastMessageAt` alone does not count as a change;
"age of data" is computed by the consumer from its own clock.

---

## 7. Printer client: `core.session`

Entry point (the one way to get a session; CLI and TUI both call it):

```scala
object SessionLoop:
  /** Returns at once. The loop connects on its own virtual thread; progress is visible as `LinkState` and
    * `LinkChanged`. Callers that need a live printer block in `session.awaitOnline(timeout)` (on a caller thread or
    * `core.session.Io`, never on a render thread). */
  def start(connector: PrinterConnector, target: PrinterTarget, settings: SessionSettings, clock: Clock): PrinterSession
```

### 7.1 Threads

| Thread | Does | Never does |
|---|---|---|
| Paho callback thread | posts `Frame` (or drops it, see below) and `Lost` | parse, merge, block, touch a signal |
| `bambu-session-<profile>` (one virtual thread) | owns document, pending acks, link FSM; runs the pipeline of section 6; publishes to the hub | block on network I/O other than `MqttPort.publish` (bounded by timeout) |
| `bambu-connect-<profile>` (one virtual thread per attempt) | `MqttLink.open`: connect and subscribe, then posts `Opened` | touch state |
| `bambu-timer` (one platform daemon thread, `ScheduledExecutorService`) | posts `Tick` every 250 ms | touch state |
| caller threads (CLI main, `bambu-io-N` virtual threads of `core.session.Io`) | `send`, `refresh`, `awaitState`, file transfers: post a request with a `CompletableFuture`, then wait on it | touch state; run on Glyphora's render thread or its `Async` pool |
| `bambu-ftps-idle` (a virtual thread per operation) | closes a file connection that nobody uses any more | — |
| `bambu-camera-<profile>` (one virtual thread) | reads frames | — |

The inbox is a `LinkedBlockingQueue[Msg]`. At most 2048 of its messages may be frames, of 32 MiB together; the callback thread drops what
comes on top of that, and as soon as the queued frames are dealt with one `pushall` is due (subject to the 5 s floor of
7.5). Everything else in the inbox is rare and is never dropped: a lost `Lost` or `Send` would leave somebody waiting.

The messages (`SessionLoop.Msg`): `Opened`, `Frame` and `Lost` from a connection, each naming the `MqttLink` it comes
from; `Send`, `Await` and `Document` from callers, each with the future that the caller waits for;
`Tick`; and `Wake`, which only makes the loop look at the flag that `close` has set. Everything about time carries the
moment at which it was posted, so the order of the inbox is the order of time: a reply that arrived before its deadline
is found before the tick that is past it.

- An `MqttLink` is one attempt and the connection that comes of it, and is never used twice. What it still reports after the
  session has given it up is ignored. `open` runs on its own thread, so that the session answers and can be closed while a
  connect hangs; if it is given up meanwhile, `open` closes the port itself.
- Every caller gets an answer. The loop sets a flag and then empties its inbox when it ends; a caller posts its message
  and then looks at that flag, so one of the two finds the message.
- A callback on the loop's thread (hub wake-up, `awaitState` predicate) that calls a blocking method of the session gets an
  `IllegalStateException` instead of a deadlock. `close` is allowed there.

### 7.2 Link state machine

```
Disconnected ─open()─► Connecting(1) ─CONNACK 0, SUBACK─► Syncing ─first full frame─► Online
      ▲                    │  │                              │                          │
      │                    │  └─CONNACK 4/5──────────────────┼──────► Failed(AuthRejected)   (terminal)
      │                    └─TLS trust failure───────────────┼──────► Failed(TrustRejected)  (terminal)
      │                                                      └─ota.sn != serial ► Failed(SerialMismatch) (terminal)
      │                 OneShot: any other failure ─► Failed(Unreachable|Timeout)             (terminal)
      │                 LongLived: connect error / connection lost / keep-alive timeout
      │                                        ▼
      └──────close()─── Closed ◄──close()── Reconnecting(n, nextAttemptAt, cause) ─timer─► Connecting(n+1)
```

Connect sequence (research 03 §1.2), steps 1 and 2 on the connect thread, the rest on the loop:

1. `connector.mqtt(target)` → `MqttPort`; `connect(clientId = s"bambu-${pid}-${hex8}", keepAlive = 30 s, timeout = 5 s)`.
2. `subscribe(serial.reportTopic, qos = 0)`. Subscribe timeout 5 s; on timeout treat as connection lost.
3. Publish `info.get_version`, then `pushing.pushall` (the connect pushall of 7.5, which waits for the 5 s floor).
4. `Syncing` until a full frame arrives. If none within `firstReportTimeout` (8 s): `OneShot` fails with
   `Timeout("first report")`; `LongLived` goes `Online` with `Freshness.complete = false` and keeps waiting (the UI
   shows skeletons).

### 7.3 Reconnect, backoff, liveness

- `Backoff`: delays 1, 2, 4, 8, 16, 30, 30 … seconds, each multiplied by a random factor in `[0.8, 1.2]`; the attempt
  counter resets after 60 s of continuous `Online`.
- Never auto-retry `AuthRejected`, `TrustRejected`, `SerialMismatch`. The TUI offers "re-enter access code" /
  "re-pin certificate"; the CLI exits 5 (auth, serial) or 11 (trust).
- On every reconnect: new `MqttPort`, new client id, **empty document**, `Freshness.complete = false`, all pending
  acks completed with `Left(ConnectionLost)`, then the connect sequence. The previous `PrinterState` stays published
  (with the new `link`), so the screen keeps last-known values, visibly stale. Deltas that arrive before the first full
  report are merged but not shown: projected from a nearly empty document they would blank what is known.
- A port that says it is not connected without having called `onConnectionLost` counts as lost at the next tick.
- Quiet printer: after `quietAfter` (60 s) without any message while connected, publish `pushing.start` once
  (research 03 §3). Silence alone never changes the link state; only a lost connection does. Keep-alive (30 s) detects
  half-open TCP.
- After `LinkLost`, wait 2 s before the first reconnect attempt if the previous session lasted under 5 s (protects the
  ESP32-class broker from a connect storm when another client with a clashing id is fighting us).
- If discovery is enabled and reconnects have failed for 30 s, `IpFollower` (section 10.4) may propose a new host.

### 7.4 Commands: sequence ids, acknowledgement, timeouts

- `Sequencer`: increments by one, wraps from `65535` to `40000`. Never in `20000..29999` (Bambu Studio's range). Wire
  form is the decimal **string**. It starts at `SessionSettings.firstSequence`: with a real printer somewhere in the range
  (`Sequencer.anywhere()`), because the printer sends every answer to all clients; at `40000` with the simulator and in
  an `--offline` dry run, so that their output can be compared.
- `CommandEncoder.encode(command, state, nextSeq, quirks): Either[BambuError, Vector[WirePayload]]` is the single place
  where request JSON is built, with field types exactly as in research 03 §6 (e.g. `print_speed.param` is a string,
  `calibration.option` an int). A command may yield several payloads; they are published in order, each when the one
  before it has succeeded. When one is refused or stays unconfirmed, that is the result and the rest is not sent. The
  guard is asked again (8.1) before each of them, and what it refuses then is not sent either. `Left(Unsupported)` means the command has no wire form: a fan the model lacks, homing Y or Z alone, an empty
  list, a distance that is not a number. `quirks: WireQuirks` holds the overrides of the table at the end of this
  section; the temperature fallback is a second `encode` with `temperaturePath = Gcode`. It is left out, and the result of
  the dedicated command stands, when another command that may set the same heater was published meanwhile (a `Cooldown`
  must not be undone four seconds later), or when the guard has come to refuse the temperature.
- `RawJson`: a `sequence_id` key in the given object is a slot that the encoder fills with our id (the CLI adds an empty
  one unless `--no-seq`); without it the object goes out unchanged and `WirePayload.sequenceId` is empty.
- `SetTrayFilament` for the external spool names it `tray_id: 254` in the first request and `255` in the second (research
  03 §6.8).
- `Jog` distances reach the G-code with the sign the user gave (Z+ lifts the nozzle, 20-cli §8.5.5). Nothing is negated.
- `send` posts a message and waits. The loop asks the guard once more (8.1), throttles `pushall` (7.5), claims the `JogGate`
  and only then publishes. It registers the request after `publish` has returned: a reply cannot be missed, because it
  has to go through the inbox that the loop is not reading meanwhile. The time to wait starts then as well.
- **A command is published at most once.** When the connection breaks, every request on its way ends with
  `Left(ConnectionLost)`, and nothing is sent again on the next connection: nobody knows whether the printer has heard it.
  `Left(Denied(StaleState))` means that nothing was published, so a caller may ask the user and send the command again.
- `PendingAcks` is an immutable list of `Request(task, payload, later, startedAt, sentAt, reply, …)`; what a reply, a report,
  the time or the loss of the connection does to them is a pure function.
- Completion per `AckMode`:

| Mode | Completes with | On deadline |
|---|---|---|
| `Reply` | `Acknowledged(reply)` when `result` is success (case-insensitive); `Left(CommandRejected)` otherwise | `Right(Unconfirmed(waited))` |
| `Observe` | `Confirmed` when the command's predicate holds after a report that is newer than the publish, or at the moment of a success reply (a light that was on already changes nothing); a failure reply ends it at once | `Right(Unconfirmed)`, reply or not |
| `ReplyThenObserve` | the same | no reply in time: `Right(Unconfirmed)`; reply seen but not the state after `observeTimeout` more: `Acknowledged(reply)` |
| `NoWait` | `Acknowledged` with a synthetic reply (`reason: "not awaited"`) immediately after publish | — |

  `Confirmed(reply)` carries the reply if there was one. The predicates of the catalog are `CommandGoal.isReached`. In a
  command of several payloads the state proves nothing about a later one until that has its reply.
- How long to wait is the caller's third argument, `AckWait`: `ByCatalog`; `AtMost(reply, observe)` for `--ack-timeout` and
  `--observe-timeout`; `NoWait` for `--no-wait`. `SessionSettings.commandTimeout` (5 s) scales the reply times of the catalog,
  so at 10 s a `StartProject` waits 20 s for its reply. It does not touch the time given to the state, the only one that
  `Observe` has.
- After `NoWait` the session still listens for the reply: it releases the `JogGate` and notices `84033543`.

- A failure reply with `err_code == 84033543` (`0x05024007`) becomes `Left(Denied(DeveloperModeOff, …))` and flips
  `control` to `SignatureRequired` for the rest of the connection, whatever the flags said or say later. It counts for every
  reply to a number of our range, also when nobody waits for it any more.
- `Unconfirmed` is a value in `core` (several commands never reply, research 03 §2). **One rule for what a UI does
  with it** (`CommandCatalog.unconfirmedIsFailure(command) = meta(command).tier != Tier.Safe`):

| Tier of the command | CLI | TUI |
|---|---|---|
| `Safe` | prints `sent, not confirmed` as a warning, exit 0 | neutral toast |
| `Caution`, `Confirm`, `Typed` | `Left(NotConfirmedByPrinter(command, waited))`, exit 4. A silent no-op `stop` is worse than a false failure | warning toast "sent, not confirmed — check the printer", command-log entry stays amber |

  `--no-wait` (20-cli §5.3) is `AckWait.NoWait`: it publishes and returns `Acknowledged` with a synthetic reply, exit 0: the caller opted
  out of waiting. There is no `--require-ack` flag.
- `dryRun = true` returns `DryRun(payloads)` without publishing, without needing a connection and without events.
- Every command that is published emits `CommandSent` just before (payloads included, so the TUI command-log pane and `-v`
  show the exact JSON; once more for the G-code fallback of a temperature) and one `CommandFinished`. A command that is
  refused emits neither, nor do the session's own queries.

In the timeout column `5 s + 20 s` is `timeout` + `observeTimeout`. Until the guard has classified it, `RawGcode` has the
row of its strictest class (`Typed`, `NotBusy`). `CommandCatalog.typedWord` holds the words of the `Typed` rows.
`CommandCatalogSpec` reads this table and `commands.tsv` and compares both with the code.

**Command catalog** (`CommandCatalog.meta`). This is the single table for tier, readiness and wire form. The CLI
column is the user-facing spelling owned by `20-cli.md` §8; `docs/design/commands.tsv` is this table in machine
form and is what `bambu __tiers`, the help `Safety:` line, the TUI interlock panel and the guard-matrix test read.
Neither `20-cli.md` nor `30-tui.md` may state a different tier or readiness.

| Command | CLI (`bambu …`) | Wire (research 03 §) | Tier | Readiness | Dev mode | QoS | Ack / predicate | Timeout |
|---|---|---|---|---|---|---|---|---|
| `PushAll` | `mqtt pushall`, every connect | `pushing.pushall` + `version: 1, push_target: 1` (§3) | Safe | Always | no | 0 | NoWait | — |
| `GetVersion` | `info`, `mqtt version` | `info.get_version` (§5) | Safe | Always | no | 1 | Reply | 5 s |
| `StartPushing` | (internal) | `pushing.start` (§3) | Safe | Always | no | 0 | NoWait | — |
| `Pause` | `pause` | `print.pause`, `param: ""` (§6.1) | **Safe** | JobRunning | yes | 1 | ReplyThenObserve `gcodeState == Pause` | 5 s + 20 s |
| `Resume` | `resume` | `print.resume` | Caution; asks only when `printError` or a non-routine HMS is active | JobPaused | yes | 1 | ReplyThenObserve `gcodeState == Running` | 5 s + 30 s |
| `Stop` | `stop` | `print.stop` | **Typed** (`stop`) | JobActive | yes | 1 | ReplyThenObserve `!gcodeState.isBusy` | 5 s + 30 s |
| `SetSpeed` | `speed` | `print.print_speed`, `param: "<1-4>"` (§6.2) | Safe | JobActive | yes | 0 | Observe `speed.level` | 5 s |
| `SkipObjects` | `skip` | `print.skip_objects`, `obj_list` (§6.3) | Confirm | JobActive | yes | 1 | ReplyThenObserve `job.skippedObjects ⊇ ids` | 5 s + 10 s |
| `StartProject` | `print <FILE>` | `print.project_file` (§6.5) | Confirm (`Checklist` when the tray mapping was guessed) | NotBusy | yes | 1 | ReplyThenObserve `gcodeState ∈ {Prepare, Running}` | 10 s + 60 s |
| `StartGcodeFile` | `print --raw-gcode` (later) | `print.gcode_file` (§6.6) | Confirm | NotBusy | yes | 1 | same | same |
| `SetLight` | `light` | `system.ledctrl`, `chamber_light`, the four timing fields (§6.7) | Safe | Always | **no** | 0 | Observe `lights.chamber` | 5 s |
| `SetNozzleTemp` | `temp set --nozzle` | `print.set_nozzle_temp`, fallback `gcode_line M104 S…` (§6.4) | Caution; also asks above `safety.nozzle-soft-max` | Always | yes | 0 | Observe `nozzle.target` | 4 s per path |
| `SetBedTemp` | `temp set --bed` | `print.set_bed_temp` if `capabilities.bedTempCommand`, else `M140 S…` | Caution; also asks above `safety.bed-soft-max` | Always | yes | 0 | Observe `bed.target` | 4 s per path |
| `Cooldown` | `temp off` | `M104 S0` + `M140 S0` | Safe | NotBusy | yes | 0 | Observe both targets 0 | 5 s |
| `SetFan` | `fan set` | `gcode_line M106 P<n> S<0-255>` (§6.4) | Caution | Always | yes | 0 | Observe fan percent | 5 s |
| `Home` | `home` | `gcode_line G28` (§6.4) | Confirm | NotBusy | yes | 0 | Reply | 5 s |
| `Jog` | `jog` | the full `M211 … G91 … G1 … M211 R` wrapper (§6.4) | Caution | NotBusy + axis homed (8.1 step 6) | yes | 0 | Reply | 5 s |
| `Extrude` | `extrude`, `retract` | `M83` + `G0 E… F…` | Caution | NotBusy (`JobPaused` with `allowWhilePrinting`) | yes | 0 | Reply | 5 s |
| `MotorsOff` | none (TUI only, `ui.experimental`) | `M84` (UNVERIFIED on A1) | Caution | NotBusy | yes | 0 | Reply | 5 s |
| `LoadFilament` / `UnloadFilament` | `filament load` / `unload` | `print.ams_change_filament` (§6.8) | Confirm (heats the nozzle) | NotBusy (`JobPaused` with `allowWhilePrinting`) | yes | 0 | Observe `ams.activity` is `FilamentChange` | 10 s |
| `Filament(Retry \| Continue)` | `filament retry` / `continue` | `print.ams_control` | Safe | `printError.awaitsFilamentConfirm`, else `NothingToControl` | yes | 0 | Reply | 5 s |
| `Filament(Pause \| Reset \| Abort)` | `filament abort` (others TUI only) | `print.ams_control` | Caution | Always | yes | 0 | Reply | 5 s |
| `SetTrayFilament` | `filament set` | `print.ams_filament_setting` then `print.extrusion_cali_sel` | Caution | NotBusy | yes | 0 | Observe tray material/colour | 5 s |
| `ReadRfid` | `filament rfid` | `print.ams_get_rfid` | Caution | NotBusy | yes | 0 | Reply | 5 s |
| `Calibrate` | `calibrate` | `print.calibration`, `option` bitmask (§6.9) | Confirm | NotBusy | yes | 0 | ReplyThenObserve `gcodeState.isBusy` | 5 s + 30 s |
| `SetPrintOption` | `options set` | `print.print_option`, one key (§6.10) | Caution | Always | yes | 0 | Reply | 5 s |
| `SetXcam` | `options set` (xcam keys) | `xcam.xcam_control_set` (§6.11) | Caution | Always | yes (assumed) | 0 | Observe `xcam(module)` | 5 s |
| `SetRecording` / `SetTimelapse` | `camera recording` / `timelapse on\|off` | `camera.ipcam_record_set` / `ipcam_timelapse` (§6.12) | Safe | Always | yes (assumed) | 0 | Observe `camera.*` | 5 s |
| `SetNozzle` | `nozzle set` | `system.set_accessories` (§6.13) | Confirm | NotBusy | yes (assumed) | 0 | Observe `nozzle` | 5 s |
| `RawGcode` | `gcode` | `print.gcode_line` | from `GcodeClassifier` (8.4) | from classifier | yes | 0 | Reply | 5 s |
| `RawJson` | `mqtt pub` | as given | **Typed** (`publish`) | Always | yes | 0 | Reply if it has a `sequence_id` slot | 5 s |

`Readiness` values against `gcodeState`: `NotBusy` = `Idle | Finish | Failed`; `JobActive` = `Prepare | Slicing |
Running | Pause`; `JobRunning` = `Prepare | Running` (whether the printer honours `pause` during `PREPARE` is
UNVERIFIED; a refusal comes back as `CommandRejected`); `JobPaused` = `Pause`. `Init`, `Offline` and `Unknown` satisfy
only `Always`.

Operations that are not `Command`s (they go through `FileStore`, or touch only local config) use the same tiers
through `core.session.FileGuard` and the same `ConfirmRequest` type, so both UIs present them identically:

| Operation | CLI | Tier | Precondition |
|---|---|---|---|
| upload | `files upload`, the upload phase of `print` | Caution | SD card `Normal`; refused while `gcodeState.isBusy` unless `safety.allow-upload-while-printing` or `--while-printing`; not the active job's file |
| make directory | `files mkdir` | Safe | SD card `Normal` |
| delete one file | `files rm`, `timelapse rm` | Confirm | not the active job's file |
| write test (store 1 byte, `SIZE`, delete) | `doctor --ftp --write-test` | Confirm | SD card `Normal`; refused while `gcodeState.isBusy` |
| delete by glob or more than 5 files | `files rm --glob`, `timelapse prune` | Typed (the file count) | same |
| rename | `files mv` (later) | Confirm | same |
| remove a profile | `profile remove` | Typed (the profile name) | local only |

Not in the ADT on purpose: firmware upgrade, `reboot`, `get_access_code`, signing/security commands (research 03
§6.14-6.16: low confidence, high damage). They can only be sent through `RawJson`, which is `Typed`, and the
`upgrade` / `security` top-level keys additionally need `GuardOverrides.unsafeGcode` (`--unsafe`).

`RawJson` is not a way around the state rules. `DefaultCommandGuard` looks at the payload: when it is recognisable
as a catalog command (`print.gcode_line`, `print.stop`, `print.project_file`, `print.calibration`,
`print.ams_change_filament`, …) it is evaluated with **that command's readiness and preconditions**, and a
`gcode_line` `param` goes through the `GcodeClassifier` of 8.4, so `mqtt pub` cannot jog or home during a job
either. The tier stays `Typed`. Limits apply too, and a value that cannot be read (a missing or non-numeric target
temperature, a `calibration.option` with other bits) is refused as `BlockedGcode(<command>, <why>)`; so are payloads that
are not one top-level key holding an object with a command name. `core.session.RawJsonShape` does the recognising, by
command name whatever the top-level key. Commands without a catalog row that research 03 lists as acting on the machine
are held to the nearest rule: `back_to_center` as `Home`, `xyz_ctrl` as a move of all axes, `set_extrusion_length` as an
extrusion; `unload_filament`, `extrusion_cali_sel`, `reboot`, and `upgrade` / `security` with `--unsafe` need `NotBusy`. Only
payloads the guard does not recognise get `Always`.

Conflicting wire details and the chosen default (each has a per-printer override key so hardware testing can flip it
without a release; a value learned at run time is stored in `state.json` under `profiles.<name>.learned`, never
written back to the user's config):

| Question (research 03 §10) | Default | Override in `profiles.<name>.quirks` |
|---|---|---|
| `project_file.url` form | `file:///sdcard/<path>` | `project-url = "ftp"` |
| leveling key spelling | send `bed_leveling` **and** `auto_bed_leveling` | `bed-levelling-key = true` adds the UK spelling too |
| `ams_mapping` layout | per filament index | — |
| nozzle temperature path | dedicated command, then `M104` | `temp-path = "gcode"` or `"command"` (CLI `temp set --via`) |
| external spool load target | Studio's reading (`ams_id 255`, `target 254`); command stays behind `ui.experimental` / an extra confirmation until verified | `external-load-target = 255` |
| `flow_cali` | send both `flow_cali` and `extrude_cali_flag` | — |
| TLS SNI on MQTT and camera | whatever the client stack sends for the profile host (10.1) | `sni = "serial"` |

### 7.5 `pushall` throttling

Three rules, all in `SessionLoop`:

1. **Connect pushall**: exactly one per successful connect. Reconnect backoff already spaces these out.
2. **Hard floor**: never two `pushall` within 5 s, whatever the reason (resync after inbox overflow waits).
3. **User refresh** (`session.refresh()`, the TUI refresh key `ctrl+r`, `bambu mqtt pushall`): at most one per `refreshMinInterval`
   (default 30 s; OpenBambuAPI's advice for this hardware class is "not more than every 5 minutes", research 03 §3,
   so the config accepts up to `5m` and `doctor` recommends raising it if the printer lags). A refused refresh returns
   `Left(Throttled("refresh", retryIn))`; the TUI shows the countdown instead of sending.

Nothing calls `pushall` on a timer. A one-shot CLI command connects, receives the connect pushall, acts, disconnects.

### 7.6 Authorization handling

`ControlAuth` has exactly three states and `Unknown` cannot outlive the first full frame:

| Event | New `control` |
|---|---|
| (re)connect | `Unknown` |
| first and every later **full** `push_status` frame (the reply to `pushall`) | `capabilities.controlAuthOnFullFrame` (5.2): `fun` present → bit 29 decides; else `flag3` present → `0x10` decides; **neither present → `Open`** (firmware older than Authorization Control, 01.05.00.00, or a frame shape without the flags) |
| a delta frame that carries `fun` or `flag3` | same function; a delta without either keeps the previous value |
| `firstReportTimeout` (8 s) passes in a `LongLived` session with no full frame | stays `Unknown`; the session keeps waiting and sends nothing guarded (the UI shows skeletons, 7.2 step 4) |
| a command reply with `err_code 84033543` | `SignatureRequired` for the rest of the connection, whatever the flags said (7.4) |

Source for the precedence: ha-bambulab `pybambu/models.py:7289-7315` (`fun` authoritative when non-empty, else
`flag3`, else "not required"), bit values `pybambu/const.py:434-452`. Bit positions on A1-series firmware are
UNVERIFIED on hardware (OPEN-QUESTIONS H3); the `84033543` correction covers a wrong detector.

- `Unknown` makes the guard answer `Refused(StaleState)` for every command whose `needsDeveloperMode` is true.
  One-shots call `awaitOnline` first, which only returns after a full frame, so they never see it; the TUI shows the
  controls disabled for the fraction of a second before the first frame.
- `SignatureRequired`: the guard refuses every command whose `needsDeveloperMode` is true **before publishing**, with
  `Denied(DeveloperModeOff)` and the setup steps of 20-cli §6 (`developer_mode_required`) as the hint. Queries and
  `SetLight` still work. The TUI shows a persistent "monitor only — Developer Mode is off" banner driven by
  `state.control`.
- File and camera channels have no flag of their own. An FTP `530`/`550` on `STOR`/`DELE`, or a camera EOF right
  after the auth packet, while `control == SignatureRequired`, is re-mapped by the session to
  `Denied(GuardViolation.DeveloperModeOff, <operation>)` (exit 9, same hint) instead of `FileFailure` /
  `AuthRejected(Camera)`; with `control == Open` the original error is kept. Whether those channels really depend
  on Developer Mode is UNVERIFIED (research 04 §6.4, OPEN-QUESTIONS H4).
- `ControlAuthChanged` fires when the user toggles Developer Mode while we are connected.
- Simulator coverage: scenario `monitor-only` (`fun` bit 29 set), scenario `legacy-firmware` (neither `fun` nor
  `flag3`), and a codec test over the four combinations `fun`/`flag3` present/absent.

### 7.7 Lifecycle and ownership

`PrinterSession.close()` is idempotent: fail pending futures with `ConnectionLost("closed")`, publish
`LinkChanged(…, Closed)`, disconnect MQTT (waits at most 2 s for the port), close the file stores and camera streams that
were opened through the session and are still open, stop the loop thread, end all subscriptions: readers still get what is
queued, then `take` returns `None` without waiting. `close` itself waits at most 5 s of real time. `Wiring.run` registers one JVM
shutdown hook that closes everything in `AppContext.resources`, which every open session is part of, so Ctrl+C on a
one-shot still sends DISCONNECT. The TUI closes the session in `onStop()`; for a signal
from outside it hands what it has open to `TuiDeps.closeAtExit`, which is `OpenResources.keep`.

---

## 8. Safety rules baked into `core`

**This section is the only place where safety behaviour is defined.** `20-cli.md` and `30-tui.md` link here and to
the catalog in 7.4; they describe presentation (prompt text, key, dialog), never a different rule.

### 8.1 Enforcement

`send` takes an `Approved`. `Approved`'s constructor is `private[session]`; `DefaultCommandGuard` is the only caller.
There is no `publish` on `PrinterSession`, no `send(command, confirmed: Boolean)`, and no way for a UI to build an
`Approved`. `RawGcode`/`RawJson` go through the same door.
`send` re-validates at publish time, on the thread that owns the state: `DefaultCommandGuard.recheck(approved, current)`
runs every check below except the age of the state once more, with the overrides the approval was given for, and `send`
returns the violation as `Left(Denied(…))`. A confirmation can stay open for minutes, and `evaluate` believes whatever
state its caller passes, so an approval alone proves too little: a `Home` confirmed while idle must not go out after a
job has started. A command that was allowed without a question and would need one now is a `StaleState`; the caller
re-evaluates. So is one whose question was answered about another job than the one that is there now: a `stop` typed for
the job that has just ended must not end the next. The same goes for a `resume` when an error has come up that the
question did not name. A print whose trays hold something else by now is refused with `FilamentChanged`. The age is left out because an
idle printer may be silent for longer than it takes to type a word; `freshness.complete == false` still refuses.

`evaluate(command, state, overrides)` runs these checks in order and stops at the first refusal:

0. **Queries** (`PushAll`, `GetVersion`, `StartPushing`) are `Allowed` without any check: they are how a stale state
   becomes fresh.
1. **Link**: not `Online` → `NotOnline`. A `dryRun` is evaluated like the real thing. Printing payloads without a
   connection (`--dry-run --offline`) uses `CommandEncoder` alone and never gets an `Approved`.
2. **Freshness**: last message more than `maxStateAge` away from now in either direction (the wall clock may have been
   set back), or `freshness.complete == false` → `StaleState`. The
   caller's standard reaction is one `refresh()`, a wait for the next `StateUpdated`, then re-evaluate. It subscribes
   before it asks: the report may arrive before `refresh()` has returned, and `awaitState` would not count it. Override:
   `force`.
3. **Authorization**: `needsDeveloperMode` and `control == SignatureRequired` → `DeveloperModeOff`;
   `control == Unknown` → `StaleState` (7.6). No override exists.
4. **Model**: command not applicable to the model (aux/chamber fan, chamber temperature on `A1Mini` and `A1`) →
   `Unsupported` at encode time; `StartProject` whose 3MF `printer_model_id` (`ProjectFile.slicedFor`) differs or is
   missing → `WrongPrinterModel`; whose nozzle diameters (`ProjectFile.slicedForNozzles`) are missing or differ from the
   one that the printer reports, or that reports none → `WrongNozzle`; whose filament (`ProjectFile.filaments`) comes
   from a spool of another material → `WrongFilament` (override of all three: `force`).
5. **Readiness** against `gcodeState` (catalog in 7.4, matrix in 8.3) → `PrinterBusy` or `NothingToControl`.
   `overrides.allowWhilePrinting` relaxes `NotBusy` only to `JobPaused`, never to `Running`/`Prepare`/`Slicing`, and
   only for `LoadFilament`, `UnloadFilament`, `Extrude`, and raw G-code whose lines are all Fan, Thermal or Extrusion.
   **`force` never relaxes readiness.**
6. **Preconditions**:
   - `StartProject`/`StartGcodeFile` need `sdCard == Some(Normal)` → `SdCardMissing`.
   - `StartProject`: every place that feeds a filament holds what it held when the user chose → `FilamentChanged`. No
     override. An upload may take minutes, and `recheck` runs this for every UI right before publishing.
   - `Filament(Retry | Continue)` needs `printError.awaitsFilamentConfirm`, in whatever state → `NothingToControl`.
   - An upload or delete of the file named by the active job → `FileInUse` (`FileGuard`).
   - **Homed**: `Jog(axis, …)` needs that axis' `homeFlags` bit; a Z jog additionally needs X and Y homed (the A1
     mini probes Z with the nozzle at a known XY). `homeFlags == None` counts as unhomed. Violation →
     `NotHomed(axes)` with the hint `run: bambu home`. No override. The `M211` soft-endstop wrapper means nothing on
     an unhomed axis, which is why this is a precondition and not a limit.
   - After an acknowledged `MotorsOff` (or raw `M84`/`M18`; `DefaultCommandGuard.losesHome(command)` tells) the session
     clears the X/Y/Z bits of its cached `homeFlags`, when it publishes the command and again when that is through, until a
     report carries `home_flag` again.
7. **Limits** (8.2) → `OverLimit` / `ColdExtrusion`. No override raises a hard limit.
8. **Tier** (catalog in 7.4):

| Tier | Verdict | `ConfirmRequest.style` |
|---|---|---|
| `Safe` | `Allowed` | — |
| `Caution` | `Allowed`; `NeedsConfirmation` when the command's caution condition holds. Default condition: `gcodeState` is not `Idle`, `Finish` or `Failed`. Per-command conditions in the catalog replace or extend it (`Resume`: an error is active; temperatures: also above the soft maximum) | `YesNo` |
| `Confirm` | always `NeedsConfirmation` | `YesNo`; `Checklist(items)` for `StartProject` when the tray mapping was guessed (`ProjectFile.filaments.isGuessed`) or bed levelling is off |
| `Typed` | always `NeedsConfirmation` | `TypedWord(word)`: `stop` for `Stop`, `publish` for `RawJson`, `send` for unsafe raw G-code |

   Anything but a query evaluated with `overrides.force = true` is raised to `Typed` with the word `force`; checklist
   items then become part of the consequence text.
   `safety.confirm = "always"` raises every `Caution` command to `Confirm`. Configuration can only add
   confirmations, never remove one (8.2).

`NeedsConfirmation.confirm()` is the only way to get the `Approved` in that branch. The CLI calls it after `--yes`
or an interactive answer on the controlling terminal (20-cli §3.3); the TUI calls it from its confirm dialog. The
typed word is always a short fixed ASCII token chosen by core. It is never the job name (job names are long, may be
non-ASCII, and are empty for some SD-card prints). `--yes` satisfies every style. `--yes` without a TTY is allowed;
no `--yes` and no usable terminal yields `ConfirmationRequired` (exit 7) and nothing is sent.

What the flags map to (`GuardOverrides`; the only three relaxations that exist):

| Flag (20-cli §2.1) | Field | Lifts | Never lifts |
|---|---|---|---|
| `--force` | `force` | `WrongPrinterModel`, `WrongNozzle`, `WrongFilament`, `StaleState` from freshness (step 2) | readiness, Developer Mode, `NotHomed`, limits, confirmation (it adds a typed one) |
| `--while-paused` | `allowWhilePrinting` | `NotBusy` → `JobPaused` for `filament load/unload`, `extrude`/`retract`, thermal raw G-code | anything while `Running`, `Prepare`, `Slicing` |
| `--unsafe` | `unsafeGcode` | G-code classes `Blocked` and `Unknown` (8.4); `RawJson` top-level keys `upgrade`, `security` | limits on `S` values, readiness |

### 8.2 Limits for the A1 mini (`session/Limits.scala`)

| Limit | Hard value | Default (config) | Source | Configurable |
|---|---|---|---|---|
| Nozzle target | 0..300 °C | hard value; yes/no above `safety.nozzle-soft-max` (280) | research 03 §8.2 | hard: only lower (`profiles.<name>.limits.nozzle-max`); soft: only lower |
| Bed target | 0..80 °C | hard value; yes/no above `safety.bed-soft-max` (70) | research 03 §8.2 | same (`limits.bed-max`) |
| Extrude / retract | requires `nozzle.current >= 170 °C`; at most **50 mm** per command; feed 60..900 mm/min | **10 mm** per command (`safety.extrude-max-length-mm`) | §8.2, Studio's F900 | minimum temperature only raise; length 0.1..50 |
| Jog step | at most 10 mm per command on X/Y/Z (Studio's largest button); feed at most 3000 mm/min (X/Y), 900 (Z) | cap 10 mm (`safety.jog-max-step-mm`); the TUI pad and `bambu jog` default to 1 mm steps | §8.2 | only lower |
| Jog rate (interactive sources) | one jog in flight per session; at most 20 mm/s on X/Y and 5 mm/s on Z summed over a sliding second | same | 30-tui §3.7 | only lower |
| Travel | 180 × 180 × 180 mm; the `M211` soft-endstop wrapper is always sent; axis must be homed (8.1 step 6) | — | §6.4 | no |
| Fan | 0..100 %, rounded to a multiple of 10, PWM = `ceil(255 * pct / 100)` | — | §6.4 | no |
| Speed level | 1..4 | — | §6.2 | no |
| Filament change | nozzle temperature of `LoadFilament` / `UnloadFilament` from the extrusion minimum to the nozzle maximum; `SetTrayFilament` range within 0..nozzle maximum | — | as extrusion | by the two temperatures |
| Nozzle diameter | 0.2..0.8 mm | — | §6.13 | no |
| Calibration | only bits 1, 2, 3 offered | — | §6.9 | no |

`core.session.JogGate` implements the jog-rate row and is consulted by `DefaultCommandGuard` for every `Jog`,
whoever asks (TUI pad, `:jog`, `bambu jog` in a loop): while an earlier `Jog` of this session has neither completed
nor timed out (5 s) the verdict is `Refused(PrinterBusy("jog in flight"))`; when the summed travel of the last second
plus this request exceeds the budget it is `Refused(OverLimit("jog travel per second", requested, budget))`. A 10 mm Z
step is more than the budget of a second; it passes when no other Z travel counts, and then counts for the two seconds it
takes at 5 mm/s, so the average holds. Evaluating claims nothing. The session calls `guard.jogGate.begin(axis, mm)` when
it publishes a `Jog`, refuses with its `Left`, and runs the function in its `Right` when the reply arrives or publishing
fails: two jogs may have been approved before either was sent. A held key therefore produces at most one publish per printer reply and can never queue seconds of motion in the planner.

`Limits.merge(model: PrinterModel, profile: LimitsConfig, safety: SafetyConfig): Either[BambuError, Limits]` is the only
constructor of the effective limits; the hard table itself is not public. For every numeric field the result is
`min(hard, configured)` (or `max` for minimum temperatures); a configured value outside the hard range is a
`ConfigInvalid`, not a silent clamp. A soft maximum above a lowered hard maximum follows it down. A property test generates
arbitrary configs and asserts `effective <= hard` field by field, and that no config value can turn a `Confirm` or
`Typed` command into a lower tier. The Settings screen of the TUI edits the same keys through the same function: it
can lower limits and add confirmations, it cannot raise a limit, switch off the typed stop, or remove a confirmation.

Other models get the same numbers with `verifiedForModel = false` until someone adds their table; the guard's
confirmations then say that the limits are unverified for that model.

### 8.3 State matrix: what is possible when

The table both UIs render from (machine form: `core/test/resources/fixtures/golden/guard-matrix.tsv`, derived by hand and compared with the code; a
command without a row fails the build). Cells: **ok** = `Allowed`; **y/n** = `NeedsConfirmation(YesNo)`; **typed** = typed word;
**—** = `Refused` (`PrinterBusy` when a job is in the way, `NothingToControl` when there is no job to act on).
Monitor-only (`SignatureRequired`) refuses every row except the first.

| Command | `IDLE` `FINISH` `FAILED` | `PREPARE` `SLICING` | `RUNNING` | `PAUSE` | Override |
|---|---|---|---|---|---|
| queries, `SetLight` | ok | ok | ok | ok | — |
| `Pause` | — | ok (`SLICING`: —) | ok | — (already paused: CLI exits 0 "already paused") | — |
| `Resume` | — | — | — | ok; y/n when an error is active | — |
| `Stop` | — | typed | typed | typed | — |
| `SetSpeed` | — | ok | ok | ok | — |
| `SkipObjects` | — | y/n | y/n | y/n | — |
| `SetNozzleTemp`, `SetBedTemp` | ok; y/n above the soft maximum | y/n | y/n | y/n | — |
| `Cooldown` | ok | — | — | — | — (use `temp set … 0` with its y/n) |
| `SetFan` | ok | y/n | y/n | y/n | — |
| `SetPrintOption`, `SetXcam` | ok | y/n | y/n | y/n | — |
| `SetRecording`, `SetTimelapse` | ok | ok | ok | ok | — |
| `Filament(Retry \| Continue)` | ok when the printer awaits it, else — | same | same | same | — |
| `Filament(Pause \| Reset \| Abort)` | ok | y/n | y/n | y/n | — |
| `StartProject`, `StartGcodeFile` | y/n or checklist | — | — | — | **none** |
| `Home`, `Calibrate`, `SetNozzle` | y/n | — | — | — | **none** |
| `Jog` | ok when the axis is homed, else `NotHomed` | — | — | — | **none** |
| `MotorsOff`, `ReadRfid`, `SetTrayFilament` | ok | — | — | — | **none** |
| `Extrude` | ok when hot enough | — | — | —; y/n with `allowWhilePrinting` | `--while-paused` |
| `LoadFilament`, `UnloadFilament` | y/n | — | — | —; y/n with `allowWhilePrinting` | `--while-paused` |
| `RawGcode` | by class (8.4) | Fan class only: y/n | Fan class only: y/n | Fan: y/n; Thermal/Extrusion with `allowWhilePrinting`: y/n | `--while-paused`, `--unsafe` |
| `RawJson` not recognised as a command (else as that command, typed) | typed | typed | typed | typed | `--unsafe` for `upgrade`/`security`, idle only |

`INIT`, `OFFLINE` and values this tool does not know are neither idle nor busy: commands with readiness `Always` run, and
those of tier `Caution` ask; everything else is refused.

Consequences spelled out, because three earlier drafts disagreed on them:

- **No motion while a job owns the machine.** `Home`, `Jog`, `MotorsOff`, `Calibrate` and motion-class raw G-code
  are refused in `PREPARE`, `SLICING`, `RUNNING` **and `PAUSE`**. No flag, config key, confirm dialog or TUI setting
  changes that; `--force` does not.
- **Pause never asks.** It is the safe direction and it is reversible, so `bambu pause` works from a script, a hook,
  cron, ssh without a tty or a status-bar click with no `--yes`. A guard unit test pins "`Pause` is `Allowed` in
  `Running` and `Prepare` with default overrides".
- **Stop always asks for the word `stop`** (or `--yes`).
- `Resume` shows the active `printError` / HMS text in its confirmation when one is present (§8.2 "resume while
  the cause is still there"); with no active error it runs.
- Temperature and fan changes during a job ask because they can ruin layers; when idle they run.

Homing with a finished part on the bed is the one risk the state cannot see: `Home` is `Confirm` with the
consequence text "Z homing probes the bed with the nozzle. The bed must be clear." It is never sent implicitly.

### 8.4 `GcodeClassifier` for `RawGcode`

Each line is normalised (strip comments, upper-case, `M0104.0` → `M104`), then classified; the command takes the worst
class, in the order Fan, Thermal, Extrusion, Filament, Motion, Unknown, Blocked, Invalid. A line that moves *and* extrudes
is Motion with the cold-extrusion check, so `--while-paused` cannot move the toolhead:

| Class | Words | Readiness | Tier |
|---|---|---|---|
| Blocked | `M112 M500 M501 M502 M997 M999` (research 05 §B1.4) and anything matching `safety.gcode-blocklist-extra` | — | refused; with `unsafeGcode`: Typed (`send`) |
| Motion | `G0 G1 G2 G3 G28 G29 G90 G91 G92 M17 M18 M84 M211` | `NotBusy`; a relative or absolute `G0`..`G3` also needs the homed precondition of 8.1 for the axes it names (an arc: X and Y), and none may follow `M84`/`M18` in the same command | Confirm. Stricter than the typed `Jog` on purpose: raw lines carry no soft-endstop wrapper and no step cap |
| Extrusion | `G0/G1` with an `E` word and no X/Y/Z, `M82 M83` | `NotBusy` + cold-extrusion check; `JobPaused` with `allowWhilePrinting` | Confirm |
| Thermal | `M104 M109 M140 M190` with `S`, `R`, `T` only | `NotBusy`; `JobPaused` with `allowWhilePrinting`; limits applied to `S` and `R` | Caution (asks when busy or above the soft maximum) |
| Fan | `M106 M107`, `M400`, with `P` and `S` only (`M400 U1` pauses the job); `S` of `M106` 0..255 | `Always` | Caution |
| Filament | `M620 M621` | `NotBusy` | Confirm |
| Unknown | anything else matching `^[GM]\d+`, sub-codes (`G29.1`) and unexpected parameters of a known word | `NotBusy` | refused; with `unsafeGcode`: Typed (`send`) |
| Invalid | does not match `^[GM]\d+(\.\d+)?([ \t]+[A-Z][-+]?[\d.]*)*$`; a character other than printable ASCII and tab, comments included (a line break would hide a second command); `G`, `M` or `N` as a parameter; a parameter given twice; a temperature word without a readable target or with another parameter | — | refused (`BlockedGcode`), also with `unsafeGcode` |

`unsafeGcode` lifts Blocked and Unknown only: the limits on temperatures and the fan are applied to such lines as well.
Lines are joined with `\n` and a trailing `\n`; total payload capped at 4096 bytes (`OverLimit`).

### 8.5 Files

- `FileGuard.evaluate(operation, state, limits)` is `Allowed`, `NeedsConfirmation(request)` or `Refused(violation)` for a
  `FileOperation` (`Upload`, `Delete`, `WriteTest`). There is no `Approved` for files: the `FileStore` of a session asks
  `FileGuard.recheck` itself before every upload and delete, so nothing touches the active job's file even when a UI
  forgets to ask. Whether the user agreed to an upload during a job is only in `evaluate`.
- What both UIs do with files is in `core.files`: `CardFiles` moves whole files (a download gets its name when it is
  complete, an upload is compared by size), `LocalFile` notices when a file has changed since it was shown,
  `RemoteName` makes a name that the card and the printer can cope with, and `PrintFile` is the way of a file from the
  preflight to the start, with what a user has to be told before it. `CardFiles.stop` ends a transfer from another thread
  and lets no other begin: the source or the target of the bytes fails. After an upload the store then connects again and
  deletes what has arrived, and a part that could not be deleted in time is named (Ctrl+C and `--timeout` in the CLI,
  4 s; `x` and quitting in the TUI). So is the part of an upload that has failed (`CardFiles.leftover`). The rules for the spools are in the guard (8.1 steps 4 and 6).
- The CLI puts the questions through `cli.commands.FileConsent` and asks once for all files of a command.
- The active job's file: any file on the card whose name without `.gcode`, `.3mf` equals `subtask_name` or the last part
  of `gcode_file`, whatever its directory and letter case. While neither names the job for sure, every printable file.
- Remote names: `RemotePath.parse` (no CR/LF/NUL, no `..`). Local targets are never derived from 3MF entry names.
- Tiers and preconditions: the file-operation table in 7.4 (`core.session.FileGuard`, same `ConfirmRequest` and
  `GuardViolation` types).
- Upload: refused while `gcodeState.isBusy` unless `safety.allow-upload-while-printing` or the explicit
  `--while-printing` flag of `files upload` / `--upload-while-printing` of `print` (research 04 §1.3 #3).
  `--force` has no effect on uploads. Delete-before-store, then `SIZE` verification; a 426 with matching size is
  success.
- Binary output to a TTY (`files download -o -`, `camera snapshot -o -`) is refused by the CLI.

### 8.6 Idle heater watch

`core.session.HeaterWatch` raises a synthetic warning event when a heater target is non-zero while `gcodeState` has
been `Idle|Finish|Failed` for more than 10 minutes (research 03 §8.2 "leaving heaters on"). The TUI shows a toast
with a one-key `Cooldown`; `status` prints a warning line.

---

## 9. Error model

- `BambuError` (section 5.7) is the only error type crossing module boundaries. Adapters catch exceptions at the
  edge and map them:

| Source | Mapped to |
|---|---|
| Paho `MqttException` reason 4 / 5, or 128 (the topic is refused, and it holds the serial number) | `AuthRejected(Mqtt)` |
| Paho reason 3 (server unavailable) | `Busy(Mqtt, …)` |
| `ConnectException`, `NoRouteToHostException`, `UnknownHostException` | `Unreachable(Mqtt, host:8883, …)` |
| Paho 32000 (timeout), `SocketTimeoutException` | `Timeout` |
| Paho 32109 (connection lost), 32104, 32102, 32111 (no connection), any other `IOException` | `ConnectionLost(Mqtt, …)` |
| any `SSLException` on 8883 that is not about trust | `Unreachable(Mqtt, host:8883, "TLS: …")` |
| `SSLHandshakeException` caused by our trust manager | the error in its `TrustFailure`: `TrustRejected(detail, presentedSpkiSha256, problem, certificate)` |
| `SSLException: Unsupported or unrecognized SSL message` on 990 | re-read one cleartext line → `Busy(Ftps, "421 …")` (research 04 §1.1) |
| FTP 530 to the login | `AuthRejected(Ftps)` |
| FTP 421 | `Busy(Ftps, text)` |
| FTP 550 / other 4xx-5xx | `FileFailure(path, text, Some(code))` |
| FTP 522, or 425/426 right after 150 | `DataChannelRefused(text)`; a 426 after an upload counts only if `SIZE` is wrong, too |
| Camera EOF before the first frame | `AuthRejected(Camera)` with hint "or the camera is unavailable" |
| Camera frame size outside 5 B..8 MiB, bad SOI/EOI | `ProtocolViolation(Camera, …)` |
| `BindException` on UDP 2021 | `Busy(Discovery, "another program owns UDP 2021")` |
| HOCON `ConfigException` | `ConfigInvalid(origin file:line, message)` |
| anything unexpected | `Unexpected(where, cause)`; stack trace to the log only |

- **Exit codes.** `ErrorKind.exitCode` (5.7) is the single source; `20-cli.md` §4 repeats the table with examples
  and must not renumber:

| Code | `ErrorKind` | When |
|---|---|---|
| 0 | — | success; `wait`: condition met; a `Safe` command that was sent but not confirmed (warning printed) |
| 1 | `Internal` | bug, protocol violation; log path printed |
| 2 | `Usage` | bad flags/arguments, unsupported `-o`, binary to a tty, unknown `--demo` scenario |
| 3 | `Config` | no/ambiguous profile, invalid config, access code unavailable, insecure credential permissions |
| 4 | `Unreachable` | connect/TLS transport failure, connection lost, phase timeout (connect, first report), FTP `421`, a non-`Safe` command not confirmed by the printer |
| 5 | `Auth` | MQTT CONNACK 4/5, FTP `530`, camera EOF before the first frame, serial mismatch |
| 6 | `Rejected` | printer answered `failed`, or the guard refused (wrong state, cold nozzle, not homed, SD card missing, over a limit, file not printable) |
| 7 | `NotConfirmed` | confirmation needed and not given, or declined |
| 8 | `JobFailed` | an awaited job ended `FAILED` or was cancelled |
| 9 | `DeveloperMode` | Authorization Control active (`fun`/`flag3`), or reply `err_code 84033543` |
| 10 | `Unsupported` | capability missing on this model, firmware or build |
| 11 | `TlsTrust` | chain not trusted, `CN != serial`, pin mismatch |
| 12 | `Partial` | a multi-target operation finished with some failures |
| 124 | `Deadline` | `--timeout` / `--deadline` passed while still connected |
| 130 | `Interrupted` | SIGINT |
- The access code never appears in an error: `Secret.toString` is `Secret(***)`, and `Redactor` (section 12) runs on
  every message before it reaches a sink.
- TUI mapping: `Unreachable`/`ConnectionLost` → link banner; `Auth` → blocking dialog with a fix action;
  `Rejected` → warning toast with the hint; `Internal` → error toast + "see log".

---

## 10. Services

### 10.0 `LanConnector` (`protocol`)

`LanConnector(tls: TlsContexts, route: PrinterTarget => LanRoute)` is the `PrinterConnector` for real printers. A
`LanRoute` holds what is not part of a `PrinterTarget`: the ports and the SNI from `ports` and `quirks` of the profile, and
`FtpsOptions` from the settings under `ftps`. Making a port contacts nobody; its `connect`, or the first file operation, does.
`camera` and `discovery` answer `Unsupported` until M11 and M6-11. In the CLI `LanSessions` makes one connector per session (20-cli §9.2).

### 10.1 TLS trust (`protocol.tls`)

`TlsContexts(pins: PinStore).forPrinter(target): Result[SSLContext]` — one context per
profile, serial and trust policy, cached in the `TlsContexts`, handed to MQTT, FTPS and camera (a shared context is also what
makes FTPS session resumption possible). `PinStore` is a trait of `protocol`, which cannot see `config`; `app` puts
`StateStore` behind it. `PinStore.Forgetful` is for ad hoc targets, about which nothing is remembered.

- `SSLContext.getInstance("TLSv1.2")` (a TLS 1.2 context does not enable 1.3 on the client side); sockets we create
  ourselves (camera) additionally set `SSLParameters.setProtocols(["TLSv1.2"])`.
- **SNI. The trust decision never depends on it**: identity is `PrinterTrustManager`'s CA + `CN == serial` or pin
  check below, performed on the certificate whatever name was sent.
  - What is known: OpenBambuAPI recommends SNI = serial as the way to make *hostname verification* pass
    (research 03 §1.1); ha-bambulab connects by IP with hostname checking off, i.e. the printers accept a
    handshake that carries no serial SNI. Whether any firmware *requires* a particular SNI is UNVERIFIED
    (OPEN-QUESTIONS H2).
  - What Paho does (verified, section 0): after the socket factory returns, `SSLNetworkModule.start()` builds a fresh
    `SSLParameters`, sets `serverNames = [new SNIHostName(<host of the connect URI>)]` and applies it. Anything a
    socket factory configured for SNI is overwritten. With `ssl://<IPv4>:8883` the ClientHello therefore carries the
    IP text as SNI; an IPv6 literal makes `SNIHostName` throw `IllegalArgumentException`. Null fields of that
    `SSLParameters` (protocols, cipher suites) leave the socket's values untouched (the M0-08 spike asserts
    that TLSv1.2 is negotiated).
  - **Default (`quirks.sni = "host"`)**: no SNI manipulation. MQTT uses `ctx.getSocketFactory` as is; the camera
    socket sets no server name. `profiles.<name>.host` must be an IPv4 literal or an RFC 1123 hostname (`HostConv`
    rejects IPv6 with "the printer is IPv4 only").
  - **`quirks.sni = "serial"`**: `protocol.tls.SniOverrideSocket`, a delegating `SSLSocket` that the MQTT socket factory
    returns; its `setSSLParameters(p)` re-imposes `serverNames = [SNIHostName(serial)]` before delegating, so what Paho
    applies later does not count. The camera socket will set the same parameter directly. `__probe mqtt` connects this
    way in the native image, too. No printer is known to need it.
  - Test (ROADMAP M0-08, then M6): `SimBroker` records the SNI and protocol of every handshake; a loopback spec
    asserts what each `quirks.sni` mode actually put on the wire.
- FTPS keeps the default (Commons Net creates its own sockets; the session cache key must stay `host:990`).
- `PrinterTrustManager extends X509ExtendedTrustManager`; `PrinterTrust.judge` decides for it in this order (research 04 §6.2):
  1. `TrustPolicy.Pin(hex)`, or with `TrustPolicy.Ca` a pin in the `PinStore`: accept iff
     `sha256(leaf.getPublicKey.getEncoded)` matches. Mismatch → `TrustRejected(…, KeyChanged)`; hint
     `bambu profile trust --reset`. A store that cannot be read is an error, not "no pin".
  2. `TrustPolicy.Ca` without a pin: PKIX path validation against `bbl-ca.pem` (all certificates in the file are
     anchors, revocation off), then the leaf subject must have exactly one `CN`, equal to the profile serial. Success
     stores the SPKI pin; if that fails the connection goes on, and the authority decides again next time. A valid chain
     with another `CN` → `TrustRejected(…, OtherDevice)`, and nobody is asked.
  3. PKIX failure: `TrustRejected(…, UnknownIssuer)`.
  4. `TrustPolicy.Insecure`: accept, log a warning every run (`LanSessions`), disable `IpFollower`, store nothing.
- **Trust on first use** is a question of the CLI, not of the handshake, whose time limit would pass while the user reads.
  `TlsProbe` makes one connection that goes no further than the handshake: it accepts every certificate, sends nothing and
  returns a `TlsGreeting` (protocol, cipher, SNI sent, chain). `PrinterTrust.judge` then says what a session would. Only an
  `UnknownIssuer` is put to the user, with subject, issuer, validity and the SHA-256 of certificate and key
  (`cli.PrinterContact.settle`: `setup`, `profile add`, `profile trust`); a yes pins the key. The login that follows is a
  new connection that accepts nothing but this key, so the access code goes to nobody else.
- A refusal is thrown as `TrustFailure`, a `CertificateException` that carries the `BambuError` through JSSE and Paho;
  adapters get it back with `TrustFailure.behind(error)`. The access code is sent after the handshake, so never to a
  server that was refused.
- The trust manager performs endpoint identification itself; `"HTTPS"` identification is set on FTPS control and data
  sockets and the camera socket (needed for resumption without EMS), never JVM-wide. Paho's own hostname check is
  off (`setHttpsHostnameVerificationEnabled(false)`).
- Never `SSLContext.setDefault`. Never a JVM-wide TLS property.
- `PahoMqtt.close()` closes the socket itself, through the socket factory it gave to Paho: Paho goes on with a connection
  attempt after the timeout, and refuses to be closed while it does.
- `bbl-ca.pem` is copied from `OpenBambuAPI/examples/ca_cert.pem` (the same five as Bambu Studio's own
  `resources/cert/printer.cer`) plus the per-model `*.cert` files of ha-bambulab; `SOURCE.txt` records repository, commit
  and SHA-256 fingerprints (research 04 §6.1), and a test compares them. Updating it is a normal PR.

JDK 25 PKIX accepts the BBL CA although it has no keyUsage extension: `TlsContextsSpec` validates the published
intermediate of a newer model up to the root of 2022. **UNVERIFIED and its fallback:** which chain the A1 mini presents.
If PKIX rejects it, trust on first use, with the fingerprint shown, still yields a pinned, working profile;
`doctor` prints the exact PKIX reason and the `openssl s_client` command to compare.

### 10.2 FTPS (`protocol.ftps`)

- `PrinterFtpsClient`: the class in research 04 §1.6, including `installReuse()` after `execPROT("P")`,
  `connect(String)` (never `InetAddress`), passive-NAT strategy that always uses the control address, no
  `FEAT`/`OPTS`/`EPSV`, `SYST_UNIX` list parsing.
- `FtpsFileStore extends FileStore`: one connection. Connects lazily on the first
  operation; closes after `ftps.idle-close` (30 s) without work in a long-lived session, immediately after the
  command in a one-shot. Optional `NOOP` keep-alive is off by default (UNVERIFIED mid-transfer).
- Operations: `list` (LIST, every line through `ListParser`, which covers the two forms of research 04 §1.2 and hands back
  the lines it cannot read; Commons Net's parser is not used, because it does not tell a date without a time from
  midnight; year-less timestamps resolved to the latest year not more than 31 days ahead), `size` (SIZE),
  `download` (SIZE first for the total, `CopyStreamListener` → `Progress`), `upload` (DELE; after a 550 SIZE must
  find nothing either, else the old file would pass for the new one; STOR, accept 226 or 426, then SIZE must equal the
  local length; what has arrived of a failed upload is deleted, unless the store was closed or the printer is gone), `delete`, `makeDirectory`.
- Progress is reported to the caller's `Progress` callback and mirrored as `TransferProgress` events on the
  session's hub, throttled to 10 per second, so the TUI and `--watch` see transfers started by anyone.
- Timeouts: connect 5 s, control 15 s, data 30 s (`ftps.data-timeout`). Every operation is bounded.
- `FTPSClient` debug trace goes to the log at `Trace` through `ProtocolCommandListener` with the `PASS` argument
  suppressed.
- Timelapse helper in `core` (uses `FileStore` only): list `/timelapse`, match `.mp4 .avi .mov`, sort by the
  timestamp in the name, stability check (two listings 2 s apart with equal size) before download, skip the newest
  file while a job runs (research 04 §5.1).
- Active-job metadata probe: try `/data/Metadata` then `/Metadata` for `plate_N.png` and `slice_info.config`
  (research 04 §1.3 #5); every directory is optional (550 → "not present").

`FtpsFileStore` works on the thread of its caller, one operation at a time (a lock, no executor of its own: the callers
are on `core.session.Io` already). `close` may be called from any thread and ends the operation that runs. The reply code
is checked after every `LIST`: a server that refuses the data connection with 522 would otherwise look like an empty
directory. What an error leaves behind:

- a negative reply: the connection stays;
- any exception: the connection is dropped, because nobody knows what the next reply would be the answer to, and the next
  operation makes another one. When the data connection broke, the server gets 2 s to say why on the control connection
  (`522`, or `425`/`426` before a byte has moved: `DataChannelRefused`);
- a connection that nobody used for 5 s is tried with `PWD` before it is relied on.

`FtpsOptions` holds the timeouts, the zone that the clock of the printer is taken to be in (that of this computer) and
`DataChannel.NewSession`, which turns session reuse off, only so that the tests and `__probe ftps` can show that the server
refuses it. `isSessionResumed` is for `doctor --ftp`.

### 10.3 Camera (`protocol.camera`)

- `Jpeg6000Source(target, ctx)`: connect 10 s, TLS 1.2, 80-byte auth packet, exact-length reads, 30 s read timeout
  as the stall watchdog, frame size bounds, SOI/EOI check, three consecutive bad frames → reconnect.
- `open()` returns the process-wide stream for that profile (reference counted); `snapshot(timeout)` reuses a live
  stream's latest frame if it is younger than 3 s, otherwise connects, reads one frame, disconnects.
- Reconnect policy: 12 quick retries 2 s apart, then every 60 s (research 04 §2.1). Stop is `socket.close()` from
  another thread (interrupt does not unblock an `SSLSocket` read).
- Display pipeline (in `tui`, off the render thread, on `deps.io`): on wake, if no decode is running, take `latest`;
  use `frame.rgba` when the source already supplied pixels (the simulator), otherwise decode `frame.jpeg` through
  the wired `JpegDecoder`; downscale to the pane's pixel box; publish the image through the `RenderBridge`.
  Never more than `connection.camera.max-fps` (default 1) decodes per second. The pane always shows frame age.
- Native binary without a decoder: see ADR-13.

### 10.4 Discovery (`protocol.discovery`)

- `SsdpListener.listen(window, onAnnouncement)`: `DatagramChannel` on the wildcard address, `SO_REUSEADDR` and
  `SO_REUSEPORT` set before `bind`, ports 2021 and 1990 (1990 best effort). **Receive only; the tool never sends a
  datagram** (no M-SEARCH). A bind failure on one port is reported and the other is still used.
- `SsdpParser`: UTF-8 with replacement, 2048-byte cap, first line `NOTIFY ` or `HTTP/1.1 200`, case-insensitive
  headers, `NT`/`ST` must equal `urn:bambulab-com:device:3dprinter:1`, `Location` must parse as IPv4, unknown headers
  kept in `Announcement.headers`, `senderMatchesLocation` computed from the datagram source.
- `IpFollower`: for a profile with `follow-ip = true` and a pin (never in `Insecure`), when the session has been
  `Reconnecting` for 30 s, listen 10 s for the profile's serial. A candidate host is used only if
  `senderMatchesLocation` and a TLS handshake to it presents the pinned key. The new host is written to `state.json`
  (not to the user's config) and reported as an event and a log line.

### 10.5 3MF (`core.threemf`)

`ThreeMf.open(path): Result[ThreeMf]` with `plates: Vector[PlateInfo]` — `java.util.zip.ZipFile` plus StAX with DTDs
and external entities disabled. Plates are enumerated from entries matching `^Metadata/plate_([1-9]\d{0,3})\.gcode$` that are not empty; metadata
from `Metadata/slice_info.config` (`prediction` seconds, `weight` grams, per-filament `id`/`type`/`color`/`used_g`,
`printer_model_id`, objects with `identify_id`), fallback to the G-code header block. Entry reads are capped
(config 4 MiB, thumbnail 8 MiB). A plate with a checksum (`plate_N.gcode.md5`) must have it, or the file is refused as
damaged: its G-code is read once for that, up to 1 GiB. A plate without one is taken as it is, and the preflight says so.
Opening a file
without a sliced plate → `NotPrintable` (exit 6). A file that says two different things is refused as damaged: two
entries with one name, a plate, a filament or a key that is there twice with different values. The reader used here and
the one in the printer might not pick the same.
`ProjectFile` is built from a `PlateInfo` plus the user's tray choices; the default mapping proposes, for each
filament, the loaded tray with the same material and nearest colour, and always goes through a confirmation that
shows the mapping (research 03 §8.2).

### 10.6 Job history (`core.history`)

`JobHistory` appends one JSON line per `JobEnded` to `$XDG_DATA_HOME/bambu-a1-mini-ctl/history.jsonl` (name, phase,
start, end, layers, duration, filament estimate when the 3MF was sent by us). Written only by long-lived sessions.
`--demo` and `--replay` never write it. Backlog (not v0.1).

### 10.7 Snapshot cache (`core.cache.SnapshotCache`) — backlog

Home of the CLI features `status --cached`, shell-prompt segments and the dynamic completion kinds `slots` and
`hms-codes` (20-cli §8.3.1, §10). Not part of v0.1.

- File: `$XDG_CACHE_HOME/bambu-a1-mini-ctl/snapshot-<profile>.json`, mode 0600, atomic replace.
- Writer: any `LongLived` session (`tui`, `status --watch`, `events`, `wait`) through its own hub subscription, at
  most once per 2 s and on every `GcodeStateChanged`. One-shots do not write it.
- Content: the same JSON model as `status --json` plus `writtenAt`, passed through the `Redactor` (serial and host
  masked when `logging.redact-identifiers` is on; never the access code).
- Reader: no network; the age is always part of the output; older than the caller's `MAX_AGE` → state `stale`,
  exit 4. `--demo` and `--replay` never write it.
- The completion caches (`files-<profile>.json`) live in the same directory and follow the same rules.

### 10.8 Hooks (`cli.hooks`) — backlog

`bambu events --hooks` runs the `hooks { }` section of the config (20-cli §8.3.3): one virtual thread with its own
hub subscription, argv arrays through `ProcessBuilder` (never a shell), event data in `BAMBU_EVENT*` environment
variables, a 30 s kill timeout per hook, failures logged and never fatal. The TUI's desktop notifications are
Glyphora's `notifyDesktop`, not hooks. Not part of v0.1.

---

## 11. Event bus

`LocalEventHub` (in `core.event`) is fed only by the session loop and read by any number of subscribers.

- **Latest state**: `hub.state` is wait-free from any thread. The loop publishes `StateUpdated` before the discrete events of
  the same step, so whoever reads an event finds the state it led to. `session.state` is the same state, except that its
  `freshness` also counts messages that changed nothing and therefore published nothing. Guard with `session.state`.
- **Per-subscriber `Mailbox`**: a bounded ring of discrete events (default 1024) plus one conflation slot for
  `StateUpdated`. Publishing never blocks the session loop:
  - `StateUpdated` replaces the slot (the `changed` sets are unioned, `full` is OR-ed).
  - A discrete event is appended; on overflow the oldest is dropped and a single `Lagged(dropped)` is placed at the
    head, with its counter increasing while the subscriber stays behind.
  - `drain` returns queued discrete events in order, then the pending `StateUpdated` last.
- **Wake-up**: `onAvailable` fires on the empty → non-empty transition only, and once at registration when events are
  already waiting (a new subscription always holds its two initial events). A reader must therefore drain until the
  mailbox is empty; one that stops earlier is not woken again. A callback that throws harms neither the publisher nor the
  other subscribers.
- When the session has ended (`LocalEventHub.close`), subscribers can still read what is queued; `take` then returns at once.
- `subscribe` and `publish` share a lock, so a new subscriber gets the current state and every event after it.

Consumers:

| Consumer | Pattern |
|---|---|
| CLI `status` | `session.awaitOnline(timeout)` then render `hub.state` |
| CLI `status --watch` (stdout is a terminal) | `uikit.LiveView` (Glyphora inline viewport) fed by `cli.StateFeed`: the newest `StateUpdated` of `sub.take`, at most one per interval |
| CLI `events`, `status --watch` (stdout is not a terminal) | `sub.take` loop; one line or one JSON object per event (NDJSON); `StateUpdated` filtered by `--field`/`Section`. No viewport, no cursor movement |
| CLI `wait --for …` | `session.awaitState(timeout)(predicate)`; exit 0, 8 (`JobEnded` failed) or 4 (timeout) |
| CLI `print --wait`, uploads | `TransferProgress` + `JobStarted`/`JobEnded` from the same subscription |
| TUI | `RenderBridge` below |
| `mqtt dump` / recorder | `SessionSettings.tap`, not the hub: a `SessionTap` gets every message of the session, both ways, from the first one on, as JSON before interpretation and before redaction. What is no JSON object is not in it |
| hooks (10.8), snapshot cache (10.7), job history (10.6) | their own subscriptions on a virtual thread |

`tui.RenderBridge` and `tui.RenderQueue` (the only code that crosses from other threads to Glyphora's render thread):

```scala
/** Hands work to the render thread, from any thread. What that thread refuses is offered again after 50 ms. */
final class RenderQueue private (owner: RenderThread.RenderLoop, ticker: Ticker):
  def post(work: => Unit): Unit     // at once if this is the render thread
  def postLast(work: => Unit): Unit // render thread only: behind what waits already
object RenderQueue:
  def capture(ticker: Ticker): RenderQueue // call from `TuiApp.onStart()`

final class RenderBridge(events: Subscription, queue: RenderQueue, apply: Vector[PrinterEvent] => Unit) extends AutoCloseable:
  private val scheduled = AtomicBoolean(false)

  def start(): Unit = events.onAvailable(() => if scheduled.compareAndSet(false, true) then queue.post(pump()))

  private def pump(): Unit =
    scheduled.set(false) // before reading: whatever arrives after the last read must be able to schedule the next one
    val batch = events.drain(RenderBridge.Batch) // 256
    try if batch.nonEmpty then apply(batch)
    finally if batch.sizeIs == RenderBridge.Batch && scheduled.compareAndSet(false, true) then queue.postLast(pump())
```

The mailbox wakes its reader only when it turns from empty to non-empty. A wake-up that is lost would therefore leave
the UI silent for good. Two things follow. When Glyphora's queue is full (`RejectedExecutionException`), the callback is
offered again instead of being forgotten. And `pump` runs until the mailbox is empty, even when `apply` throws; between
two batches it goes to the end of the queue, so that a flood does not keep input and frames waiting.

`RenderBridge` is the only bridge class; `30-tui.md` §6.4 describes how the TUI turns each drained batch into its
`Msg` values and adds a latest-wins slot for camera frames, but it does not define a second queue type. Hub event
names used by the TUI are exactly those of 5.6 (`StateUpdated`, `LinkChanged`, `GcodeStateChanged`, `HmsRaised`, …).

At most one callback of the bridge is ever pending on Glyphora's queue, so it cannot fill the 1024 places (research 01
§9) by itself, and a `pushall` burst costs one repaint. `apply` updates signals: one `Signal[PrinterState]` and what
is derived from it, and feeds toasts, the event log and effects from the discrete events.

---

## 12. Logging

`core.log.Log` — a global, lock-free front (`Log.info("mqtt", s"...")`, by-name message, level check first) that
fans out to sinks registered at startup. Levels: `Trace, Debug, Info, Warn, Error`.

| Sink | When | Notes |
|---|---|---|
| `FileSink` | every command that reads the settings (not `help`, `version`, `config`, `completion`), unless with `--demo` or `--replay` while nobody has set `logging.level` | `$XDG_STATE_HOME/bambu-a1-mini-ctl/bambu.log`, 5 MiB × 3 rotation, file mode 0600, one writer thread, line format `2026-12-25T10:11:12.123Z INFO  mqtt  message` |
| `RingSink` | TUI only | last 1000 records, info and worse, in memory for the Log screen; `TuiCmd` attaches it and hands it over as `uikit.LogRingSource`, which `tui` merges with the events (30-tui §3.8; `core.log.LogExport` writes that list to a file). `bambu logs tool [--follow] [-n N]` reads the log file (20-cli §8.9) |
| `StderrSink` | CLI mode only | `Warn` by default, `-v` Info, `-vv` Debug, `-vvv` Trace (wire payloads); coloured only on a TTY. `-q` leaves errors only; with JSON output and no `-v` there is no such sink, so that a script finds nothing but JSON |

Rules:

- **Data goes to stdout, diagnostics to stderr, and in TUI mode nothing goes to either.** Before `BambuTui.run()`,
  `tui.Launcher` removes the stderr sink, sets `System.setErr` to a stream that writes into the log, and passes `RunnerConfig.withCaptureStdio(CaptureStdio.Console(ring))`
  so stray stdout lands in the ring. All of it is restored after `run()` returns; on `Left(RunnerError)` the CLI
  prints the message and "see log: <path>".
- `protocol.mqtt.JulBridge`: `LogManager.getLogManager.reset()` once, then a single `Handler` on the
  `org.eclipse.paho` logger forwarding to `Log`: what Paho calls information or worse at `Debug`, the rest at `Trace`,
  because Paho has several lines for every message. Paho therefore never prints.
- `Redactor` runs inside `Log` before any sink: replaces the access code (exact string match for every known
  `Secret`), and with `logging.redact-identifiers = true` (default) the serial (`030***********`), the host, `sn`
  fields and packed IPs inside logged payloads. The same `Redactor` drives `mqtt dump` / `--record` (on by default
  there), the global `--redact` flag, `config view` and the `--json` output of `profile show`.
  `Redactor.text` is for lines (serial as above, host and any RFC 1918, 6598 or 3927 address as `<PRINTER_IP>`); `Redactor.json` is
  for dumps and recordings and writes the fixture placeholders (`<SERIAL>`, `<SSID>`, packed address `16908480`); it
  also removes account, cloud print and spool ids, and with `withNames(true)` the names of jobs and files (13.2). Both
  also catch serials nobody configured, by their shape (`\b0[0-9A-Z]{14}\b`), and `ip` fields written as strings; `json`
  cleans object keys and numbers too.
- `app.Wiring` installs a default uncaught-exception handler: a thread that ends with an exception is an error in the
  log, and only the end of the main thread is printed. Both pass the redactor.
- `Log.offScreen` silences the sinks that write to the terminal while the TUI or a live view draws on it, and around
  what the CLI prints itself. A crash is logged with its stack trace, and its message names the log file.
- Secrets are known to the log from the moment they are found: `Log.learn` is called for `BAMBU_ACCESS_CODE` at the
  start, by `cli.AccessCodes` and by `SessionLoop.start`. Errors on the screen and `config view` use the same redactor.
- No log call inside the per-message hot path above `Trace`.

---

## 13. Simulator (`sim`)

The simulator is the Mill module `sim` (package `io.worxbend.bambu.sim`), never part of `core` and never part of
`tui`. It is built in two stages so that work can start without socket servers:

| Stage | Contents | Lands in (ROADMAP) |
|---|---|---|
| A, in-memory | `SimPrinter`, scenarios, JSONL replay, `SimConnector` (ports implemented in memory) | M2, before any session or UI code |
| B, loopback servers | `SimServer` = `SimBroker` + `SimFtps` + `SimCamera` + `SimSsdp` over real loopback TLS, `bambu sim serve` | with the adapter each one tests (a stub in the M0 spike, then M6 `SimBroker`, M8 `SimFtps`, M11 `SimCamera`) |

### 13.1 `SimPrinter`

A deterministic fake A1 mini without a clock or thread of its own: `advanceTo(time)` lets time pass and returns the
messages of that time, `request(payload)` takes a message from the request topic. The same scenario, seed and requests
give the same messages however the time is cut up. `SimMachine` is what goes on inside, one second at a time: its own
"truth" `ujson.Obj` seeded from `sim/resources/…/base/a1mini-idle-full.json`, the temperatures, and the running
`Scenario`.

- Emits **deltas** (only keys that changed since the last emission, AMS trays by `id`) at 1 Hz of simulated time while a
  job runs, sparse frames when idle (silences of up to four minutes); answers `pushall` with the whole truth and
  `msg: 0`; answers `get_version` with `N1` modules (`ota`, `esp32`, `mc`, `th`, `ams_f1/0` with an AMS). A spool that is
  taken out shows in a delta only by its `tray_exist_bits` bit.
- Reacts to commands the way research 03 §6 describes (`SimCommands`): echoes the request with `result`, then changes its
  truth (`pause` → `gcode_state: PAUSE`, `stg_cur: 16`; `ledctrl` → `lights_report`; `M104` → target, then the
  temperature ramps with a first-order lag, about 3 °C/s nozzle and 0.5 °C/s bed; `G28` → `home_flag` bits 0-2 set after
  a delay; `M84` → bits cleared; `project_file` → `PREPARE` → heating stages → `RUNNING` …). Replies arrive after
  50-150 ms of simulated time, one request after the other. The type of every field that research 03
  section 6 shows is checked, and that `gcode_line` ends with a line feed: a string where the printer expects a number is
  refused. A command it does not know gets no answer.
- Where research 03 is silent the simulator had to choose, so nothing may be concluded about the printer from:
  a refusal other than the missing signature (`result: "fail"` and an English `reason`), `pause` being honoured in
  `PREPARE` (`resume` then goes on in `RUNNING`), a `stop` that ends in `FAILED` with `print_error 0300_400C` until the
  next job, the duration of every step, and calibration as a job with `print_type: "system"`.
- `SimQuirks`, so parsers and the session are tested against the ugly cases: `stringNumbers` (numbers as strings),
  `noMsgField`, `deviceBlock` (new-style `device.*` temperatures), `latin1Names`, `developerMode = false` (`fun` bit 29
  set, commands answered with `err_code 84033543`), `noAuthFlags` (neither `fun` nor `flag3` in any frame),
  `silentCommands` (carried out, never answered), `ignoredCommands` (neither), `ackDelay`,
  `linkDrops(every, lasting)` (the connection is lost again and again).
- Time: `SimClock` implements `Clock`. It stands still until `advance(d)` (tests) or passes by itself after `run(speed)`
  (`--demo-speed 60` prints a 2 h job in 2 min; the TUI demo hotkey cycles ×1 / ×10 / ×60). It stops at every moment at
  which an attached `SimProcess` is due, so callbacks see the exact simulated time also within one long `advance`.

### 13.2 Scenarios and replay

```scala
// sim/Scenario.scala — a scenario is data (doc comments: see the source)
enum Step:
  case Wait(time: FiniteDuration)
  case Set(path: String, value: ujson.Value)            // raw poke into the truth document
  case Heat(heater: SimHeater, target: Int, hold: Boolean = false)
  case Stage(code: Int)
  case Homed(axes: Int)
  case MotorsOff
  case Start(job: SimJob)                               // PREPARE
  case Print(toLayer: Int)                              // RUNNING, up to and including this layer
  case FilamentChange(to: Int)
  case Spool(slot: Int, spool: Option[SimSpool])        // taken out of, or put into, the AMS lite
  case Hms(attr: Long, code: Long, clearAfter: Option[FiniteDuration] = None)
  case PrintError(code: Long)
  case Ask(code: Long)                                  // print_error that waits for ams_control
  case Pause(stage: Int)                                // until `resume`
  case Disconnect(time: FiniteDuration)
  case Finish(failed: Boolean = false)
final case class Scenario(
    name: String,
    description: String,
    steps: Vector[Step],
    ams: Boolean = true,
    quirks: SimQuirks = SimQuirks(),
    cue: FiniteDuration = Duration.Zero,
)
```

`cue` is the moment a scenario is about. A one-shot command (`bambu pause --demo=benchy`) advances the clock by it before
it connects, so that it finds the printer printing; the TUI starts at zero and shows the whole scenario.

Steps run one after the other. `SimJob` (name, layers, time per layer, trays, temperatures) knows the steps of a whole
job: `preparation`, `printing` with a filament change between trays, `Finish`. A scenario with a fault takes the
preparation and prints in parts: `Print(97)`, `Spool(0, None)`, `PrintError(…)`, `Pause(6)`, …

**The scenario list. This is the only one**; `--demo[=SCENARIO]`, `BAMBU_DEMO`, `bambu sim serve --scenario`, TUI
golden tests and README captures all name scenarios from it (`Scenarios.all`, also what `--demo=?` prints):

| Name | Shows | Stage |
|---|---|---|
| `benchy` (default) | full job: prepare, bed heat, leveling, print 225 layers with layer progress, two filament changes, finish, cool | M2 |
| `idle` | quiet printer, heaters off, AMS Lite with four spools, **axes not homed** (`home_flag` bits 0-2 clear) so the `NotHomed` path is exercised | M2 |
| `monitor-only` | Developer Mode off (`fun` bit 29): banner, refused commands, light still works | M2 |
| `runout` | one colour; pause on filament runout at layer 97 (`stg_cur 6`, slot 1 empty), `print_error 0x12008011` ("AMS lite filament has run out"); after `resume` a new spool is in the slot, is loaded, and the job finishes. Not `0x07FF8007`: that is the question after an external-spool load (research 03 §4.6). Which code an A1 mini sends is UNVERIFIED | M2 |
| `first-layer-fail` | job ends `FAILED` at layer 2 with `print_error 0x03008014` + HMS `0300_1A00_0002_0001` (nozzle covered with filament) | M2 |
| `flaky-wifi` | the job of `benchy` over a link that goes down every 40 s of simulated time for 5 s: every port loses its connection, the job goes on, and a client that reconnects and asks for `pushall` is up to date again | M2 |
| `no-ams` | external spool only | later |
| `filament-change` | walks every `ams_status` sub-step of a colour change slowly | later |
| `hms-storm` | several HMS entries of every severity appearing and clearing | later |
| `legacy-firmware` | no `fun`/`flag3` in any frame; control must resolve to `Open` (7.6) | M2 (codec + guard tests) |
| `soak` | 24 simulated hours of mixed traffic for leak and drift checks | later |

`--demo` is declared with picocli `arity = "0..1"`, `fallbackValue = "benchy"` (verified on 4.7.7 with the
programmatic API: `bambu --demo status`, `bambu status --demo`, `bambu status --demo=idle` and
`bambu status --demo idle` all parse as intended; a bare `--demo` directly followed by a positional consumes it, so
scripts and docs write `--demo=NAME`). An unknown name is exit 2 with the list above.

Recording format (shared by `bambu mqtt dump --record`, fixtures and replay) — JSON Lines, one object per frame:

```json
{"t":0,"dir":"meta","v":1,"model":"N1","redacted":true,"firmware":"01.xx.xx.xx","note":"synthetic"}
{"t":120,"dir":"tx","topic":"device/<SERIAL>/request","payload":{"pushing":{"sequence_id":"40001","command":"pushall","version":1,"push_target":1}}}
{"t":410,"dir":"rx","topic":"device/<SERIAL>/report","payload":{"print":{"command":"push_status","msg":0,"gcode_state":"IDLE"}}}
```

`t` is milliseconds since the recording began; `topic` and `note`, `model`, `firmware` of the header may be missing.
`Recorder(model, redactor, clock)(write)` writes the lines while messages arrive, `Recording.parse(text)` reads them.
The `Redactor` of section 12 decides what is kept: serials, access code, host, `sn`, packed IPs, Wi-Fi SSID, `user_id`
and `cert_id`, `http(s)` links, mail and hardware addresses,
ids of cloud prints (`project_id`, `profile_id`, `task_id`, `subtask_id`, `job_id`, `design_id`, `model_id`, `trouble_id`
become `1`) and of RFID spools (`tag_uid`,
`tray_uuid` become `F…`), and (with `--redact-names`) `subtask_name`, `gcode_file`, `url` and `file` as `<NAME>`, except
the plate file inside an archive. Redaction is **on by default** in `mqtt dump --record`; `--no-redact` exists for local
debugging, prints a warning and still removes the access code.

`Replay(recording, clock)` is a `PrinterConnector` that plays the `rx` frames on schedule from the first subscription on;
`clock.run(speed)` sets the pace. Connect with its `target`: whatever serial was recorded, the version reply names the
simulator's, because the session compares it. It is read-only: every request but `get_version`, `pushall` and
`pushing.start`/`stop` is refused with `Unsupported("commands", "replay")`, and so are files, camera and discovery. The
three queries are answered from what has been played so far; before the first full frame was played they get no answer,
because the recording brings it. After the last frame the connection stays open and the state stays as it is. **A recording is
committed only after redaction and review; fixtures derived from other projects' mocks are marked
`"note":"derived from ha-bambulab MOCK-A1.json (MIT)"`.**

### 13.3 Two front ends

| Front end | What it is | Used by |
|---|---|---|
| `SimConnector extends PrinterConnector` (stage A) | in-memory `MqttPort` (callbacks from a sim thread, so threading is realistic), `FileStore` over an in-memory tree seeded with two sliced 3MFs, one unsliced file and a timelapse (transfers progress at a simulated 150 kB/s), `CameraSource`, `Discovery` returning one announcement | `--demo`, `--replay`, all `core`/`cli`/`tui`/`app` tests, README captures |
| `SimServer` (stage B) | loopback-only TLS servers on ephemeral ports with the throwaway `sim-printer.p12` (CN `03SIM0000000000`, issued through an intermediate and a root CA, both **without a keyUsage extension**, like the BBL CA): `SimBroker` (MQTT 3.1.1 subset on `MqttCodec`: CONNECT/CONNACK with `bblp` + code check, SUBSCRIBE, PUBLISH QoS 0/1, PINGREQ, DISCONNECT; records the SNI and the negotiated protocol of each handshake), `SimFtps` (implicit TLS; USER PASS PBSZ PROT TYPE PASV PWD CWD LIST NLST SIZE STOR RETR DELE MKD NOOP QUIT, 502 for all others; `requireSessionReuse` comparing `SSLSession` ids; optional spurious 426), `SimCamera` (auth packet check, framed JPEGs), `SimSsdp` (sends the NOTIFY text to `127.0.0.1` only) | `protocol` adapter tests, native smoke in CI, `bambu sim serve` for manual end-to-end runs |

`SimBroker.start(port, log)(open)` puts MQTT in front of a `SimConnector`: every client gets an `MqttPort` of its own from
`open(accessCode)`, so a wrong code, a client id that shows up twice and a lost Wi-Fi link end the way they do in memory.
`SimBroker.answering` is a broker without a printer, for tests of the transport. `SimServer.start(scenario, speed, log)`
is the whole printer: a `SimConnector` at the cue of the scenario, whose clock runs, behind these servers. Its `target`
is pinned to the key of the simulator, because no authority of Bambu Lab vouches for that. So far it has the broker and
the FTPS server.

`SimFtps.start(port, printer, log, requireSessionReuse, fault)` serves the card of a `SimConnector`: whatever goes up over
FTPS can be printed over MQTT. It is not slowed down to the speed of a printer. `PASV` names `0.0.0.0`, as some printers do.
`StoreFault` makes an upload end with a `426` although it is complete, lose a byte without a word, or run out of room; or it
locks the files that are there. What has arrived of an upload that breaks off stays on the card.

`SimConnector(scenario, clock)` is one printer; its life starts when it is made. `SimConnector.target` is the
`PrinterTarget` to connect with (profile `demo`, address 192.0.2.1, access code `00000000`); another access code is
rejected on every channel. All callbacks run on the thread that advances the clock. Calls that take time (`download`,
`upload`, `discovery.listen`) block until the clock has passed, so with a clock that is advanced by hand they belong on
another thread. While the Wi-Fi link is down every port has lost its connection and new ones fail with `Unreachable`.
`project_file` prints what is on the card: layers, duration, filaments and plate come from the archive (one of the two
sliced files holds only plate 3, as a slicer exports a single plate).

**Sim camera.** Every simulated `CameraFrame` carries both forms (5.8): `jpeg` = one of eight small pre-encoded
JPEG resources (so `camera snapshot -o f.jpg` writes a real file), and `rgba = Some(RawImage)` = a procedurally
drawn frame (bed, a part growing with the layer number, a moving toolhead). The TUI uses `rgba` when present and
calls the `JpegDecoder` only for frames without it, so the demo camera works in the native binary, which has no
decoder (ADR-13). `SimCamera` (stage B) sends only the JPEG bytes, like the printer.

`bambu sim serve [--scenario NAME] [--dev-mode off]` prints a ready-to-paste profile (`host = "127.0.0.1"`, ports,
serial, pin, a command for the access code `00000000`; 20-cli §8.10.3). Ports other than the defaults need the profile's `ports { mqtt, ftps, camera }`
override keys, which exist only for this purpose and for tunnels.

Demo rules (from the owner's `AGENTS.md`, research 02 §8.5): `--demo` performs no network I/O, reads no user config,
writes no history, and the UI shows a `DEMO` badge at all times so a screenshot cannot be mistaken for hardware.

---

## 14. Configuration and profiles

**This section owns every file name, key, environment variable and resolution order.** `20-cli.md` and
`30-tui.md` link here; they do not carry key tables of their own. The bundled `config/resources/…/reference.conf` is
14.3 verbatim (minus the example values marked as such), so "the default" always means "what 14.3 shows".

Vocabulary: a **profile** is a stored record describing one printer (`bambu profile …`); `-p/--printer NAME` selects
a profile by name.

### 14.1 Files

| Path | Format | Written by | Content |
|---|---|---|---|
| `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/config.conf` | HOCON | the user (and `bambu config set` for scalar keys when the file has no comments) | settings, and optionally `profiles { … }` |
| `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/profiles.d/<name>.conf` | HOCON | `bambu setup`, `bambu profile add/remove/rename` (whole-file, atomic) | one profile object: the keys of `profiles.<name>` at the top level |
| `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/credentials.conf` | HOCON, mode 0600, dir 0700 | `bambu setup` / `profile add` / `profile set-code` **only** after an explicit `--store file` choice | `profiles.<name>.access-code = "…"` |
| `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/theme` | Glyphora theme file | the user | optional (`Theme.parse` + the `x.*` keys of 30-tui §1.3) |
| `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/keymap` | Glyphora keymap file | the user | optional TUI rebinding (30-tui §6.8) |
| `./.bambu.conf` | HOCON | the user | project overrides: **only** `default-profile` and `defaults`; everything else in it is rejected, and so are `include` and `defaults` for the connection options (`printer`, `host`, `serial`, `tls*`, `access-code*`, `config`, `allow-insecure-permissions`) and for those that give up a check or show more (`while-printing`, `upload-while-printing`, `no-preflight`, `no-verify`, `write-test`, `store`, `reveal-serial`), so a cloned repository cannot point your access code at another host. A file that belongs to another user is refused, as it may lie in a directory for everybody |
| `$XDG_STATE_HOME/bambu-a1-mini-ctl/state.json` | JSON (ujson), 0600 | the tool | `currentProfile`, learned TLS pins, followed hosts, learned quirks, TUI runtime preferences (theme, motion, last screen) |
| `$XDG_STATE_HOME/bambu-a1-mini-ctl/bambu.log` | text | the tool | log |
| `$XDG_DATA_HOME/bambu-a1-mini-ctl/history.jsonl` | JSONL | the tool | job history |
| `$XDG_CACHE_HOME/bambu-a1-mini-ctl/` | — | the tool | downloaded 3MFs (`<size>-<name>`), thumbnails, completion caches (`files-<profile>.json`), the snapshot cache (`snapshot-<profile>.json`, 10.7) |

There is no `profiles.conf`, no `printers.d/`, no `ui.json` and no `~/.config/bambu/` directory.

XDG variables are honoured only when absolute; fallbacks `~/.config`, `~/.local/state`, `~/.local/share`, `~/.cache`.
All writes: temp file in the same directory, then `ATOMIC_MOVE` + `REPLACE_EXISTING`. `credentials.conf` is created
with `PosixFilePermissions` `rw-------` at creation time; on load, group/other bits or a foreign owner yield
`InsecurePermissions` (override: `--allow-insecure-permissions`).

### 14.2 Precedence

A file that is there and cannot be read, also behind a broken link, is an error and not a missing one: the limits of the
user may be in it. The project file is no concern in a directory that the user may not search.

Settings: command-line flag → environment variable → `./.bambu.conf` → `config.conf` → `reference.conf` (bundled
defaults, `parseResources`). Implemented as `flags.withFallback(env).withFallback(project).withFallback(user)
.withFallback(reference).resolve()` (without the process environment: `${VAR}` sees config keys only) and decoded by
hand into `Settings` case classes with path-qualified errors. An unknown key is an error, so that a misspelt safety
limit is noticed. A file that does not parse is reported by position only: its text may hold a misplaced access code.
`--yes`, `--force`, `--unsafe`, `--while-paused`, `--allow-insecure-permissions`, `--overwrite`, `--no-redact` and the
access-code flags never come from the environment or a file: as keys under `defaults` they are an error, like the options
that choose the printer.

Profile selection (`config.Profiles.select`, one function, table-driven spec):

1. `-p/--printer NAME`
2. `BAMBU_PRINTER`
3. `./.bambu.conf` `default-profile`
4. `state.json` `currentProfile` (set by `bambu profile use`)
5. `config.conf` `default-profile`
6. the only configured profile, if exactly one exists
7. ad hoc: `--host` + `--serial` (or `BAMBU_HOST` + `BAMBU_SERIAL`) both given and no profile resolved → a profile
   named `env` (TLS mode `ca`, pin not persisted unless `--save`)
8. `ProfileNotFound` with an empty name (exit 3, hint `run: bambu setup`, or the known names)

A name that is set in steps 1 to 5 and does not exist is an error; the search does not go on to another printer.

A profile name has 1 to 32 letters, digits, `-` or `_` and does not start with a sign (it is also a file name).
Names match exactly, then by unique prefix; an ambiguous prefix is exit 3 listing the candidates (`profile remove` wants the full name). A profile defined
both in `config.conf` and in `profiles.d/` is a `ConfigInvalid` (no silent winner). When a profile was resolved,
`--host`/`--serial`/`--tls`/`--tls-pin` override its fields for this run. A pin without a mode means `pin`; mode `pin`
without a pin uses the profile's.

| Variable | Meaning |
|---|---|
| `BAMBU_CONFIG` | path of `config.conf` (also `--config`) |
| `BAMBU_PRINTER` | profile name |
| `BAMBU_HOST`, `BAMBU_SERIAL` | override or define the target |
| `BAMBU_ACCESS_CODE_FILE` | file holding the access code (0600 or stricter) |
| `BAMBU_ACCESS_CODE` | access code (visible in `/proc/<pid>/environ` to the same user; documented) |
| `BAMBU_TLS`, `BAMBU_TLS_PIN` | `ca\|pin\|insecure`; `sha256:<hex>` SPKI pin |
| `BAMBU_OUTPUT`, `BAMBU_VERBOSE`, `BAMBU_REDACT`, `BAMBU_ASCII`, `BAMBU_NO_INPUT`, `BAMBU_TIMEOUT` | the global options of the same name (20-cli §2.1) |
| `BAMBU_LOG_LEVEL` | `trace\|debug\|info\|warn\|error` |
| `BAMBU_THEME`, `BAMBU_MOTION` | `ui.theme`, `ui.motion` for this run |
| `BAMBU_DEMO` | scenario name (13.2), or `1`/`true` for the default scenario `benchy`; same as `--demo[=SCENARIO]` |
| `NO_COLOR`, `FORCE_COLOR`, `CLICOLOR_FORCE`, `TERM=dumb` | colour decision (shared by picocli and Glyphora) |
| `GLYPHORA_*` | passed through to Glyphora (research 01 §13) |
| `BAMBU_LIVE*` | live test suite only (section 15.3) |

### 14.3 Full example (`config.example.conf`)

```hocon
# bambu-a1-mini-ctl — example configuration.
# Copy to ~/.config/bambu-a1-mini-ctl/config.conf. Every value shown is the default unless marked.
# This file is never rewritten by the tool while it contains comments.

schema-version = 1

# Used when no -p/--printer, BAMBU_PRINTER or `bambu profile use` selection applies.
default-profile = "mini"                      # example value

profiles {
  # `bambu setup` / `bambu profile add` write the same structure to profiles.d/<name>.conf instead.
  mini {
    name   = "Workshop A1 mini"               # display only
    host   = "<PRINTER_IP>"                   # IPv4 literal or hostname (no IPv6: the printer has none)
    serial = "<SERIAL>"                       # 15 characters, A1 mini serials start with 030
    model  = "N1"                             # N1 = A1 mini; verified against get_version on connect

    access-code {
      source = "keyring"                      # keyring | file | env | command | none (ask every time)
      # source = "file"                       # reads profiles.mini.access-code from credentials.conf (0600)
      # source = "env",     env = "BAMBU_ACCESS_CODE_MINI"
      # source = "command", command = ["pass", "show", "printers/mini"]   # argv, never a shell string
    }

    tls {
      mode = "ca"                             # ca | pin | insecure   (flag: --tls)
      # pin = "sha256:<64 hex of the leaf SubjectPublicKeyInfo>"    # required for mode = pin
    }

    follow-ip = true                          # accept a new IP from discovery if the pinned key matches (no effect yet)

    limits {                                  # may only LOWER the model's hard limits (300 / 80 on the A1 mini)
      nozzle-max = 300
      bed-max    = 80
    }

    # quirks { project-url = "sdcard", temp-path = "auto", bed-levelling-key = false,
    #          external-load-target = 254, sni = "host" }           # section 7.4
    # ports  { mqtt = 8883, ftps = 990, camera = 6000 }             # only for `bambu sim serve` and tunnels
  }

  # A second printer; the TUI switcher and `-p a1` pick it.
  # a1 { host = "<PRINTER_IP>", serial = "<SERIAL>", model = "N2S", access-code { source = "keyring" } }
}

connection {
  connect-timeout      = 5s                   # TCP + TLS + CONNACK
  first-report-timeout = 8s                   # CONNACK to the first full report
  command-timeout      = 5s                   # reply wait; observe waits are per command (7.4)
  keep-alive           = 30s
  refresh-min-interval = 30s                  # manual pushall rate limit; raise towards 5m if the printer lags
  quiet-after          = 60s                  # send pushing.start after this much silence
  backoff { initial = 1s, max = 30s }
  helper-timeout { keyring = 3s, command = 5s }   # access-code helpers (14.4)
  ftps    { data-timeout = 30s, idle-close = 30s, noop-keepalive = off }
  camera  { stall-timeout = 30s, max-fps = 1 }    # no effect yet: the camera is not built
  discovery { window = 8s, ports = [2021, 1990] } # no effect yet: `bambu discover` is not built
}

safety {
  confirm                      = "auto"       # auto: per tier (8.1) | always: every Caution command asks too
  max-state-age                = 10s          # at most 60s
  nozzle-soft-max              = 280          # y/n above this; hard limit is profiles.<name>.limits.nozzle-max
  bed-soft-max                 = 70
  jog-max-step-mm              = 10           # hard cap 10; interactive default step is 1 mm
  extrude-min-nozzle-c         = 170          # may only be raised
  extrude-max-length-mm        = 10           # hard cap 50
  allow-upload-while-printing  = false
  idle-heater-warning          = 10m          # no effect yet: nothing warns of a heater that was left on
  gcode-blocklist-extra        = []           # extra G/M words to refuse, e.g. ["M900"]
}

presets {                                     # `temp preheat <name>` and the TUI Temps screen
  pla  { nozzle = 220, bed = 60 }
  petg { nozzle = 250, bed = 70 }
  tpu  { nozzle = 230, bed = 35 }
}

ui {
  theme        = "auto"                       # auto | molten | frost | phosphor | <Glyphora preset name> | file
                                              # auto: light background -> frost, 16 colours -> phosphor, else molten
  glyphs       = "unicode"                    # unicode | nerd | ascii
  motion       = "full"                       # full | reduced | off
  frame-cap    = 20                           # frames per second upper bound for animation
  mouse        = false                        # capture disables the terminal's own text selection
  splash       = true
  experimental = false                        # shows controls that rest on UNVERIFIED protocol facts (M84, ext load)
  camera {                                    # no effect yet: the camera is not built
    renderer   = "auto"                       # auto | pixel | blocks | braille | external | off
    thumbnail  = "onscreen"                   # live | onscreen | off
    # command  = ["chafa", "-f", "symbols", "-s", "{cols}x{rows}", "-"]   # for renderer = external
  }
}

output {
  format = "human"                            # human | wide | plain | json | ndjson | raw   (20-cli §3.1)
  color  = "auto"                             # auto | always | never
}

logging {
  level              = "info"
  redact-identifiers = true                   # serial, host and sn fields in logs and dumps
  max-size           = 5MiB
  keep               = 3
}

wait   { reconnect-grace = 2m, cool-nozzle = 50, cool-bed = 35 }   # `bambu wait` (backlog)
status { line-template = "", waybar-icon = "●" }                   # `status -o line|waybar` (backlog)

hooks {
  # Backlog feature (`bambu events --hooks`, 20-cli §8.3.3). Entries: <name> { on = "<event type>", run = [argv…] }
  # argv arrays, never a shell string; event data arrives in BAMBU_EVENT* environment variables.
}

# Per-command option defaults: defaults.<command path>.<long option name>. Paths follow 20-cli §8.
defaults {
  print  { bed-leveling = true, timelapse = false }
  # status { output = "wide" }
}
```

`credentials.conf` (0600), only when `access-code.source = "file"`:

```hocon
profiles.mini.access-code = "<ACCESS_CODE>"
```

`state.json` (tool-owned, shown for reference):

```json
{ "schemaVersion": 1,
  "currentProfile": "mini",
  "profiles": { "mini": { "pin": "sha256:<64 hex>", "pinnedAt": "2026-12-25T10:00:00Z", "host": null,
                          "lastFirmware": "01.xx.xx.xx",
                          "learned": { "tempPath": "command", "projectUrl": "sdcard" } } },
  "ui": { "theme": "molten", "motion": "full", "glyphs": "unicode", "lastScreen": "dashboard",
          "cameraRenderer": "blocks" } }
```

TUI runtime preferences (what `T`, `M` and the Settings screen change) are written to `state.json` `ui`, never to
`config.conf`. Resolution for each `ui.*` value: flag (`--theme`, `--motion`, `--ascii`, `--mouse`) → environment →
`state.json` `ui` → `config.conf` `ui` → default.

### 14.4 Access-code resolution (`config.Credentials`)

One resolver, one order, table-driven spec. First hit wins; each step returns `Result[Option[Secret]]`:

1. An explicit flag source (mutually exclusive, checked after parsing, 20-cli §9.3):
   `--access-code-stdin` (first line of stdin), `--access-code-file PATH` (0600 or stricter), or `--access-code`
   (arity 0: prompt on the controlling terminal without echo; no terminal → `TerminalRequired`, exit 7).
2. `BAMBU_ACCESS_CODE_FILE`.
3. `BAMBU_ACCESS_CODE`.
4. The profile's `access-code.source`:
   - `command`: argv through `ProcessBuilder`, `connection.helper-timeout.command` (5 s), first line of stdout.
   - `keyring`: `secret-tool lookup service bambu-a1-mini-ctl serial <SERIAL>` with
     `connection.helper-timeout.keyring` (3 s); needs `DBUS_SESSION_BUS_ADDRESS`. Missing binary, no bus or
     timeout → `SecretUnavailable("keyring", reason)` (exit 3) with the hint
     `use --access-code, or: bambu profile set-code <name> --store file`. **There is no silent fall-through to a
     plaintext file.** Store: `secret-tool store --label="bambu-a1-mini-ctl <SERIAL>" service bambu-a1-mini-ctl
     serial <SERIAL>`, secret on stdin.
   - `file`: `credentials.conf`, permission-checked (group/world readable → `InsecurePermissions`).
   - `env`: the named variable.
   - `none` (`--store none`): nothing is stored.

   Only an empty answer goes on to step 5: `none`, an unset variable, no entry in `credentials.conf`, or
   `secret-tool` exiting non-zero without a complaint on stderr (its "no such item"). Every failure ends the search.
5. Interactive terminal only (stdin and `/dev/tty` usable, `--no-input` not set): masked prompt on `/dev/tty`
   (20-cli §3.3), with an offer to store it (`keyring` / `file` / `no`). Writing `credentials.conf` happens only on
   the explicit `file` answer here or `--store file`.
6. `SecretUnavailable` (exit 3), naming the source of step 4 and why it had nothing.

Helpers are looked up on `PATH` and started without `BAMBU_ACCESS_CODE` in their environment. What a `command` prints on
stderr is discarded, not reported: it may hold the code.

There is no `--access-code VALUE` form. The code is validated as 1..32 printable ASCII bytes (the camera auth packet
has a 32-byte field). It lives in a `Secret`, is registered with the `Redactor` on resolution, and is masked in every
view: `profile show` and `config view` print `********`; `--debug`, `-vvv` wire traces, `mqtt dump`, recordings and
crash output pass through the same `Redactor` (a test greps each of those outputs for the fixture code).

### 14.5 Timeouts and deadlines

Three phase timeouts, each a config key in `connection` and a field of `SessionSettings`: connect 5 s, first report
8 s, command reply 5 s (observe windows are per command, 7.4). The global `--timeout DURATION` (`BAMBU_TIMEOUT`) is
**not** a fourth phase and does not replace them: it is an overall deadline for the whole invocation (default: none).

| What expires | Error | Exit |
|---|---|---|
| connect, first report | `Unreachable` / `Timeout` | 4 |
| reply and observe window of a non-`Safe` command | `NotConfirmedByPrinter` | 4 |
| `--timeout`, `wait --deadline`, `--wait --deadline` while still connected | `DeadlineExceeded` | 124 |

### 14.6 `doctor` inputs the core provides

`core` and `protocol` expose the checks; the CLI/TUI only render them: config and permission validation; TCP reach of
8883 / 990 / 6000; TLS chain result with the exact PKIX reason, leaf CN, SPKI fingerprint, negotiated protocol and
cipher, the SNI value sent; CONNACK code; model and firmware from `get_version`; `ControlAuth` with the raw `fun` and
`flag3` values; SD card state; FTPS login, listing of `/`, whether the TLS session was resumed, and the reply to `FEAT`; camera first-frame
latency and resolution; discovery listen result; terminal capabilities (Glyphora's own doctor data); whether this
build can decode JPEG (ADR-13). `uikit.views.DoctorCheck(id, title, status, summary, hints, details)` is one of them.

`doctor` ends with a **capability matrix** computed from those checks, so a first-time user sees in one place what
works in the printer's current mode:

| Capability | Needs | How `doctor` decides (read-only unless `--write-test`) |
|---|---|---|
| monitor (status, HMS, AMS) | MQTT read | full report received |
| light | MQTT write, no Developer Mode | reported as available when MQTT auth succeeded (never toggled by `doctor`) |
| control (pause, stop, temperatures, motion, print) | `ControlAuth.Open` | from `fun`/`flag3`; `doctor` does **not** send a control command to find out |
| files: list / download | FTPS login + `LIST` | `--ftp` |
| files: upload / delete | FTPS `STOR` | `--ftp --write-test` only: `STOR` of a 1-byte `/bambu-ctl-doctor.tmp`, `SIZE`, `DELE`; asks first (Confirm); refused while a job is active |
| camera | port 6000 auth + first frame | `--camera` |
| camera preview in the TUI | a JPEG decoder in this build | `Platform.jpeg.isDefined` |

---

## 15. Testing strategy

### 15.1 Per layer

| Layer | Kind | What is asserted | Tools |
|---|---|---|---|
| `core.report` | unit + table-driven | `Lenient` accepts number/string forms; every `Projector` rule of 6.4; `StageTable`, HMS id formatting, `home_flag` bits, fan percent rounding | ScalaTest |
| `core.report` | **golden JSON** | fixture report → `PrinterState` rendered as canonical JSON (`CanonicalJson`, every field under its Scala name; not a public format) equals `golden/<name>.json` (`BAMBU_GOLDEN_UPDATE=1` rewrites) | fixtures in 15.2 |
| `core.report` | **stream replay** | a JSONL stream is fed frame by frame; invariants after every frame: no field that was `Some` becomes `None` without a full frame or IDLE reset ("never flickers to zero", research 02 §7.4); final state equals the golden; event sequence equals `golden/<name>.events.txt` | `sim.Replay` format |
| `core.report` | property | merging a full frame, then any permutation-safe split of a second full frame into deltas, equals merging the second full frame | ScalaCheck not needed: hand-rolled generator over fixture keys |
| `core.command` | golden payloads | every `Command` in the catalog encodes to the exact JSON of research 03 §6 (`golden/commands/<name>.json`); field types checked (string vs int) | — |
| `core.session` | deterministic simulation | `SessionLoop` with `SimConnector` + manual `SimClock`: connect sequence, ack correlation, each `AckMode`, timeouts → `Unconfirmed`, 84033543 handling, backoff schedule, pushall throttle, inbox overflow resync, close semantics | no sleeps; the clock is advanced |
| `core.session` | **safety matrix** | for every `Command` × every `GcodeState` × `ControlAuth` × overrides: the `Verdict` (and its `ConfirmStyle`) equals a checked-in table (`golden/guard-matrix.tsv`, the machine form of 8.3). A new command without a row fails the build. Named cases: `Pause` is `Allowed` in `Running`/`Prepare` with default overrides; `Jog` is `Refused(NotHomed)` on an unhomed axis and after `MotorsOff`; `force` never changes a readiness refusal; `ControlAuth` resolves to `Open` on a full frame without `fun`/`flag3` | — |
| `core.session` | property | `Limits.merge`: effective value never exceeds the hard value for any generated config; no config lowers a tier | hand-rolled generator |
| `docs` | consistency | `scripts/check-docs.sh`: the rules of `00-contracts.md` §7 (retired names, scenario names, command paths, no real printer data) | grep |
| `core.session` | G-code classifier | table of lines → class; blocklist; limits on `S` values | — |
| `core.threemf` | fixtures | plate enumeration (single plate numbered 3), `slice_info` parsing, unsliced file refusal, XXE/zip-bomb hardening | tiny 3MFs built by a test helper (`ZipOutputStream`), no slicer needed |
| `core.event` | unit | conflation, overflow → `Lagged`, wake-up only on empty → non-empty, close unblocks `take` | — |
| `config` | unit | precedence chain; profile selection as a table over the eight steps of 14.2; duplicate profile; permission refusal; access-code resolution as a table over the six steps of 14.4 with a fake `secret-tool` script on `PATH` (including "keyring fails → error, no file read"); the fixture code never appears in `--debug`, `config view`, a dump or a crash trace; atomic write | temp dirs |
| `protocol.tls` | unit | trust manager: pin match/mismatch, CA + CN check, CN mismatch, TOFU path; certificates generated once and stored as test resources | — |
| `protocol.mqtt` | loopback integration | `PahoMqtt` against `SimBroker` over TLS: connect, bad code → `AuthRejected`, subscribe, publish QoS 0/1, connection drop → `onConnectionLost`; the SNI and protocol the broker saw equal what `quirks.sni` promises (10.1) | `sim.SimServer` |
| `protocol.ftps` | loopback integration | `FtpsFileStore` against `SimFtps` with `requireSessionReuse = true`: list, upload + SIZE verify, spurious 426 tolerated, download, delete; without `installReuse()` the same test must fail (guards the workaround) | — |
| `protocol.camera` | loopback integration | auth packet bytes, frame parsing, EOF-before-frame → `AuthRejected`, oversize frame → `ProtocolViolation`, stall → reconnect | `SimCamera` |
| `protocol.discovery` | unit + loopback | parser on the captured text of research 04 §3.2 and on malformed input; listener receives a datagram sent to `127.0.0.1` | — |
| `uikit` | **snapshot** | each view rendered with `Snapshot.render(Size(w, h))` at 3 widths × themes `Dark`/`Ansi16`/NoColor, compared to `golden/*.txt` | `tui-test` |
| `cli` | parse + golden | every `--help` (width 100, `Ansi.OFF`); completion scripts; table of argv → exit code + stdout/stderr against `SimConnector`; `--dry-run` prints the golden payloads; `Confirm`/`Typed` commands exit 7 without `--yes`; `pause` exits 0 with no `--yes` and no tty; parse tests for every global option before **and** after the subcommand; under a pty with stdout piped, `stop --json` writes the question to the tty and only valid JSON to stdout | `StringWriter` out/err injected through `AppContext` (commands never call `Console.print`), width 80 and no colour pinned; one pty test (`script`/`pyte`) |
| `tui` | **headless** | `Pilot` + `HeadlessBackend`: per screen `assertGolden`; flows (pause → confirm dialog → `CommandSent`), reconnect banner under `flaky-wifi`, monitor-only banner, palette runs a CLI command; app-owned timers through the injected `ManualTicker` (`TuiDeps.ticker`), animation instants through `AnimationClock.freezeAt(t)`; widgets asserted with the `…At(elapsed)` twins; every screen's merged `KeyBindings` constructed through `KeyBindings.modes(...)` so a prefix collision fails here, not at startup; 30 synthetic jog presses in one second publish at most the `JogGate` budget. Recipe in 30-tui §6.9 | `tui-test`, one JVM per class |
| `app` | end to end | `Wiring.run(argv)` with `--demo`: exit codes, no file written outside the temp `XDG_*` dirs, no socket opened (a `SecurityManager`-free check: `SimConnector` only, `LanConnector` constructor throws in test wiring) | — |
| packaged jar + native binary | smoke (CI) | `scripts/smoke-cli.sh`: `--version`, `--help`, unknown flag → 2, `status --demo=idle -o json`, `completion bash`, then `sim serve` in the background and `status`, `light on`, `files ls`, `camera snapshot` against it over real loopback TLS; every call under `timeout`, exit codes asserted | bash |
| packaged binary | PTY smoke (CI) | `scripts/smoke-pty.py`: start `bambu tui --demo benchy` in a pseudo-terminal, wait for the dashboard text, press keys, quit, assert exit 0 and a restored terminal | `pyte==0.8.2` |
| docs | snapshot drift | `tui.test` `SnapshotMain` renders every screen from deterministic scenarios to `docs/assets/*.svg|txt` (`scripts/capture-snapshots.sh`); `scripts/check-snapshots.sh` does it again in a temporary directory and fails on any byte difference | — |

Conventions: `AnyFunSuite`; file suffix `Spec.scala`; fixtures under `<module>/test/resources/fixtures/`; no test
sleeps longer than 200 ms (use `SimClock`/`ManualTicker`; the one exception is the frame-budget soak tagged `slow`, 30-tui §6.9); no test binds a non-loopback address; no test reads the
user's real `XDG_*` directories (the test trait sets them to a temp dir through `forkEnv`).

### 15.2 Fixtures

| Fixture | Origin | Status |
|---|---|---|
| `reports/a1-full.json`, `a1-version.json` | derived from `ha-bambulab/.../mock_data/MOCK-A1.json` (MIT), serials replaced | available now; A1, not A1 mini |
| `reports/p1p-noams-deltas.json` | JSON array of frames: the full frame derived from `MOCK-P1PNOAMS.json`, then synthetic deltas (the mock holds none) | available now; delta-style printer without AMS |
| `reports/a1mini-*.json`, `streams/a1mini-*.jsonl` | `bambu mqtt dump --record FILE` (redacted by default) on the owner's printer | **to be captured in the first hardware session**; until then synthetic A1-mini variants from `SimPrinter` stand in and are labelled `synthetic` |
| `streams/sim-*.jsonl` | recorded from `SimPrinter` scenarios with `bambu __sim`; `StreamCmdSpec` fails when they differ from what the simulator says now | generated, deterministic; `StreamReplaySpec` checks its invariants on every file in `streams/` |
| `threemf/*.3mf` | built by the test helper; later one real sliced plate for `N1` exported from Bambu Studio | helper now, real file later |

Every fixture directory has a `README.md` naming origin and licence. A CI step greps fixtures for the patterns of a
real serial (`\b0[0-9A-Z]{14}\b` not equal to the sim serial), any `sn` value other than the sim serial or `<SERIAL>`,
private IPv4 ranges, packed `net.info[].ip` integers other than `192.0.2.1` (`16908480`), and 8-character access-code
shaped values next to `access`, and fails on a hit.

### 15.3 Live-printer smoke suite (opt-in)

`protocol/test/src/…/live/*LiveSpec.scala`, base trait `LiveSpec`: it finds the printer, and its tests
are **cancelled** when not enabled (they still compile in every build). The tests themselves are in traits such as
`ReadOnlyTests`, which `ReadOnlyTestsSpec` also runs against `SimServer` in every build. Each adapter brings its live test
with it: so far there are the certificate, the session and the files. What they note down for the hardware log is redacted.

| Variable | Effect |
|---|---|
| `BAMBU_LIVE=1` | enable read-only tests: TLS chain dump, connect, `get_version` is `N1`, first full frame, `ControlAuth`, FTPS `LIST /`, discovery listen 10 s, camera one frame |
| `BAMBU_LIVE_HOST`, `BAMBU_LIVE_SERIAL`, `BAMBU_LIVE_ACCESS_CODE_FILE` | target (never from a committed file) |
| `BAMBU_LIVE_TLS_PIN` | `sha256:<hex>`, should the bundled authorities not vouch for the printer (H8) |
| `BAMBU_LIVE_WRITE=1` | additionally: light off → on → restore; upload a 1 KiB file to `/bambu-ctl-live-test.txt`, verify, delete; `Cooldown` when idle. Refuses to run unless `gcodeState` is `Idle`/`Finish`/`Failed` |
| `BAMBU_LIVE_FTPS_NO_REUSE=1` | one extra test of `FtpsLiveSpec` without `installReuse()` to answer whether the A1 mini enforces session reuse; it notes the answer and passes either way |

New fixtures are recorded with `bambu mqtt dump --record`.

Never automated, whatever the variables: motion, heating to print temperature, starting a job, calibration. Those
are manual checklist items in `docs/hardware-log.md`. Run with `./mill protocol.test.testOnly '*LiveSpec'`.
CI never sets these variables. Results from hardware are reported separately from simulator results in PRs and the
README (house rule, research 02 §8.5).

---

## 16. Packaging and CI

### 16.1 Artifacts

| Artifact | Built from | Command | Contents |
|---|---|---|---|
| `bambu` native binary | `native` (image of `app`, entry `io.worxbend.bambu.app.Main`) | `./mill show native.nativeImage` | single file, about 40 MB, no JVM needed; camera pane limited (ADR-13) |
| `bambu.jar` | `desktop` assembly (entry `io.worxbend.bambu.desktop.JvmMain`) | `./mill desktop.writeAssembly` | about 23 MB; needs Java 25; full camera pane |
| `bambu` launcher for the jar | `scripts/bambu` | — | runs the `bambu.jar` beside it with `java --enable-native-access=ALL-UNNAMED ${BAMBU_JAVA_OPTS:-}` of `JAVA_HOME` or `PATH`; exit 127 if there is none, or one older than 25 |
| release tarballs | `scripts/package.sh` | `scripts/package.sh --target linux-amd64` or `linux-arm64` (on that machine), `--jvm` | `bambu-a1-mini-ctl_<version>_linux-amd64.tar.gz`, `…_linux-arm64.tar.gz` (binary, `LICENSE`, `THIRD-PARTY-LICENSES/`, `README.md`, `CHANGELOG.md`, `config.example.conf`, completions), `bambu-a1-mini-ctl_<version>_jvm.tar.gz` (the same with jar + launcher), a `.sha256` for each; `checksums.txt` joins them in the release. It refuses to pack what contains the path of the build directory, and a library that `THIRD-PARTY-LICENSES/README.md` does not list in that version (`scripts/check-licences.py --jvm` or `--native`), or whose SHA-256 is not the one in `scripts/library-checksums.txt` |
| installer | `scripts/install.sh` | `scripts/test-install.sh` tries it in a temporary `HOME` | `~/.local/lib/bambu-a1-mini-ctl` and links from `~/.local/bin` and the completion directories (`--prefix`); no sudo, SHA-256 always checked, the tarball's `bambu --version` must run before anything is replaced, files that it did not make are never touched, `--uninstall` |

Optional later: a JDK 25 AOT cache for the jar (`java -XX:AOTCacheOutput=bambu.aot -jar bambu.jar --version`, about
150 ms → faster starts, research 05 §A9); Homebrew/AUR packaging.

Version: `Versions.project` in `build.mill` → generated `cli.BuildInfo` (`version`, `commit`, `buildDate`,
`glyphora`). A release tag `vX.Y.Z` must equal it.

### 16.2 Native image

Options are in `build.mill` only (`native.nativeImageOptions`, section 17.1); there is no `native-image.properties`.
GraalVM pin `graalvm-community:25.0.2` (the one Glyphora and airgradient use; resolvable by Mill, verified). Keep
`-release:25` and the GraalVM major equal (research 02 §5).

Reflection approach, per dependency:

| Dependency | Needs | Provided by |
|---|---|---|
| picocli | nothing, **as long as no annotation is used** and `Ansi.AUTO` is never consulted | ADR-05 (verified) |
| Glyphora, JLine 4, ujson, Typesafe Config (`parse*` only), Scala library | nothing | verified |
| Paho | one reflective constructor ×2, one service file, two resource bundles | section 16.3 (verified) |
| our classpath resources | resource globs | section 16.4 (verified for `core`) |
| Commons Net | nothing | verified natively against `SimFtps` (M0-09), listing parser included; if a later operation needs a class by name, add it to `bambu-protocol/reachability-metadata.json` |
| `javax.imageio` / AWT | **must not be reachable** | ADR-13 + boundary check |

Mill's `NativeImageModule` does **not** fetch the GraalVM reachability-metadata repository (verified by the Paho
failure). Anything a future dependency needs is vendored under
`<module>/resources/META-INF/native-image/<group>/<artifact>/reachability-metadata.json` with a `SOURCE.txt`.

`scripts/spike-native.sh mqtt|ftps` builds the binary and runs its hidden `__probe <name>` command against
`__probe serve-<name>`, a loopback server started from the jar. The probe reads the port from `BAMBU_PROBE_PORT` and
always connects to 127.0.0.1.

Lesson carried over from the owner's nerd-fonts build: a native binary can print the right answer and still hang or
crash at exit; smokes assert exit codes under `timeout`, never grep stdout alone.

### 16.3 `protocol/resources/META-INF/native-image/org.eclipse.paho/org.eclipse.paho.client.mqttv3/reachability-metadata.json`

Base: `oracle/graalvm-reachability-metadata` at commit `fb64d20e`, path
`metadata/org.eclipse.paho/org.eclipse.paho.client.mqttv3/1.2.5/reachability-metadata.json` (CC0). Two additions
(the `messages` bundle and `ResourceBundleCatalog`) so `MqttException.getMessage` carries text natively.

```json
{
  "reflection": [
    {
      "condition": { "typeReached": "org.eclipse.paho.client.mqttv3.logging.LoggerFactory" },
      "type": "org.eclipse.paho.client.mqttv3.logging.JSR47Logger",
      "methods": [ { "name": "<init>", "parameterTypes": [] } ]
    },
    {
      "condition": { "typeReached": "org.eclipse.paho.client.mqttv3.internal.MessageCatalog" },
      "type": "org.eclipse.paho.client.mqttv3.internal.ResourceBundleCatalog",
      "methods": [ { "name": "<init>", "parameterTypes": [] } ]
    }
  ],
  "resources": [
    {
      "condition": { "typeReached": "org.eclipse.paho.client.mqttv3.internal.NetworkModuleService" },
      "glob": "META-INF/services/org.eclipse.paho.client.mqttv3.spi.NetworkModuleFactory"
    },
    { "bundle": "org.eclipse.paho.client.mqttv3.internal.nls.logcat" },
    { "bundle": "org.eclipse.paho.client.mqttv3.internal.nls.messages" }
  ]
}
```

### 16.4 Resource metadata (one file per module that ships resources)

`core/resources/META-INF/native-image/io.worxbend/bambu-core/reachability-metadata.json`:

```json
{
  "resources": [
    { "glob": "io/worxbend/bambu/core/**" }
  ]
}
```

Same shape for `protocol` (`io/worxbend/bambu/protocol/**`), `config` (`io/worxbend/bambu/config/**`) and `sim`
(`io/worxbend/bambu/sim/**`). Resources are always loaded with
`getClass.getResourceAsStream("/io/worxbend/bambu/<module>/…")`; no classpath scanning anywhere.

### 16.5 CI gates (GitHub Actions)

`checks.yml` on push to `main`, pull requests and manual dispatch (the file is in 17.4):

1. `./mill --no-daemon mill.scalalib.scalafmt/checkFormatAll`
2. `./mill --no-daemon __.fix --check`
3. `./mill --no-daemon __.compile`
4. `./mill --no-daemon __.test` (live suites cancel themselves)
5. `scripts/check-boundaries.sh` (import rules of 3.1, fixture hygiene of 15.2) and `scripts/check-docs.sh`
6. `scripts/check-snapshots.sh`
7. `./mill --no-daemon desktop.writeAssembly` → `scripts/smoke-cli.sh --jar dist/bambu.jar --loopback` → `scripts/pty-contract.py --jar dist/bambu.jar` → `scripts/smoke-pty.py`
8. job `native-smoke`: `./mill --no-daemon show native.nativeImage` → `scripts/smoke-cli.sh --bin <path> --loopback` →
   `scripts/smoke-pty.py` → `scripts/spike-native.sh mqtt` and `ftps`, so a change that breaks TLS, MQTT or FTPS only in
   the native image fails here
   Both jobs also run `scripts/package.sh` and `scripts/test-install.sh` with the tarball
9. job `actionlint`

`release.yml` on a tag `vX.Y.Z` (17.5): tag equals `Versions.project`; all of `checks.yml`; matrix `ubuntu-24.04`
(amd64) and `ubuntu-24.04-arm` (arm64) because native-image cannot cross-compile; `scripts/package.sh` with its glibc
ceiling check (`objdump -T`, reject symbols newer than 2.34) and `scripts/test-install.sh`; `gh release create` with the
tarballs, `install.sh` and `checksums.txt`. It uses no cache. If arm64 fails, the release comes without it (section 19,
row 16) and the run says so. Only the last job may write.

`nightly.yml` runs `./mill tui.test.slow` every night on `main` and on manual dispatch: the real-time tests of 30-tui §6.9.

Actions are pinned by commit SHA with a version comment, `permissions: contents: read` by default,
`persist-credentials: false` on every checkout; the pins are updated by hand (no Dependabot). No job can reach a
printer: runners have no route to one and no workflow sets `BAMBU_LIVE`.

---

## 17. Build file skeletons (ready to paste)

### 17.1 `build.mill` (compiled and run as shown)

```scala
//| mill-version: 1.3.0
//| mvnDeps: ["com.goyeau::mill-scalafix::0.6.2", "ch.epfl.scala:scalafix-interfaces:0.14.9"]
package build

import com.goyeau.mill.scalafix.ScalafixModule
import mill.*
import mill.javalib.NativeImageModule
import mill.scalalib.*
import mill.scalalib.scalafmt.ScalafmtModule

object Versions:
  val project        = "0.1.0"
  val scala          = "3.10.0"
  val glyphora       = "0.20.0"
  val picocli        = "4.7.7"
  val ujson          = "4.4.3"
  val paho           = "1.2.5"
  val commonsNet     = "3.13.0"
  val commonsIo      = "2.22.0"
  val typesafeConfig = "1.4.10"
  val scalatest      = "3.2.20"
  val graalvm        = "graalvm-community:25.0.2"

object Deps:
  val ujson          = mvn"com.lihaoyi::ujson:${Versions.ujson}"
  val paho           = mvn"org.eclipse.paho:org.eclipse.paho.client.mqttv3:${Versions.paho}"
  val commonsNet     = mvn"commons-net:commons-net:${Versions.commonsNet}"
  val commonsIo      = mvn"commons-io:commons-io:${Versions.commonsIo}"
  val typesafeConfig = mvn"com.typesafe:config:${Versions.typesafeConfig}"
  val picocli        = mvn"info.picocli:picocli:${Versions.picocli}"
  val glyphoraDsl    = mvn"com.worxbend::tui-dsl:${Versions.glyphora}"
  val glyphoraTest   = mvn"com.worxbend::tui-test:${Versions.glyphora}"
  val scalatest      = mvn"org.scalatest::scalatest:${Versions.scalatest}"

trait BambuModule extends ScalaModule, ScalafmtModule, ScalafixModule:
  def scalaVersion  = Versions.scala
  def repositories  = Seq("https://repo.maven.apache.org/maven2")
  def scalacOptions = Seq(
    "-deprecation",
    "-feature",
    "-unchecked",
    "-Werror",
    "-Wunused:all",
    "-Wvalue-discard",
    "-Wnonunit-statement",
    "-Wsafe-init",
    "-release:25",
    // Else the jar tells in which directory it was built.
    s"-sourceroot:${mill.api.BuildCtx.workspaceRoot}",
  )

  trait BambuTests extends ScalaTests, TestModule.ScalaTest, ScalafmtModule, ScalafixModule:
    def mvnDeps          = Seq(Deps.scalatest)
    // Fluent test drivers (Glyphora `Pilot`) return `this`; discarding it is the point.
    def scalacOptions    = super.scalacOptions().filterNot(Set("-Wnonunit-statement", "-Wvalue-discard"))
    def forkArgs         = Seq("--enable-native-access=ALL-UNNAMED")
    def testForkGrouping = discoveredTestClasses().map(Seq(_))

    /** No test may see the user's files or desktop keyring, whatever it forgets to override. */
    def forkEnv = Task:
      super.forkEnv() ++ Map(
        "XDG_CONFIG_HOME"          -> (Task.dest / "config").toString,
        "XDG_STATE_HOME"           -> (Task.dest / "state").toString,
        "XDG_DATA_HOME"            -> (Task.dest / "data").toString,
        "XDG_CACHE_HOME"           -> (Task.dest / "cache").toString,
        "DBUS_SESSION_BUS_ADDRESS" -> "",
      )

/** Pure domain: state document + merge, typed projections, command ADT, guard, event hub, session, ports. */
object core extends BambuModule:
  def mvnDeps = Seq(Deps.ujson)
  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(sim)

/** Network adapters behind core ports: TLS trust, MQTT (Paho), FTPS (Commons Net), camera, discovery. */
object protocol extends BambuModule:
  def moduleDeps = Seq(core)
  def mvnDeps    = Seq(Deps.paho, Deps.commonsNet, Deps.commonsIo)
  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(sim, core.test)

/** XDG paths, HOCON decoding, printer profiles, credential resolution. */
object config extends BambuModule:
  def moduleDeps = Seq(core)
  def mvnDeps    = Seq(Deps.typesafeConfig)
  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(core.test)

/** Fake printer: scripted/replayed reports, in-memory ports, loopback TLS broker + FTPS + camera. */
object sim extends BambuModule:
  def moduleDeps = Seq(core)
  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(core.test)

/** Glyphora theme and view components shared by CLI print mode and the TUI. */
object uikit extends BambuModule:
  def moduleDeps = Seq(core)
  def mvnDeps    = Seq(Deps.glyphoraDsl)
  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(core.test)
    def mvnDeps    = super.mvnDeps() ++ Seq(Deps.glyphoraTest)

/** picocli command tree, output renderers, exit codes, BuildInfo. */
object cli extends BambuModule:
  def moduleDeps = Seq(core, config, protocol, sim, uikit)
  def mvnDeps    = Seq(Deps.picocli)

  def generatedSources = Task:
    super.generatedSources() ++ Seq(buildInfoSources())

  def gitCommit = Task.Input:
    val result = os
      .proc("git", "rev-parse", "--short=12", "HEAD")
      .call(cwd = mill.api.BuildCtx.workspaceRoot, check = false, stderr = os.Pipe)
    val sha = result.out.trim()
    if result.exitCode == 0 && sha.nonEmpty then sha else "unknown"

  def buildDate = Task.Input:
    Task.env.getOrElse("BAMBU_BUILD_DATE", "unknown")

  def buildInfoSources = Task:
    def lit(value: String): String =
      value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
    val out = Task.dest / "io" / "worxbend" / "bambu" / "cli" / "BuildInfo.scala"
    os.write.over(
      out,
      s"""package io.worxbend.bambu.cli
         |
         |/** Build-time constants generated by `build.mill`; do not edit by hand. */
         |object BuildInfo:
         |  val version: String   = "${lit(Versions.project)}"
         |  val commit: String    = "${lit(gitCommit())}"
         |  val buildDate: String = "${lit(buildDate())}"
         |  val glyphora: String  = "${lit(Versions.glyphora)}"
         |""".stripMargin,
      createFolders = true,
    )
    PathRef(Task.dest)

  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(core.test)

/** Full-screen Glyphora application. Talks to core ports only; never imports protocol or picocli. */
object tui extends BambuModule:
  def moduleDeps = Seq(core, uikit)
  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(sim, uikit.test, core.test)
    def mvnDeps    = super.mvnDeps() ++ Seq(Deps.glyphoraTest)

/** Wiring and the AWT-free entry point (`Main`). This is what the native image links. */
object app extends BambuModule:
  def moduleDeps = Seq(cli, tui)
  def mainClass  = Some("io.worxbend.bambu.app.Main")
  def forkArgs   = Seq("--enable-native-access=ALL-UNNAMED")
  object test extends BambuTests:
    def moduleDeps = super.moduleDeps ++ Seq(sim, tui.test)

/** JVM-only extras (`javax.imageio` JPEG decoding for the camera pane) and the jar entry point (`JvmMain`).
  * Kept out of `app` because any reachable `javax.imageio` call crashes a native image at run time.
  */
object desktop extends BambuModule:
  def moduleDeps = Seq(app)
  def mainClass  = Some("io.worxbend.bambu.desktop.JvmMain")
  def forkArgs   = Seq("--enable-native-access=ALL-UNNAMED")
  // the same for a plain `java -jar`, which otherwise begins with a warning about JLine's terminal library
  def manifest   = Task { super.manifest().add("Enable-Native-Access" -> "ALL-UNNAMED") }

  def writeAssembly(dest: String = "dist/bambu.jar") = Task.Command:
    val out = os.Path(dest, mill.api.BuildCtx.workspaceRoot)
    os.makeDir.all(out / os.up)
    os.copy.over(assembly().path, out, createFolders = true)
    println(out)

  object test extends BambuTests

/** GraalVM native image of `app`. Separate module so the JVM modules never need the GraalVM toolchain. */
object native extends BambuModule, NativeImageModule:
  def moduleDeps = Seq(app)
  def mainClass  = app.mainClass()
  def jvmVersion = Versions.graalvm
  def nativeImageOptions = Seq(
    "--no-fallback",
    "-Os",
    // GraalVM 25 defaults to x86-64-v3 on amd64, which aborts on older CPUs and default VMs.
    "-march=compatibility",
    "--initialize-at-build-time=scala",
    // The generator of `scala.util.Random` must get its seed when the tool starts, not when it is built.
    "--initialize-at-run-time=scala.util.Random,scala.util.Random$",
    // JLine 4 loads its JNI terminal library through a restricted method (JEP 472).
    "--enable-native-access=ALL-UNNAMED",
    "-H:+ReportExceptionStackTraces",
    // Suppresses JDK 25's sun.misc.Unsafe banner triggered by scala.runtime.LazyVals$.
    "-J-Dsun.misc.unsafe.memory.access=allow",
  )
```

Notes:

- `native` has no sources; `./mill __.compile` still evaluates it and therefore downloads GraalVM once (cached under
  `~/.cache/coursier`). CI caches that directory.
- Every module has a `package.scala` with a documented, empty `package object`. A file with only a package clause does
  not compile here: Scala 3.10 warns that it defines nothing, and `-Werror` makes that fatal.
- The `sim` dependency of `protocol.test` gives adapter tests the loopback servers without making `protocol` depend
  on `sim` at run time.
- `app.run` is the developer entry point: `./mill app.run status --demo=idle` (arguments directly after `app.run`).
- `forkEnv` of `BambuTests` points the `XDG_*` directories into `Task.dest` and hides the session bus, so a test that
  forgets its own temp directory still cannot reach the user's files or keyring.

### 17.2 `.scalafmt.conf` and `.scalafix.conf` (verified with the build above)

```hocon
version = "3.11.5"
runner.dialect = scala3
maxColumn = 120
align.preset = most
docstrings.style = Asterisk
docstrings.wrap = no
docstrings.blankFirstLine = yes
rewrite.rules = [AvoidInfix, RedundantParens, SortModifiers, Imports]
rewrite.imports.sort = scalastyle
rewrite.sortModifiers.order = [implicit, final, sealed, abstract, private, protected, lazy, override]
rewrite.trailingCommas.style = always
rewrite.scala3.convertToNewSyntax = true
rewrite.scala3.removeOptionalBraces = yes
newlines.beforeMultiline = fold
newlines.afterCurlyLambdaParams = squash
assumeStandardLibraryStripMargin = true
```

```hocon
rules = [
  OrganizeImports
  DisableSyntax
]
OrganizeImports.targetDialect = Scala3
OrganizeImports.removeUnused = false
OrganizeImports.groupedImports = Explode
OrganizeImports.groups = ["io.worxbend.", "re:javax?\\.", "scala.", "*"]
DisableSyntax.noVars = true
DisableSyntax.noReturns = true
DisableSyntax.noNulls = true
DisableSyntax.noThrows = false
DisableSyntax.noWhileLoops = false
DisableSyntax.regex = [
  { id = defaultLocaleCaseFolding
    pattern = "\\.to(Lower|Upper)Case(\\(\\)|\\b(?!\\())"
    message = "Default-locale case folding: pass Locale.ROOT, e.g. toLowerCase(Locale.ROOT)." }
]
```

`noVars` and `noNulls` are on; `noWhileLoops` is off because the session loop and the codecs use loops. Where Java
interop forces `null` or a confined `var` is the honest choice (the session loop's private state, picocli setters,
`KeyStore.load(null, null)`), mark the line: `// scalafix:ok DisableSyntax.null` (verified to work). Keep such lines
inside `session/`, `protocol/`, `cli/dsl/` and the simulator.

### 17.3 Sidecar files

`.mill-version`

```
1.3.0
```

`.mill-jvm-version`

```
temurin:25
```

`./mill`: copy the committed wrapper from `worxbend/nerd-fonts-installer-scala` (same Mill version).

Additions to the existing `.gitignore`:

```gitignore
out/
dist/
.bsp/
.metals/
.bloop/
.idea/
*.log
# never commit captures or credentials
*.local.conf
credentials.conf
state.json
/captures/
*.unredacted.jsonl
```

`scripts/check-boundaries.sh`: the file itself is the reference. It covers rules 1-6 of 3.1 (imports and fully qualified
uses, comments ignored), the `Console.print` rule of 20-cli §9.6 and the fixture patterns of 15.2.

Agent rules to carry in `CLAUDE.md` (research 02 §8.5 plus this document; `AGENTS.md` is a one-line pointer to it):

- Never commit real access codes, serials, IPs, certificate fingerprints or captured job names. Fixtures are redacted.
- `--demo` is offline, deterministic, and touches neither config nor history.
- Network and disk I/O never run on Glyphora's render thread. Every session, subscription and scope is owned and closed.
- Missing or stale telemetry is shown as missing or stale, never as zero.
- Request JSON is built only in `CommandEncoder`; commands reach the printer only through `CommandGuard`.
- No `javax.imageio`/`java.awt` outside `desktop/`; no picocli annotations; no `ConfigFactory.load()`.
- Report simulator validation separately from hardware validation.
- Conventional Commits, small and individually green, straight to `main` (the only branch).
- Nothing is sent to the real printer without the owner's explicit go-ahead for that session; develop against
  `--demo` and `bambu sim serve`.

### 17.4 `.github/workflows/checks.yml`

```yaml
name: Checks

on:
  pull_request:
  push:
    branches: [main]
  workflow_dispatch:
  workflow_call:

permissions:
  contents: read

concurrency:
  # one group per commit on main: a group keeps a single waiting run, so commits pushed close together went unchecked
  group: checks-${{ github.workflow }}-${{ github.event_name == 'pull_request' && github.ref || github.sha }}
  cancel-in-progress: ${{ github.event_name == 'pull_request' }}

env:
  COURSIER_REPOSITORIES: https://repo.maven.apache.org/maven2

defaults:
  run:
    shell: bash   # with pipefail

jobs:
  test:
    name: Format, lint, test, jar smoke
    runs-on: ubuntu-24.04
    timeout-minutes: 30
    steps:
      - name: Check out repository
        uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1  # v7.0.1
        with:
          persist-credentials: false

      # Mill fetches its own JDKs (.mill-jvm-version, and GraalVM for the native module); no setup-java step.
      - name: Cache Mill, Coursier and toolchains
        uses: actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9  # v6.1.0
        with:
          path: |
            ~/.cache/coursier
            ~/.cache/mill
            ~/.mill
          key: ${{ runner.os }}-${{ runner.arch }}-mill-${{ hashFiles('build.mill', 'mill', '.mill-version', '.mill-jvm-version', '.scalafmt.conf', '.scalafix.conf') }}
          restore-keys: |
            ${{ runner.os }}-${{ runner.arch }}-mill-

      - name: Check formatting
        run: ./mill --no-daemon mill.scalalib.scalafmt/checkFormatAll

      - name: Scalafix
        run: ./mill --no-daemon __.fix --check

      - name: Compile with warnings as errors
        run: ./mill --no-daemon __.compile

      - name: Run tests
        run: ./mill --no-daemon __.test

      - name: Module boundaries and fixture hygiene
        run: scripts/check-boundaries.sh

      - name: Docs consistency
        run: scripts/check-docs.sh

      - name: Snapshot drift
        run: scripts/check-snapshots.sh

      - name: Build jar
        run: ./mill --no-daemon desktop.writeAssembly

      - name: Smoke test jar
        run: |
          set -euo pipefail
          export PATH="${JAVA_HOME_25_X64}/bin:${PATH}"   # the default `java` of the runner image is older
          scripts/smoke-cli.sh --jar dist/bambu.jar --loopback
          python3 scripts/pty-contract.py --jar dist/bambu.jar
          python3 -m venv "${RUNNER_TEMP}/python"
          "${RUNNER_TEMP}/python/bin/pip" install --quiet -r scripts/requirements.txt
          "${RUNNER_TEMP}/python/bin/python" scripts/smoke-pty.py --jar dist/bambu.jar

      # The tarballs of a release, so that a change which breaks them shows here and not on the day of the release.
      - name: Package and install
        run: |
          # the launcher prefers JAVA_HOME, which names an older Java on the runner
          export JAVA_HOME="${JAVA_HOME_25_X64}" PATH="${JAVA_HOME_25_X64}/bin:${PATH}"
          scripts/package.sh --jvm
          scripts/test-install.sh dist/*_jvm.tar.gz

      - name: Upload jar
        uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9  # v7.0.2
        with:
          name: bambu-jar
          path: dist/bambu.jar
          if-no-files-found: error

  # The job id is the job name: ROADMAP M0-12 and M6-10 select it by that name.
  native-smoke:
    runs-on: ubuntu-24.04
    timeout-minutes: 40
    steps:
      - name: Check out repository
        uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1  # v7.0.1
        with:
          persist-credentials: false

      - name: Cache Mill, Coursier and toolchains
        uses: actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9  # v6.1.0
        with:
          path: |
            ~/.cache/coursier
            ~/.cache/mill
            ~/.mill
          key: ${{ runner.os }}-${{ runner.arch }}-mill-native-${{ hashFiles('build.mill', 'mill', '.mill-version', '.mill-jvm-version') }}
          restore-keys: |
            ${{ runner.os }}-${{ runner.arch }}-mill-native-
            ${{ runner.os }}-${{ runner.arch }}-mill-

      - name: Build native image
        id: native
        run: |
          ref="$(./mill --no-daemon show native.nativeImage | sed -n 's/^"\(.*\)"$/\1/p' | tail -n 1)"
          path="${ref##*:}"
          test -x "${path}"
          echo "path=${path}" >> "${GITHUB_OUTPUT}"

      # Every call inside these scripts runs under `timeout` and asserts the exit code.
      - name: Smoke test native binary
        env:
          BIN: ${{ steps.native.outputs.path }}
        run: |
          scripts/smoke-cli.sh --bin "${BIN}" --loopback
          python3 scripts/pty-contract.py --bin "${BIN}"
          python3 -m venv "${RUNNER_TEMP}/python"
          "${RUNNER_TEMP}/python/bin/pip" install --quiet -r scripts/requirements.txt
          "${RUNNER_TEMP}/python/bin/python" scripts/smoke-pty.py --bin "${BIN}"

      - name: Package and install
        run: |
          scripts/package.sh --target linux-amd64
          scripts/test-install.sh dist/*_linux-amd64.tar.gz

      # The loopback servers run from the jar, which needs Java 25.
      - name: Native MQTT round trip over TLS
        run: PATH="${JAVA_HOME_25_X64}/bin:${PATH}" scripts/spike-native.sh mqtt

      - name: Native FTPS with TLS session reuse
        run: PATH="${JAVA_HOME_25_X64}/bin:${PATH}" scripts/spike-native.sh ftps

  actionlint:
    name: Lint workflows
    runs-on: ubuntu-24.04
    timeout-minutes: 10
    steps:
      - name: Check out repository
        uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1  # v7.0.1
        with:
          persist-credentials: false
      - name: actionlint
        uses: raven-actions/actionlint@3d39aea434753780c3b3d4a1a31c854b4dbf49d7  # v2.2.0
```

`scripts/smoke-cli.sh` must cover at least (each under `timeout 60`, exit code asserted; command spellings follow `20-cli.md`):

```
$RUN --version                                  -> 0
$RUN --help                                     -> 0, contains "status"
$RUN --bogus-flag                               -> 2
$RUN status --demo=idle -o json                 -> 0, valid JSON with schemaVersion
$RUN pause --demo=benchy                        -> 0   (Safe tier: no --yes, no TTY needed)
$RUN stop --demo=benchy                         -> 7   (Typed tier, no --yes, no TTY)
$RUN stop --demo=benchy --yes --dry-run         -> 0, prints the stop payload
$RUN jog x+1 --demo=idle                        -> 6   (not homed)
$RUN completion bash | bash -n                  -> 0
$RUN sim serve --scenario idle --port-file p &  then, with the printed profile:
$RUN status ; $RUN light on ; $RUN files ls / ; $RUN camera snapshot -o f.jpg   -> 0 each (real loopback TLS)
```

### 17.5 `.github/workflows/release.yml`

```yaml
name: Release

# Only a pushed version tag starts it, and it is the only workflow that may write: the last job creates the release.
on:
  push:
    tags: ['v[0-9]+.[0-9]+.[0-9]+']

permissions: {}

concurrency:
  group: release-${{ github.ref }}
  cancel-in-progress: false

env:
  COURSIER_REPOSITORIES: https://repo.maven.apache.org/maven2

defaults:
  run:
    shell: bash

jobs:
  version:
    name: Tag equals the source version
    runs-on: ubuntu-24.04
    timeout-minutes: 5
    permissions:
      contents: read
    steps:
      - name: Check out the tagged commit
        uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1  # v7.0.1
        with:
          persist-credentials: false

      - name: Compare
        env:
          TAG: ${{ github.ref_name }}
        run: |
          source_version="$(sed -n 's/^ *val project *= *"\(.*\)"$/\1/p' build.mill)"
          if [[ "v${source_version}" != "${TAG}" ]]; then
            echo "::error::the tag is ${TAG}, but Versions.project in build.mill is ${source_version}"
            exit 1
          fi

  checks:
    needs: version
    uses: ./.github/workflows/checks.yml
    permissions:
      contents: read

  build:
    name: Build ${{ matrix.target }}
    needs: checks
    runs-on: ${{ matrix.runner }}
    timeout-minutes: 60
    # Nothing has run on arm64 before the first release. If it fails there, the release comes without it.
    continue-on-error: ${{ matrix.target == 'linux-arm64' }}
    permissions:
      contents: read
    strategy:
      fail-fast: false
      matrix:
        include:
          - { target: linux-amd64, runner: ubuntu-24.04 }
          - { target: linux-arm64, runner: ubuntu-24.04-arm }
    steps:
      - name: Check out the tagged commit
        uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1  # v7.0.1
        with:
          persist-credentials: false

      # No cache: what is released is built from the sources and from what the build tool downloads, nothing else.
      # The script tries out the binary and refuses one that needs a newer glibc than 2.34.
      - name: Build, try out and pack the native binary
        env:
          TARGET: ${{ matrix.target }}
          BAMBU_BUILD_DATE: ${{ github.event.head_commit.timestamp }}
        run: |
          scripts/package.sh --target "${TARGET}"
          scripts/test-install.sh "dist/bambu-a1-mini-ctl_${GITHUB_REF_NAME#v}_${TARGET}.tar.gz"

      - name: Try out the packed binary in a terminal
        env:
          TARGET: ${{ matrix.target }}
        run: |
          name="bambu-a1-mini-ctl_${GITHUB_REF_NAME#v}_${TARGET}"
          tar -xzf "dist/${name}.tar.gz" -C "${RUNNER_TEMP}"
          python3 scripts/pty-contract.py --bin "${RUNNER_TEMP}/${name}/bambu"
          python3 -m venv "${RUNNER_TEMP}/python"
          "${RUNNER_TEMP}/python/bin/pip" install --quiet -r scripts/requirements.txt
          "${RUNNER_TEMP}/python/bin/python" scripts/smoke-pty.py --bin "${RUNNER_TEMP}/${name}/bambu"

      - name: Build, try out and pack the jar
        if: matrix.target == 'linux-amd64'
        env:
          BAMBU_BUILD_DATE: ${{ github.event.head_commit.timestamp }}
        run: |
          export JAVA_HOME="${JAVA_HOME_25_X64}" PATH="${JAVA_HOME_25_X64}/bin:${PATH}"
          scripts/package.sh --jvm
          scripts/test-install.sh "dist/bambu-a1-mini-ctl_${GITHUB_REF_NAME#v}_jvm.tar.gz"
          cp scripts/install.sh dist/
          (cd dist && sha256sum install.sh >install.sh.sha256)

      - name: Upload
        uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9  # v7.0.2
        with:
          name: dist-${{ matrix.target }}
          path: |
            dist/*.tar.gz
            dist/*.sha256
            dist/install.sh
          if-no-files-found: error

  publish:
    name: Publish the GitHub release
    needs: build
    runs-on: ubuntu-24.04
    timeout-minutes: 10
    permissions:
      contents: write
    steps:
      - name: Download what was built
        uses: actions/download-artifact@9000827ccba6bdab643e8b6fd33ac0654aef8333  # v8.0.2
        with:
          pattern: dist-*
          path: dist
          merge-multiple: true

      - name: Create the release
        env:
          GH_TOKEN: ${{ github.token }}
          GH_REPO: ${{ github.repository }}
          TAG: ${{ github.ref_name }}
        run: |
          cd dist
          name="bambu-a1-mini-ctl_${TAG#v}"
          test -f "${name}_linux-amd64.tar.gz"
          test -f "${name}_jvm.tar.gz"
          if [[ ! -f "${name}_linux-arm64.tar.gz" ]]; then
            echo "::warning::the arm64 build has failed, so ${TAG} has no binary for linux-arm64"
          fi
          cat ./*.sha256 >checksums.txt
          sha256sum --check --strict checksums.txt
          gh release create "${TAG}" ./*.tar.gz install.sh checksums.txt --verify-tag --generate-notes --title "${TAG}"
```

`checks.yml` declares `workflow_call` so this workflow can reuse it. The first run of it is the first release: until then
only its shell steps have been tried, those of amd64 and of the jar in `checks.yml`. The pinned action SHAs are the ones
the owner's newest repo uses today (research 02 §2.7, §4.4); they are updated by hand.

---

## 18. Build order

The task-level plan (ids, files, acceptance commands, dependencies, what can run in parallel, hardware gates) is
`docs/ROADMAP.md`; it replaces the step tables that used to live here, in 20-cli §12 and in 30-tui §8. The map from
this document's sections to milestones:

| Milestone | Sections of this document it implements |
|---|---|
| M0 Bootstrap and spikes | 17 (build, lint, CI), 3 (empty modules), 0 (native session spike, TUI tick spike) |
| M1 Contracts and report pipeline | 5 (as is), 6, golden fixtures of 15.2 |
| M2 Fake printer | 13 stage A (`SimPrinter`, scenarios, `SimConnector`, replay) |
| M3 Session, guard, first CLI slice | 7, 8, 9, 11, 12; `status`, `pause`, `resume`, `stop`, `light` on `--demo` |
| M4 TUI slice | 3.1 seams, 11 (`RenderBridge`); 30-tui dashboard on `--demo` |
| M5 Configuration and profiles | 14 |
| M6 Real printer, read-only | 10.1, 10.4, `PahoMqtt`, 13 stage B (`SimBroker`), `doctor`, `mqtt dump`; **hardware gate G1** |
| M7 Control | 7.4 catalog commands of the v0.1 scope on hardware; **gate G2** |
| M8 Files and print | 10.2, 10.5, `SimFtps`; **gate G3** |
| M9 TUI v0.1 screens | 30-tui Job, Temps, Files, Log |
| M10 Release v0.1.0 | 16, 17.5 |
| M11+ | 10.3 camera (gate G4), motion (gate G5), filament (gate G6), 10.6-10.8, the rest of 20-cli and 30-tui |

Every task is one small commit that leaves `./mill __.test` green and is pushed straight to `main`. Nothing before
gate G1 needs a printer.

---

## 19. Open questions and the first hardware session

Everything below is UNVERIFIED in the research; each has a safe behaviour already designed in.
`docs/OPEN-QUESTIONS.md` is the working list: it carries these items with the exact read-only check for each (ids
H1..H14), the owner decisions (D1..D17) with defaults, and the gated write checks. This table stays as the
architecture's view of the same facts.

| # | Question | Designed fallback | How the first session answers it |
|---|---|---|---|
| 1 | Does JDK 25 PKIX accept the BBL CA, and which chain does the A1 mini present? | TOFU prompt + SPKI pin (10.1) | `doctor --verbose`; record chain in `docs/hardware-log.md` |
| 2 | Does the A1 mini enforce FTPS session reuse? EMS? TLS 1.3? | always resume, TLS 1.2 only | `BAMBU_LIVE_FTPS_NO_REUSE=1` |
| 3 | Does it send `msg: 0/1`, and `device.*` blocks? | `FullFrame.is` heuristics; parser reads both forms | `mqtt dump --record FILE` |
| 4 | Are `fun` bit 29 / `flag3 & 0x10` right on firmware 01.09? Does every A1 mini configuration have the Developer Mode toggle? | full frame without flags → `Open`; `84033543` reply flips to monitor-only (7.6) | dump with Developer Mode on and off |
| 5 | Broker client limit; behaviour on malformed JSON | one connection per process; typed encoder only | note in the log; do not probe malformed input deliberately |
| 6 | AMS tray array semantics in deltas | merge by `id` (research 03) with fixture tests | dump during a filament change |
| 7 | `project_file.url` form, `bed_leveling` spelling, `ams_mapping` layout, `md5` | defaults + `quirks` overrides (7.4) | one small supervised print |
| 8 | `M104`/`M140` vs `set_nozzle_temp`/`set_bed_temp` | try dedicated, observe, fall back | supervised, low target (e.g. 40 °C bed) |
| 9 | External spool load/unload target (254 vs 255) | command behind `--experimental` | supervised |
| 10 | Do `camera.*`/`xcam.*`/`system.set_accessories` need Developer Mode? | assumed yes | toggle and observe replies |
| 11 | SD tree, timelapse container, `/data/Metadata` | every directory optional | `files tree --depth 2` |
| 12 | Camera resolution, frame interval, viewer limit, JFIF baseline or progressive | sizes read from the frame; one stream per process | `camera snapshot`, then `file` on the output |
| 13 | SSDP ports and interval on the A1 mini | listen on 2021 and 1990, 8 s window | `discover --timeout 30s -v` |
| 14 | Commons Net and a full Paho TLS session inside the native image, against the real printer (loopback passed in M0, section 0) | the jar is the fallback distribution; `MiniMqtt` (ADR-06) | run the native binary for all of the above |
| 17 | Does the broker require a particular TLS SNI? | default sends the host; `quirks.sni = "serial"` fallback (10.1) | `doctor --verbose` prints the SNI sent and the handshake result |
| 18 | Do FTPS writes and the camera work with Developer Mode off? | errors re-mapped to the Developer Mode hint (7.6) | `doctor --ftp --camera` with Developer Mode off; `--write-test` only when the owner agrees |
| 19 | `home_flag` bits 0-2 after power-on, after `G28`, after `M84` | unhomed unless the bit is set; cleared locally after `MotorsOff` (8.1) | `status --field homeFlags` at each point |
| 15 | `pixelImage` at 1 fps: flicker, CPU, tmux | half-block baseline, `ui.camera.renderer = "off"` | visual check in the owner's terminal |
| 16 | `linux-arm64` native build | amd64 + jar ship regardless | first release workflow run |

Decisions that need the owner: `docs/OPEN-QUESTIONS.md` D1..D17, each with a recommended default so that no
milestone before gate G1 is blocked.

## 20. Sources

- Research: `docs/research/01-glyphora.md`, `02-reference-projects.md`, `03-protocol-mqtt.md`,
  `04-protocol-files-camera-discovery.md`, `05-jvm-stack-picocli-prior-art.md` (section references inline).
- Reference clones under `$SCRATCH/refs/`: `glyphora` (tag `v0.20.0` for the
  `Console` API: `dsl/src/main/scala/io/worxbend/tui/dsl/Console.scala`), `nerd-fonts-installer-scala`
  (`build.mill`, `.github/workflows/checks.yml`), `airgradient-tui-scala`, `dotbot-scala`
  (`app/src/io/worxbend/dotbot/cli/Cli.scala`), `OpenBambuAPI` (`examples/ca_cert.pem`), `ha-bambulab`.
- GraalVM reachability metadata: https://github.com/oracle/graalvm-reachability-metadata
  (`metadata/org.eclipse.paho/org.eclipse.paho.client.mqttv3/1.2.5/`, commit `fb64d20e`, CC0).
- Verification build: `$SCRATCH/archcheck` (ephemeral; every file needed to
  reproduce it is quoted in sections 5, 16 and 17).

---

## Review resolutions

Applied after the adversarial review of 2026-12-25 (28 findings: 3 blockers, 18 major, 7 minor). Numbers are the
position of the finding in the review JSON.

| # | Finding | Resolution in this document |
|---|---|---|
| 1 | Motion / raw G-code during a job specified three ways | Section 8 is the single rule. `--force` lifts only `WrongPrinterModel`, `WrongNozzle`, `WrongFilament` and freshness (8.1 flag table). No motion in `PREPARE`/`SLICING`/`RUNNING`/`PAUSE`, no override (8.3). Paused-state filament operations behind `allowWhilePrinting` = `--while-paused` |
| 2 | Three different core APIs | Section 5 + the seam file in 3.1 are the only contract; old names listed as non-existent in 3.1 and in `00-contracts.md`. `ConfirmRequest.style: ConfirmStyle` (YesNo, TypedWord, Checklist) added and compiled; no double-press style |
| 3 | Command tree differs per document | 20-cli's tree adopted: `profile …`, top-level `pause`/`resume`/`stop`, `print <FILE>`, `mqtt dump --record`. `status --refresh` and `--require-ack` removed. Catalog 7.4 carries the CLI path per command; `commands.tsv` generated from it. `sim serve` kept and added to 20-cli §8.10.3; the tool-log command is 20-cli's `logs tool` (was `debug logs` here) |
| 4 | `ControlAuth.Unknown` can block forever | 7.6 rewritten; `Capabilities.controlAuthOnFullFrame` compiled in 5.2; scenario `legacy-firmware`, quirk `noAuthFlags` |
| 5 | Pause needs a confirmation | `Pause` is `Safe` (7.4, 8.3); named guard test in 15.1 |
| 8 | No "axis homed" precondition | `GuardViolation.NotHomed` compiled; 8.1 step 6; `MotorsOff` invalidates the cached bits; sim `idle` starts unhomed |
| 9 | Held jog keys queue motion | `core.session.JogGate` (8.2): one jog in flight, travel budget per second, for every caller |
| 10 | Exit codes conflict | `ErrorKind` gains `TlsTrust` 11, `Partial` 12, `Deadline` 124 (compiled); table in section 9; unconfirmed non-`Safe` command = exit 4 (7.4); wrong back-reference fixed |
| 11 | Config layout and keys three ways | Section 14 rewritten as the single source: `profiles.d/`, `profiles.<name>`, `default-profile`, `currentProfile`, `tls.mode`, one `ui { }` block, `presets`, `hooks`, one `-o` enum, one XDG directory name, TUI preferences in `state.json` |
| 12 | Secret handling contradictory | 14.4: one resolver and order; keyring failure is an error, never a silent file read; `credentials.conf` only after an explicit choice; redaction test |
| 13 | SNI plan does not survive Paho | Verified with `javap`; 10.1 rewritten: trust independent of SNI, default sends the host, `SniOverrideSocket` fallback behind `quirks.sni`, IPv6 rejected, loopback test records the SNI |
| 14 | "VERIFIED" native rows cover construction only | Section 0 table reworded and split; native session spike is ROADMAP M0-08/M0-09; `MiniMqtt` trigger stated in ADR-06 |
| 17 | Tiers and limits differ | `Tier` = `Safe, Caution, Confirm, Typed` (compiled); one catalog; extrude default 10 mm / hard 50 mm; typed token is the word `stop`; `Limits.merge` with a property test; TPU preset 230/35 in `presets` |
| 18 | Developer Mode / first-run holes | First run is `bambu setup` (20-cli); `doctor` capability matrix (14.6); FTP 530/550 and camera EOF re-mapped to the Developer Mode hint (7.6) |
| 19 | Scope too large | Scope frozen in `docs/ROADMAP.md` (v0.1 box). **Partly rejected:** modules are not folded (ADR-03 review note) |
| 21 | Demo/simulator definitions disagree | 13: `sim` module, one scenario list, `--demo[=SCENARIO]` (parse verified), sim camera frames carry `RawImage` pixels (compiled in 5.8) |
| 22 | Native binary has no camera preview | ADR-13 "stated plainly"; `doctor` capability row; OPEN-QUESTIONS D4 |
| 26 | `Console.print` bypasses picocli writers | Rule recorded in the `cli` test row of 15.1; detail in 20-cli §9 |
| 27 | Snapshot cache, hooks, timeouts have no home | 10.7, 10.8 (backlog); 14.5 timeouts and deadlines |
| 28 | Glyphora 0.20.0 pin | ADR-04 follow-up; OPEN-QUESTIONS D1 |
| 20 | Blocking work on Glyphora's `Async` pool | ADR-08: `core.session.Io` virtual-thread executor; `TuiDeps.io`; section 7 entry point `SessionLoop.start` returns at once |

Findings 6, 7, 15, 16, 23, 24, 25 concern `20-cli.md` / `30-tui.md` only and are resolved there.

Rejected or changed, with the reason:

- **19, module folding** (fold `config` into `core`, `uikit` into `tui`, defer `sim`/`desktop`/`native`): not applied.
  The ten-module build was compiled and its boundaries are what keep HOCON out of `core` and let `cli` render with
  Glyphora without depending on `tui`; folding would trade a verified build for a refactor later. The substance of the
  finding (too much before first hardware contact) is applied as the frozen v0.1 scope in `docs/ROADMAP.md`.
- **11, `ui.temp-presets`**: the presets are the top-level `presets { }` block instead, because the CLI
  (`temp preheat`) and the TUI share them.
- **28, `docs/design/glyphora-gaps.md`**: not created. The gap list already exists twice (research 01 and 30-tui §7);
  a third copy would recreate the drift this review found. 30-tui §7 is the upstream wishlist; the version question is
  OPEN-QUESTIONS D1.

