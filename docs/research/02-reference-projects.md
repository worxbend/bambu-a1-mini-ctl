# 02 — Reference projects: house conventions for `bambu-a1-mini-ctl`

> **History**, from before the code: what other projects did, and what this one took from them. The tool is called
> `bambu` today.

Research date: 2026-12-25. Every claim below was read from a local clone unless tagged **UNVERIFIED**.
Nothing was sent to any printer or to the LAN. Clones live outside the repo at
`$REFS = $SCRATCH/refs/` (ephemeral; re-clone with `gh repo clone worxbend/<name>`).

| Repo | HEAD studied | Language / build | Relevance |
| --- | --- | --- | --- |
| `worxbend/airgradient-tui-scala` | `6685e50` (2026-10-22) | Scala 3.9.0, Mill 1.1.9 | **Primary template**: LAN device dashboard on *published* Glyphora, JVM jar + native image |
| `worxbend/dotbot-scala` | `35cfc2c` (2026-10-11) | Scala 3.8.4, Mill 1.1.6 | **Only repo using picocli** from Scala, native image without reflect config |
| `worxbend/nerd-fonts-installer-scala` | `ad74196` (2026-12-13) | Scala 3.10.0, Mill 1.3.0 | **Newest / strictest** build, CI, release, lint, docs conventions |
| `worxbend/glyphora` | `eaf677bc` (2026-12-12) | Scala 3.9.0, Mill 1.1.9 | The TUI library itself (build conventions only; API is another doc's job) |
| `worxbend/obsctl` | `745b228` (2026-12-07) | Crystal 1.21 | Skimmed: "ctl" product shape (CLI + TUI + daemon), config path |
| `worxbend/a1-mini-ext-camera` | `b507628` (2026-12-20) | Go 1.26 + SolidJS | Skimmed: **how the owner already talks to the A1 mini** |

---

## 1. Cross-repo summary (what is actually consistent)

| Topic | airgradient-tui-scala | dotbot-scala | nerd-fonts-installer-scala | Consensus |
| --- | --- | --- | --- | --- |
| Build tool | Mill 1.1.9 (`.mill-version`) | Mill 1.1.6 (`//\| mill-version` header) | Mill 1.3.0 (both header and `.mill-version`) | **Mill 1.x via committed `./mill` wrapper, single root `build.mill`**. No sbt, no scala-cli, no Gradle anywhere |
| Scala | 3.9.0 | 3.8.4 | 3.10.0 | Scala 3, latest minor at time of writing |
| JDK | Temurin 25 (`.mill-jvm-version` = `temurin:25`), CI matrix 25 + 26 | Java 21 (`-release:21`) | GraalVM CE for JDK 25, fetched by Mill | **JDK 25** (dotbot's 21 is the outlier, older) |
| Source layout | `SbtModule` (`app/src/main/scala`, `app/src/test/scala`) | `ScalaModule` (`app/src`, `app/test/src`) | `ScalaModule` (`core/src`, `core/test/src`) | 2 of 3 use Mill-native layout; Glyphora itself uses `SbtModule` |
| Modules | `app`, `native` | `core`, `infra`, `app` | `core`, `config`, `cli`, `app` | Multi-module ports-and-adapters in the two CLI repos |
| Root package | `com.worxbend.airgradient` | `io.worxbend.dotbot` | `io.worxbend.nerdfonts` | **`io.worxbend.<name>`** (Glyphora's own packages are `io.worxbend.tui.*`; its Maven group is `com.worxbend`) |
| CLI parser | hand-rolled `Options.parse` pattern match | **picocli 4.7.7, programmatic `CommandSpec` API** | hand-rolled `ArgumentParser` ("deliberately not a framework: no reflection") | picocli only in dotbot; always reflection-free |
| JSON | `com.lihaoyi::ujson:4.4.3` | ujson 4.4.3 + jsoniter-scala 2.35.3 | zio-json 1.1.0 | ujson for non-ZIO code |
| Effect system | none (plain Scala + `java.net.http` + Glyphora `TaskScope`/`Signal`) | none (Ox 1.0.5 for structured concurrency) | ZIO 2.1.26 | **No ZIO in the Glyphora app.** Direct style |
| Test framework | ScalaTest 3.2.20 + `tui-test` `Pilot` | MUnit 1.1.1 + munit-scalacheck 1.1.0 | zio-test | ScalaTest for the Glyphora app (matches Glyphora itself) |
| scalafmt | 3.11.5, maxColumn 120, `align.preset = more` | 3.9.0, 120, `most` + rewrite rules | 3.11.5, 110, `most` + scala3 rewrite rules | scalafmt 3.11.5, `runner.dialect = scala3` |
| scalafix | none | `mill-scalafix 0.6.0` (core only) | `mill-scalafix 0.6.2` on every module incl. tests | `com.goyeau::mill-scalafix::0.6.2`, `OrganizeImports` + `DisableSyntax` |
| scalac flags | `-deprecation -feature -unchecked -Wunused:all -Werror -release:25` | adds `-Wsafe-init -Wvalue-discard -Wnonunit-statement -source:future` | same strict set as dotbot | `-Werror` always |
| Native image | Mill `NativeImageModule`, `graalvm-community:25.0.2` | CI `graalvm/setup-graalvm@v1` + raw `native-image -jar` | Mill `NativeImageModule` + custom `JvmWorkerModule` pinned to a GraalVM release URL | Mill `NativeImageModule`, `--no-fallback`, `-march=compatibility`, `--enable-native-access=ALL-UNNAMED` |
| CI | `ci.yml` (reusable), `release.yml`, `pages.yml` | single `ci-native.yml` | `checks.yml`, `release.yml`, dependabot | GitHub Actions, SHA-pinned actions, `permissions: contents: read` |
| Release trigger | tag `v*` | tag `v*` | tag `v*` + moving `latest` prerelease on every `main` push | tag `vX.Y.Z`, tag must equal source version |
| License | MIT | (none in tree) | MIT | MIT |
| Agent docs | `AGENTS.md` | `CONTRIBUTING.md`, `ARCHITECTURE.md` | `AGENTS.md`, `CLAUDE.md`, `docs/SPEC.md`, `docs/ARCHITECTURE.md` | `AGENTS.md` + `docs/architecture` |

---

## 2. airgradient-tui-scala (primary template)

A single-module Glyphora application that polls a LAN device over HTTP, with `--once`/`--json` one-shot modes,
an offline `--demo`, a JVM assembly and a Linux amd64 native image.

### 2.1 Build files (quoted in full)

`$REFS/airgradient-tui-scala/build.mill`:

```scala
package build

import mill.*
import mill.javalib.{DepSyntax, TestModule}
import mill.scalalib.SbtModule
import mill.scalalib.scalafmt.ScalafmtModule
import mill.scalalib.NativeImageModule

object app extends SbtModule with ScalafmtModule {
  def scalaVersion = "3.9.0"
  def scalacOptions = Seq("-deprecation", "-feature", "-unchecked", "-Wunused:all", "-Werror", "-release:25")
  def repositories = Seq("https://repo.maven.apache.org/maven2")
  def mvnDeps = Seq(mvn"com.worxbend::tui-dsl:0.20.0", mvn"com.lihaoyi::ujson:4.4.3")
  def mainClass = Some("com.worxbend.airgradient.Main")

  object test extends SbtTests with TestModule.ScalaTest with ScalafmtModule {
    def mvnDeps = Seq(mvn"com.worxbend::tui-test:0.20.0", mvn"org.scalatest::scalatest:3.2.20")
    def forkArgs = Seq("--add-modules=jdk.httpserver")
    def testForkGrouping = discoveredTestClasses().map(Seq(_))
  }
}

// Keep the native compiler pin separate so the JVM matrix really tests JDK 25 and 26.
object native extends SbtModule with NativeImageModule {
  def scalaVersion = app.scalaVersion()
  def repositories = app.repositories()
  def moduleDeps = Seq(app)
  def mainClass = app.mainClass()
  def jvmVersion = "graalvm-community:25.0.2"
  def nativeImageOptions = Seq("--no-fallback", "-march=compatibility", "--enable-native-access=ALL-UNNAMED")
}
```

Sidecar files: `.mill-version` = `1.1.9`; `.mill-jvm-version` = `temurin:25`; `./mill` wrapper committed.

`.scalafmt.conf` (entire file):

```hocon
version = 3.11.5
runner.dialect = scala3
maxColumn = 120
align.preset = more
```

`.gitignore`: `out/ .bsp/ .idea/ .metals/ .bloop/ dist/ *.log .env __pycache__/`.

### 2.2 How Glyphora is consumed

- One runtime dependency: `mvn"com.worxbend::tui-dsl:0.20.0"`. It transitively brings six jars:
  `tui-core_3`, `tui-terminal_3`, `tui-widgets_3`, `tui-runtime_3`, `tui-macros_3`, `tui-dsl_3`
  (asserted by `scripts/verify-dependencies.py`, which also asserts they resolve from
  `repo.maven.apache.org`, never a sibling checkout or local Maven).
- Test-only: `mvn"com.worxbend::tui-test:0.20.0"`. `AGENTS.md`: "Keep `tui-test` test-only."
- `def repositories = Seq("https://repo.maven.apache.org/maven2")` and CI env
  `COURSIER_REPOSITORIES: https://repo.maven.apache.org/maven2` pin resolution to Central only.
- Imports used: `io.worxbend.tui.dsl.*`, `io.worxbend.tui.widgets.{BigText, CanvasResolution, ChartOptions, DropdownState, Heatmap, TextInputState}`
  (`Dashboard.scala:3-4`); tests use `io.worxbend.tui.core.Size`, `io.worxbend.tui.terminal.HeadlessBackend`,
  `io.worxbend.tui.testsupport.Pilot`.
- Terminal backend is JLine 4 (`org.jline:jline-terminal:4.4.5` + `jline-terminal-jni:4.4.5`, from
  `$REFS/glyphora/terminal/package.mill:44-45`). That is why every launch uses
  `--enable-native-access=ALL-UNNAMED` (JEP 472 warnings otherwise).
- **Version status, checked against Maven Central on 2026-12-25:** `com.worxbend:tui-dsl_3` lists
  `0.18.3, 0.19.0, 0.20.0`; latest = **0.20.0**. The Glyphora repo has tags `v0.21.0`, `v0.21.1` and its README
  advertises `0.21.1`, but `tui-dsl_3/0.21.0` and `/0.21.1` return **HTTP 404** on Central. Use 0.20.0 until the
  owner publishes 0.21.x (open question).
- Glyphora's rule (`$REFS/glyphora/CLAUDE.md:50`): "No runtime reflection ... this is what keeps native-image
  builds reflect-config-free." The airgradient repo has **no** `META-INF/native-image` directory at all.

### 2.3 Source structure (9 files, 3303 lines, flat package)

`app/src/main/scala/com/worxbend/airgradient/`:

| File | Owns |
| --- | --- |
| `Main.scala` (257) | `Options` case class + recursive `Options.parse(args: List[String]): Either[String, Options]`, `Main.Version`, `Main.Help` text block, `Main.run(args, out, err): Int`, exit codes |
| `Dashboard.scala` (1273) | `final class Dashboard(...) extends TuiApp`, all `Signal` state, `TaskScope` pollers created in `onStart()` |
| `DeviceClient.scala` (121) | `java.net.http.HttpClient`, 5 s whole-response deadline, 1 MiB body cap, no redirects |
| `Model.scala`, `Telemetry.scala`, `Comfort.scala`, `Outdoor.scala` | pure domain, parsing, derived metrics |
| `Palettes.scala` (236) | 15 named semantic palettes; drives CLI validation, settings, theme picker, snapshot previews |
| `Persistence.scala` (202) | `LocalPaths`, `ConfigStore`, `AtomicFile`, history JSONL store |

Patterns worth copying:

- **Testable entry point**: `def main(args) = System.exit(run(args.toList, System.out, System.err))`;
  everything else takes `PrintStream`s and returns an `Int` (`Main.scala:151-153`).
- **Exit codes**: `0` ok, `1` runtime/device failure, `2` usage or config error.
- **Seams as traits** (`SensorClient`, `OutdoorClient`, `HistoryStore`) with `Demo*` implementations; demo mode
  "performs no network requests, config reads, or history writes".
- **Session overrides**: CLI flags override loaded settings for the session and are persisted only on explicit save.
- **Concurrency contract** (`docs/architecture.md`): one request in flight per polling session; changing settings
  retires the old `TaskScope`, cancels its request, bumps a generation number so stale results cannot land;
  disk and network IO never run on Glyphora's render thread; every scope is owned and closed.
- **Honest staleness**: failed refresh keeps last-known values on screen marked `STALE` with age; missing
  values are never rendered as zero.

### 2.4 Config and data locations (XDG)

`Persistence.scala:11-15`:

```scala
object LocalPaths:
  private def root(env: String, fallback: String): Path =
    sys.env.get(env).filter(_.nonEmpty).map(Path.of(_)).getOrElse(Path.of(System.getProperty("user.home"), fallback))
  def config: Path  = root("XDG_CONFIG_HOME", ".config").resolve("airgradient-desktop/config.json")
  def history: Path = root("XDG_DATA_HOME", ".local/share").resolve("airgradient-tui-scala/history.jsonl")
```

- Config: JSON via ujson, `$XDG_CONFIG_HOME/<app>/config.json`, overridable with `--config PATH`.
- Data: `$XDG_DATA_HOME/<app>/history.jsonl`, overridable with `--history PATH`, disable with `--no-history`
  or env `AIRGRADIENT_TUI_NO_HISTORY=1`.
- Writes are atomic (`AtomicFile.replace`: temp file in the same directory, then `ATOMIC_MOVE` + `REPLACE_EXISTING`).
- Config saves merge only owned keys and use a SHA-256 content fingerprint to detect concurrent edits
  (`ConfigStore.save`, `Persistence.scala:70-101`).

### 2.5 Logging

None. No logging library on the classpath. User-facing errors go to `err: PrintStream`; in the TUI, problems
are `Signal[Option[String]]` shown in the UI. (`*.log` is git-ignored but no log file is written.)

### 2.6 Testing

- ScalaTest `AnyFunSuite`, file suffix `*Spec.scala`, JSON fixtures under `app/src/test/resources/fixtures/`.
- `def testForkGrouping = discoveredTestClasses().map(Seq(_))` — **one forked JVM per test class**. Reason
  (Glyphora `build.mill` comment): `RenderThread`'s registry and the `AnimationClock` are process-global, so
  sharing a JVM between UI suites makes tests flaky.
- Headless UI tests (`DashboardSpec.scala:10-34`):

```scala
val backend = HeadlessBackend(size)                    // Size(120, 30)
Pilot.using(backend) { app.runWith(backend) } { pilot =>
  pilot.waitUntil("first successful frame")(pilot.screenText.contains("US AQI"))
  pilot.press("q")
  assert(pilot.awaitTermination())
}
```

- `SnapshotMain` (in **test** sources) renders every screen and theme to `docs/assets/*.svg` + `.txt` with
  deterministic demo data. `scripts/capture-snapshots.py` refreshes them; `scripts/check-snapshots.py`
  regenerates into a temp dir and fails CI on any byte difference. README screenshots are therefore real
  renderer output, never mock-ups.
- Packaged-artifact smokes in Python: `scripts/smoke-http.py` (local mock HTTP server),
  `scripts/smoke-pty.py` (real pseudo-terminal, uses `pyte==0.8.2` from `scripts/requirements.txt`).
- Real HTTP error paths are tested with the JDK's `jdk.httpserver` (`forkArgs = Seq("--add-modules=jdk.httpserver")`).

### 2.7 CI (`.github/workflows/ci.yml`, 100 lines)

- Triggers: `push` to `main`, `pull_request`, `workflow_call` (so `release.yml` reuses it).
- `permissions: contents: read`; `concurrency` cancels superseded PR runs only.
- Job `jvm`, matrix `java: ['25', '26']`, `ubuntu-latest`. For 26 it rewrites `.mill-jvm-version` to `zulu:26`.
  Steps, in order:
  1. `./mill mill.scalalib.scalafmt.ScalafmtModule/checkFormatAll __.sources`
  2. `./mill app.test`
  3. `python3 scripts/verify-dependencies.py`
  4. `python3 scripts/check-snapshots.py`
  5. `python3 scripts/package.py`, then run the jar with `--demo --json`, then HTTP and PTY smokes
  6. upload `dist/airgradient-tui.jar` + `dist/SHA256SUMS`
- Job `native` (needs `jvm`): `python3 scripts/package.py --native`, then the same smokes against the binary.
- Cache: `~/.cache/mill`, `~/.cache/coursier`, key `mill-<os>-<java>-<hash(build.mill, .mill-version)>`.
- All actions pinned by commit SHA with a version comment (`actions/checkout@3d3c42e... # v7`,
  `setup-java@b843ebf... # v6`, `cache@55cc834... # v6`, `upload-artifact@cf430e0... # v7`,
  `download-artifact@9000827... # v8`), `persist-credentials: false` on every checkout.

### 2.8 Packaging and release

- `scripts/package.py`: `./mill show app.assembly` → `dist/airgradient-tui.jar`; with `--native`,
  `./mill show native.nativeImage` → `dist/airgradient-tui`, then
  `dist/airgradient-tui-scala-<version>-linux-amd64.tar.gz` containing binary + `LICENSE` + `README.md`;
  writes `dist/SHA256SUMS`. Version is scraped from `val Version = "..."` in `Main.scala`.
- `release.yml`: on tag `v*` → `validate` job calls `ci.yml` → `publish` asserts tag matches
  `^v\d+\.\d+\.\d+$` and equals `"v" + Main.Version`, verifies checksums, then
  `gh release create "$RELEASE_TAG" release/* --verify-tag --title ... --notes-file release-notes.md --generate-notes`.
- Native target: **Linux amd64 only**. `AGENTS.md`: "Use a new version tag for releases; do not move an existing tag."
- `pages.yml` builds a static microsite from `site/` + `docs/assets/` via `scripts/build-site.py`.

### 2.9 README style

Centered `<div align="center">` hero: SVG mark, H1, tagline H3, one-line pitch, shields.io badges
(CI, Scala version, Glyphora version, platform, license), an emoji link bar, then a **real renderer SVG
screenshot** with a `<sub>` caption stating it is synthetic demo data. Then: Quick start (download + checksum
verify, run from source), feature table with emoji column, `<details>` for the long list, key-binding table,
build/contribute. Tone: friendly, explicit about what was and was not validated on real hardware.

`AGENTS.md` (18 lines) is the agent contract; the rules that transfer directly:
"Never add real device addresses, serial numbers, credentials, or captured home readings to fixtures or
screenshots", "Demo mode must remain offline", "Keep network and disk IO off Glyphora's render thread",
"Report synthetic/mock validation separately from hardware validation".

---

## 3. dotbot-scala (the picocli precedent)

### 3.1 Build (`$REFS/dotbot-scala/build.mill`, key parts)

```scala
//| mill-version: 1.1.6
//| mvnDeps: ["com.goyeau::mill-scalafix::0.6.0"]
package build

import com.goyeau.mill.scalafix.ScalafixModule
import mill.*
import scalalib.*
import mill.scalalib.scalafmt.ScalafmtModule

object Versions:
  val scala = "3.8.4"
  val dotbotScala = "0.2.3"
  val osLib = "0.11.8"
  val ujson = "4.4.3"
  val fansi = "0.5.1"
  val ox = "1.0.5"
  val picocli = "4.7.7"
  val scalaYaml = "0.3.2"
  val lightbendConfig = "1.4.9"
  val tomlj = "1.1.1"
  val jsoniter = "2.35.3"
  val munit = "1.1.1"
  val munitScalacheck = "1.1.0"

trait DotbotScalaModule extends ScalaModule with ScalafmtModule:
  def scalaVersion = Versions.scala
  def scalacOptions = Seq("-release:21", "-Werror", "-deprecation", "-feature", "-unchecked",
    "-Wsafe-init", "-Wunused:all", "-Wvalue-discard", "-Wnonunit-statement", "-source:future")
  def javacOptions = Seq("--release", "21")

object core extends DotbotScalaModule with ScalafixModule          // pure domain, zero deps
object infra extends DotbotScalaModule:                            // adapters
  override def moduleDeps = Seq(core)
  def mvnDeps = Seq(os-lib, fansi, ox core, scala-yaml, typesafe config, jsoniter-scala-core, tomlj)
object app extends DotbotScalaModule:                              // picocli + wiring
  override def moduleDeps = Seq(core, infra)
  def mainClass = Some("io.worxbend.dotbot.Main")
  def mvnDeps = Seq(mvn"com.lihaoyi::ujson:${Versions.ujson}", mvn"info.picocli:picocli:${Versions.picocli}")
  // generated BuildInfo.scala (version) via generatedSources; writeAssembly command copies the jar to dist/
  object test extends ScalaTests with ScalafmtModule:  // munit + munit-scalacheck, testFramework = "munit.Framework"
```

(The `mvnDeps` line in `infra` is abbreviated here; exact coordinates are in the file, lines 48-56.)

### 3.2 picocli from Scala: programmatic API, zero reflection

`$REFS/dotbot-scala/app/src/io/worxbend/dotbot/cli/Cli.scala` (234 lines). **No annotations
(`@Command`, `@Option`) are used anywhere.** Commands are built with `picocli.CommandLine.Model`:

```scala
import picocli.CommandLine
import picocli.CommandLine.Model.{CommandSpec, ISetter, OptionSpec}
import picocli.CommandLine.ParseResult

def execute(args: Array[String], stdout: PrintStream = System.out, stderr: PrintStream = System.err): Int =
  val root = CommandSpec.create().name("dotbot-scala").version(s"Dotbot-Scala version ${DotbotApp.version}")
  root.usageMessage().description("A Scala 3 port of Dotbot for bootstrapping dotfiles")
  // ... addHelpOptions(root); addCommonOptions(root, rootState)
  val plan = CommandSpec.create().name("plan")
  root.addSubcommand("plan", plan)

  val command = CommandLine(root)
  command.setOverwrittenOptionsAllowed(true)
  command.setOut(PrintWriter(stdout, true))
  command.setErr(PrintWriter(stderr, true))
  command.setExecutionStrategy { parseResult =>
    if parseResult.isUsageHelpRequested || parseResult.isVersionHelpRequested then
      CommandLine.executeHelpRequest(parseResult)
    else cliCommand(parseResult, ...).execute(stdout, stderr)   // returns Int exit code
  }
  command.execute(args*)
```

Option builders (`Cli.scala:160-196`):

```scala
OptionSpec.builder(Array("-h", "--help")).description("...").usageHelp(true).build()
OptionSpec.builder(Array("-V", "--version")).description("...").versionHelp(true).build()

OptionSpec.builder(names).description(description)
  .`type`(classOf[java.lang.Boolean]).arity("0")
  .setter(setter(value => if value == java.lang.Boolean.TRUE then update()))
  .build()

OptionSpec.builder(names).description(description).`type`(classOf[String])
  .setter(setter(value => Option(value).foreach(item => update(String.valueOf(item)))))
  // .paramLabel("BASE_DIR") when a label is given
  .build()

private def setter(update: Any => Unit): ISetter =
  new ISetter:
    override def set[T](value: T): T = { update(value); value }
```

Design notes from the code and `ARCHITECTURE.md:34,85`:

- picocli setters write into a mutable `CliStateBuilder` **local to one `execute` call**, which yields an
  immutable `CliState` case class; subcommand state is merged with root state by `CliState.mergedWith(parent)`.
  picocli types never leak past the `cli` package.
- Dispatch is by `parseResult.subcommand().commandSpec().name()` into a `CliCommand` enum, then plain Scala.
- Invalid values are *recorded* in state (`addUnknownDirectives`, `addInvalidShellTimeout`) and rejected
  after parsing with a domain error message, rather than thrown from a setter.
- `Main` is three lines: `sys.exit(Cli.execute(args))`.
- `-v` is repeatable (`incrementVerbose`); `--force-color`/`--no-color`, `--emoji`/`--no-emoji` flag pairs;
  `TerminalCapabilities.from(env, consoleAttached)` honours `NO_COLOR`, `NO_EMOJI`, `TERM=dumb`
  (`infra/src/io/worxbend/dotbot/logging/Logger.scala`).

### 3.3 GraalVM configuration for picocli

The whole native config is one file,
`app/resources/META-INF/native-image/io.worxbend/dotbot-scala/native-image.properties`:

```properties
Args = --no-fallback \
       -H:+ReportExceptionStackTraces
```

There is **no `reflect-config.json`, no `reachability-metadata.json`, no `picocli-codegen`** in the repo.
That works because the programmatic `CommandSpec`/`OptionSpec` API with explicit `ISetter`s involves no
reflective field or method access on user classes. CI builds amd64 and arm64 images with
`native-image --no-fallback -jar dist/dotbot-scala.jar -o dist/dotbot` and smoke-tests them, so a missing
reflection entry would fail the pipeline.

Consequences for the new project:

- Follow the same route: programmatic picocli model, no annotations. `picocli-codegen` is a Java annotation
  processor and does not process Scala sources (**UNVERIFIED here**: stated from general knowledge of
  annotation processing, not tested in these repos).
- **UNVERIFIED** for a richer CLI than dotbot's: picocli features not exercised by dotbot (ANSI colour
  schemes via `Help.ColorScheme`, `picocli.AutoComplete` completion-script generation, resource bundles,
  `IVersionProvider`, custom `ITypeConverter`s, the `picocli-shell-jline3` module) have not been proven under
  `--no-fallback` in any owner repo. Each needs a native smoke test when introduced.
- nerd-fonts ships an empty `reflect-config.json` (`[]`) at
  `app/resources/META-INF/native-image/io.worxbend/nerd-fonts-installer/reflect-config.json` as a deliberate
  "we need none" marker. The directory convention is `META-INF/native-image/io.worxbend/<artifact>/`.

### 3.4 Other dotbot conventions

- Modules: `core` (pure domain: handlers, `Plan`, `Ports.scala`, error ADT), `infra` (config parsers for
  YAML/HOCON/JSON/TOML, filesystem, logger, shell runner), `app` (picocli, wiring, output). All tests live in
  `app/test/src` (unit, property, `golden/` suites, `testkit/`).
- Logging: own `Logger(out, err, minimum, color, stylishSymbols)` with `enum Level { Debug, Info, Action, Warning, Error }`.
  No SLF4J/logback anywhere in any owner Scala repo.
- `.scalafmt.conf`: `version = "3.9.0"`, `runner.dialect = Scala3`, `maxColumn = 120`, `align.preset = most`,
  `rewrite.rules = [AvoidInfix, RedundantParens, SortModifiers]`, `rewrite.trailingCommas.style = always`,
  `docstrings.style = Asterisk`.
- `.scalafix.conf`: `rules = [OrganizeImports, DisableSyntax]`, `OrganizeImports.targetDialect = Scala3`,
  `DisableSyntax.noVars/noReturns/noNulls = true`.
- CI `ci-native.yml`: one workflow, jobs `test` → `native` (matrix `ubuntu-24.04` amd64 +
  `ubuntu-24.04-arm` arm64) → `release` (only on `refs/tags/v*`). Steps: `./mill app.compile`,
  `./mill core.fix --check`, `./mill core.checkFormat + infra.checkFormat + app.checkFormat + app.test.checkFormat`,
  `./mill app.test`, `./mill app.writeAssembly --dest dist/dotbot-scala.jar`, `python3 scripts/smoke_cli.py --jar ...`,
  then native build from the downloaded jar and `python3 scripts/smoke_cli.py --binary dist/dotbot`.
  Artifacts: `dotbot-linux-{amd64,arm64}.tar.gz` + `.sha256`.
- Outdated in this repo (do not copy): unpinned `actions/*@v4`, Java 21, Mill 1.1.6, scalafmt 3.9.0,
  mill-scalafix 0.6.0, scalafix on `core` only, `branches: [main, master]`.

---

## 4. nerd-fonts-installer-scala (newest conventions)

### 4.1 Build highlights (`$REFS/nerd-fonts-installer-scala/build.mill`, 205 lines)

```scala
//| mill-version: 1.3.0
//| mvnDeps: ["com.goyeau::mill-scalafix::0.6.2", "ch.epfl.scala:scalafix-interfaces:0.14.9"]
package build

object Versions:
  val project = "1.0.1"
  val scala   = "3.10.0"
  val graalvm    = "25i4-25.0.4.1.1"
  val graalvmTag = "graal-25.4.4.1.1"
  // zio 2.1.26, zio-config 4.1.0, zio-http 3.11.6, zio-json 1.1.0, os-lib 0.11.8, fansi 0.5.1, ...

/** One JVM for everything: compiling, testing and `native-image`. */
object GraalvmWorker extends JvmWorkerModule, JavaHomeModule:
  def jvmVersion = Task.Input: /* per-OS/arch URL to graalvm-ce-builds release tarball */

trait NerdFontsModule extends ScalaModule, ScalafmtModule, ScalafixModule:
  def scalaVersion = Versions.scala
  def jvmWorker    = ModuleRef(GraalvmWorker)
  def jvmVersion   = GraalvmWorker.jvmVersion()
  def scalacOptions = Seq("-deprecation", "-feature", "-unchecked", "-Werror", "-Wsafe-init",
    "-Wunused:all", "-Wvalue-discard", "-Wnonunit-statement", "-source:future")
  trait NerdFontsTests extends ScalaTests, ScalafmtModule, ScalafixModule: ...

object core   extends NerdFontsModule  // "Domain, ports and the install engine. No CLI or terminal code."
object config extends NerdFontsModule  // moduleDeps = Seq(core); file decoding + discovery
object cli    extends NerdFontsModule  // moduleDeps = Seq(core, config); parsing, exit codes, wiring, BuildInfo
object app    extends NerdFontsModule, NativeImageModule  // moduleDeps = Seq(cli); Main + native image
```

Reusable pieces:

- **Generated `BuildInfo`** (`build.mill:119-150`): `version` from `Versions.project`, `commit` from
  `git rev-parse --short=12 HEAD` as a `Task.Input`, `buildDate` from an env var set only by the release
  workflow. Wired through `def generatedSources = Task { super.generatedSources() ++ Seq(buildInfoSources()) }`.
- **Native image flags** (`build.mill:160-197`): `-O2`, `-march=compatibility` (GraalVM 25 defaults to
  `x86-64-v3` on amd64, which crashes on older CPUs and default VMs), `--initialize-at-build-time=scala`,
  `-H:+ReportExceptionStackTraces`, `-J-Dsun.misc.unsafe.memory.access=allow` (suppresses JDK 25's
  `sun.misc.Unsafe` warning banner triggered by `scala.runtime.LazyVals$`), `--enable-native-access=ALL-UNNAMED`.
  The Netty flags (`--initialize-at-run-time=io.netty`, `-H:+SharedArenaSupport`) are zio-http specific and
  **do not apply** unless the new project pulls in Netty.
- **Lesson recorded in the build comments**: a native binary can link, print the right answer and then never
  exit. CI smokes must assert the exit code under `timeout`, not grep stdout.
- `def writeAssembly(dest: String = "dist/<name>.jar") = Task.Command` for a stable jar path.
- Dependency boundary rule: `app -> cli -> {core, config}`, `config -> core`; core never imports CLI or terminal code.

### 4.2 Formatting and lint (quoted)

`.scalafmt.conf`:

```hocon
version = "3.11.5"
runner.dialect = scala3
maxColumn = 110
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

`.scalafix.conf`:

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
DisableSyntax.noWhileLoops = true
DisableSyntax.regex = [
  { id = defaultLocaleCaseFolding
    pattern = "\\.to(Lower|Upper)Case(\\(\\)|\\b(?!\\())"
    message = "Default-locale case folding: pass Locale.ROOT, e.g. toLowerCase(Locale.ROOT)." }
]
```

Caveat for a Glyphora app: `noVars = true` conflicts with the airgradient `Dashboard`, which holds
`private var lifetime: Option[TaskScope]` etc. Either scope `noVars` to the non-TUI modules or use
`AtomicReference`/`Signal` for scope handles.

### 4.3 Config discovery (`config/src/io/worxbend/nerdfonts/config/ConfigLocations.scala`)

Precedence: `--config PATH` → env `NERD_FONTS_INSTALLER_CONFIG` → discovery. Discovery order: working
directory first, then config home (`$XDG_CONFIG_HOME` **only when absolute**, else `~/.config`); in each,
flat `<app>.<ext>` before `<app>/config.<ext>`; extensions probed `yaml, yml, json, conf, hocon`.
The same candidate list feeds the "no config found" hint so the message never names a place that is not
searched. A committed `config.example.yaml` sits at the repo root and is used by CI smokes
(`--config config.example.yaml --dry-run`). Local config filenames are git-ignored.

### 4.4 CI and release

`checks.yml` (jobs `test`, `native-smoke`, `actionlint`), `ubuntu-24.04`, `--no-daemon` on every Mill call:

```sh
./mill --no-daemon mill.scalalib.scalafmt/checkFormatAll
./mill --no-daemon __.fix --check
./mill --no-daemon __.compile
./mill --no-daemon __.test
./mill --no-daemon app.run --version      # args directly after app.run; this wrapper drops everything after `--`
ref="$(./mill --no-daemon show app.nativeImage | sed -n 's/^"\(.*\)"$/\1/p' | tail -n 1)"; path="${ref##*:}"
timeout 60 "$BIN" --version ; timeout 60 "$BIN" --bogus-flag   # must exit 2
```

- No `setup-java` step: Mill fetches its own JDK, cached via `~/.cache/coursier ~/.cache/mill ~/.mill`,
  key on `hashFiles('build.mill', 'mill', '.mill-version', '.scalafmt.conf', '.scalafix.conf')`.
- `actionlint` job: `raven-actions/actionlint@3d39aea... # v2.2.0`.
- `.github/dependabot.yml`: `github-actions` ecosystem, weekly, grouped.
- Also present: `.github/ISSUE_TEMPLATE/{bug_report,feature_request}.yml`, `PULL_REQUEST_TEMPLATE.md`.

`release.yml` (top-level `permissions: {}`, per-job grants):

- Triggers: tag `v*`, push to `main` (path-filtered by a `changes` job), `workflow_dispatch` with a `version` input.
- `build` matrix `linux-amd64` on `ubuntu-24.04`, `linux-arm64` on `ubuntu-24.04-arm` (native-image cannot
  cross-compile). Checks out `github.sha`, not the moving ref.
- Fails if `Versions.project` in `build.mill` does not equal the tag.
- Packages `dist/<name>_<version>_<target>.tar.gz` (binary, `LICENSE`, `config.example.yaml`, `README.md`) +
  `.sha256`, merged into `checksums.txt`; also ships `scripts/install.sh`.
- Rejects binaries needing glibc newer than 2.34 (`objdump -T` scan).
- Tagged release: `gh release create "$TAG" dist/* --verify-tag --generate-notes`; pre-release tags get
  `--prerelease --latest=false`. Every relevant `main` push refreshes a moving `latest` prerelease.

### 4.5 Docs and README style

`README.md` hero like airgradient (centered logo, tagline, coloured shields, anchor link bar, SVG terminal
screenshot from `scripts/screenshots/`), then a "Why" before/after table. `docs/SPEC.md` is the behavioural
contract, `docs/ARCHITECTURE.md` the module map and decision log, plus `docs/SECURITY.md`,
`docs/DEPENDENCIES.md`, `CHANGELOG.md` (Keep a Changelog + SemVer), `CONTRIBUTING.md`. `AGENTS.md` carries a
command table and "Commits: Conventional Commits, small and individually green."

---

## 5. Glyphora's own build conventions (for alignment only)

`$REFS/glyphora/build.mill`: Mill 1.1.9, `.mill-jvm-version` `temurin:25`, Scala 3.9.0, `SbtModule` layout,
`mill-scalafix 0.6.2`, ScalaTest 3.2.20 (+ `scalatestplus scalacheck-1-19:3.2.20.0`), flags
`-deprecation -feature -unchecked -Wunused:all -Werror -release:25`. Example apps use
`trait TuiExampleModule extends TuiModule with NativeImageModule` with
`jvmVersion = "graalvm-community:25.0.2"` and `nativeImageOptions = Seq("--no-fallback", "--enable-native-access=ALL-UNNAMED")`.

Two constraints documented there that bind any consumer:

1. `-release:N` is accepted only when the JVM running scalac is itself `>= N`, and Mill compiles a
   `NativeImageModule` under its `jvmVersion`. Keep `-release` and the GraalVM pin on the same major.
2. macOS x64 has no GraalVM CE build after 25.0.1.

Published artifacts (Maven Central, group `com.worxbend`): `tui-core`, `tui-terminal`, `tui-widgets`,
`tui-runtime`, `tui-macros`, `tui-dsl`, `tui-test` (all `_3`, one synchronized version).

---

## 6. obsctl (skim) — product shape of a "ctl"

Crystal, so no build conventions transfer. What does:

- Three surfaces from one binary: scriptable CLI, TUI, and a daemon. The daemon is the **sole owner** of the
  device connection (`OBS WebSocket`), CLI and TUI are thin clients over a Unix socket carrying
  newline-delimited JSON. The boundary is enforced by a spec that greps the tree
  (`spec/obsctl/architecture_boundary_spec.cr`).
- Layout: `src/obsctl/{cli,config,diagnostics,domain,ipc,obs,runtime,server,service,state,tui}`.
  CLI has `completions`, `watch`, a `doctor` command, `config init --force`, `config validate`, a systemd
  user service installer.
- Paths (`src/obsctl/config/config_paths.cr`): config `~/.config/obsctl/config.yml` or env `OBSCTL_CONFIG`;
  log `~/.local/state/obsctl/obsctl.log`; socket under `$XDG_RUNTIME_DIR`.
- TUI code has dedicated `theme.cr`, `anim.cr`, `keymap.cr`, `localization.cr`, `theme_persistence.cr`.
- Tests run against an in-tree fake server, real Unix sockets and real PTYs; no real device needed.
- Release: static musl binaries for linux amd64 + arm64, tag must match the built `--version`.

Relevance: a single MQTT session per printer is a real constraint (see §7), so obsctl's "one connection
owner" model is the owner's established answer if CLI and TUI must run at the same time. Whether v1 needs a
daemon is an architecture decision for a later doc.

---

## 7. a1-mini-ext-camera (skim) — how the owner already talks to the A1 mini

Source: `$REFS/a1-mini-ext-camera/apps/edge/internal/bambu/mqtt.go` (347 lines),
`pkg/protocol/messages.go:511-641`, `apps/edge/internal/config/config.go:43-179`,
`deploy/pi/edge.yaml.example`, `docs/ARCHITECTURE.md:118-122`, `docs/book/06-...md`.
All values in that repo are placeholders; none are reproduced here beyond their shape.

### 7.1 Transport facts used in production by the owner

| Item | Value | Ref |
| --- | --- | --- |
| Broker | printer itself, `ssl://<host>:8883` (MQTT over TLS) | `mqtt.go:107-113` |
| Username | `bblp` | `mqtt.go:158` |
| Password | the 8-character LAN access code | `mqtt.go:159` |
| Topic subscribed | `device/<serial>/report`, QoS 0 | `mqtt.go:93,174` |
| Client id | `a1cam-edge-<n>` (unique per start) | `mqtt.go:160` |
| Keep-alive | 30 s; auto-reconnect; connect retry every 5 s | `mqtt.go:162-165` |
| Subscribe timeout | 5 s, then forced reconnect after 2 s | `mqtt.go:27-29,177-185` |
| TLS | min TLS 1.2, **hostname/chain verification disabled** ("Bambu LAN certs do not include LAN IP SANs"), optional SHA-256 pin of the DER leaf certificate | `mqtt.go:321-347` |
| MQTT library | `github.com/eclipse/paho.mqtt.golang v1.5.2` | `apps/edge/go.mod:7` |

- The camera agent is **strictly read-only**: it never publishes, not even a `pushall` request. So this repo
  proves nothing about the command topic (`device/<serial>/request`) or command payloads. Those must come
  from the protocol research doc.
- The docs claim read-only subscription works without enabling LAN-only or Developer mode
  (`docs/book/06...md`, "Why You Don't Need Developer Mode"). Whether *publishing control commands* needs
  Developer Mode on current A1 mini firmware is **UNVERIFIED** by this repo.
- Credentials are read off the printer screen: IP + access code under Settings → LAN Only Mode (or Network),
  serial under Settings → Device. Serial is described as 15 alphanumeric characters, access code as 8.
- Fingerprint command documented for users:
  `openssl s_client -connect <PRINTER_IP>:8883 </dev/null 2>/dev/null | openssl x509 -noout -fingerprint -sha256 | cut -d= -f2 | tr -d ':' | tr '[:upper:]' '[:lower:]'`

### 7.2 Config shape (YAML)

```yaml
printer:
  enabled: false
  host: "<PRINTER_IP>"
  port: 8883
  serial: "<PRINTER_SERIAL>"
  access_code: "<ACCESS_CODE>"
  tls_sha256: ""        # optional 64-hex SHA-256 of the printer's self-signed TLS leaf certificate
```

`ValidatePrinterSerial` (`config.go:167-179`) rejects MQTT wildcards (`+`, `#`), `/`, whitespace and control
characters, so a serial can never widen the subscription. Port the same guard. A bearer token there may
also come from an env var (`A1CAM_EDGE_TOKEN`), i.e. secrets-from-env is an accepted pattern.

### 7.3 Telemetry fields the owner consumes

Report payload envelope: `{"print": { ... }}`; messages without a `print` object are ignored (`mqtt.go:32-34,287`).

| JSON key in `print` | Meaning | Type |
| --- | --- | --- |
| `gcode_state` | `IDLE`, `PREPARE`, `RUNNING`, `PAUSE`, `FINISH`, `FAILED` (upper-cased, trimmed) | string |
| `subtask_name` | job name | string |
| `gcode_file` | fallback job name when `subtask_name` is empty | string |
| `layer_num`, `total_layer_num` | layer progress | int |
| `mc_percent` | progress percent | int |
| `mc_remaining_time` | remaining minutes | int |
| `nozzle_temper`, `nozzle_target_temper` | nozzle °C actual / target | float |
| `bed_temper`, `bed_target_temper` | bed °C actual / target | float |
| `spd_lvl` | print speed level | int |

This is the owner's minimal subset, not the full report schema.

### 7.4 State-merging rules worth porting (`messages.go:546-641`)

- Reports are **partial deltas**; only present, non-null fields overwrite cached state. Non-finite floats are dropped.
- `IDLE` clears job name, layers, progress and remaining time, ignoring residual values in the delta.
- A new print is detected on `* → PREPARE`, or `IDLE|FINISH|FAILED → RUNNING`; job counters reset then.
- On `FINISH`/`FAILED` an existing job name and final stats are never overwritten.
- A different non-empty `subtask_name` resets counters; upgrading from the `gcode_file` fallback does not.
- Emission is throttled to 1 Hz, but immediate on connect, `gcode_state`, layer or job-name change (`mqtt.go:282-319`).
- On connection loss, state is replaced by `Connected = false` and pushed at once.
- The roadmap calls for replay tests against captured partial-delta fixtures "proving fields never flicker to zero".

### 7.5 Repo conventions (Go, non-transferable except hygiene)

`AGENTS.md` invariant 6: "Never commit credentials, private IPs/domains, OCIDs, or access codes."
`justfile` with `just check`; `SECURITY.md`; `docs/ARCHITECTURE.md`, `docs/ROADMAP.md`.

---

## 8. Recommended house-style skeleton for `bambu-a1-mini-ctl`

### 8.1 Decisions these repos support

| Area | Recommendation | Basis |
| --- | --- | --- |
| Build tool | **Mill**, committed `./mill` wrapper, single root `build.mill`, `.mill-version` + matching `//\| mill-version:` header, `.mill-jvm-version` = `temurin:25` | all three Scala repos |
| Mill version | `1.3.0` is the newest the owner has proven; `1.4.2` is the newest stable on Central (2026-12-25). Start on 1.3.0 or validate 1.4.2 once. Skip `2.0.0-M2` (milestone) | nerd-fonts; Central metadata |
| Scala | `3.10.0` proven (nerd-fonts); `3.10.1` is the latest stable on Central. Note Glyphora 0.20.0 is built with 3.9.0 (forward-compatible in the 3.x line) | nerd-fonts, Glyphora |
| JDK | 25 for compile/test, `-release:25`; GraalVM CE 25 for the image | airgradient, Glyphora |
| Layout | Mill-native `ScalaModule` (`<module>/src`, `<module>/test/src`, `<module>/resources`) | dotbot, nerd-fonts |
| Package root | `io.worxbend.bambu` (**open**: confirm name) | dotbot, nerd-fonts |
| Glyphora | `mvn"com.worxbend::tui-dsl:0.20.0"` in the TUI module only; `mvn"com.worxbend::tui-test:0.20.0"` in tests only; `def repositories = Seq("https://repo.maven.apache.org/maven2")` | airgradient |
| CLI | `mvn"info.picocli:picocli:4.7.7"` (still latest), **programmatic `CommandSpec`/`OptionSpec` API, no annotations**, picocli confined to the `cli` module, state collected into immutable case classes | dotbot |
| JSON | `com.lihaoyi::ujson:4.4.3` | airgradient, dotbot |
| Concurrency | no effect system; Glyphora `TaskScope`/`Signal` in the TUI, plain JDK or Ox in the client | airgradient, dotbot |
| Config | YAML or JSON at `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/config.<ext>` (fallback `~/.config`), precedence flag → env var → discovery; atomic writes; file mode `0600` because it holds the access code (**new requirement**, no owner Scala repo stores a secret yet); access code also accepted from an env var | airgradient `LocalPaths`, nerd-fonts `ConfigLocations`, a1cam `edge.yaml` |
| State/data | `$XDG_DATA_HOME/bambu-a1-mini-ctl/` (job history JSONL), `$XDG_STATE_HOME` or `~/.local/state/bambu-a1-mini-ctl/` for logs | airgradient, obsctl |
| Logging | no logging framework; own small leveled logger to stderr/file; never log to stdout while the TUI owns the screen; honour `NO_COLOR`, `TERM=dumb` | dotbot `Logger`, airgradient |
| Tests | ScalaTest 3.2.20 `AnyFunSuite`, `*Spec.scala`, `Pilot` + `HeadlessBackend` for UI, one forked JVM per test class, JSON fixtures of captured (sanitised) report deltas, an in-process fake MQTT broker for the client | airgradient, Glyphora, a1cam roadmap |
| Format | scalafmt 3.11.5 (also latest on Central), nerd-fonts ruleset with `maxColumn = 120` | nerd-fonts + airgradient |
| Lint | `com.goyeau::mill-scalafix::0.6.2`, `OrganizeImports` + `DisableSyntax`, applied to tests too | nerd-fonts, Glyphora |
| Native | Mill `NativeImageModule`, `jvmVersion = "graalvm-community:25.0.2"`, `--no-fallback -march=compatibility --enable-native-access=ALL-UNNAMED -H:+ReportExceptionStackTraces` | airgradient, nerd-fonts |
| Version source | `Versions.project` in `build.mill` → generated `BuildInfo` (version, commit, build date) | nerd-fonts |
| CI | `checks.yml` + `release.yml`, SHA-pinned actions, `permissions: contents: read`, actionlint, dependabot for actions | nerd-fonts, airgradient |
| Release | tag `vX.Y.Z` must equal `Versions.project`; linux-amd64 + linux-arm64 native tarballs + checksums + runnable jar | nerd-fonts, airgradient |
| Docs | `README.md` (centered hero, badges, real renderer SVG), `AGENTS.md`, `docs/architecture.md`, `CHANGELOG.md` (Keep a Changelog), `LICENSE` (MIT), `SECURITY.md` | all |
| Commits | Conventional Commits, small and individually green, straight to `main` | nerd-fonts `AGENTS.md`, user request |

### 8.2 Module layout

```
bambu-a1-mini-ctl/
  build.mill  mill  .mill-version  .mill-jvm-version  .scalafmt.conf  .scalafix.conf
  core/      src/io/worxbend/bambu/core/...      pure domain: PrinterState, ReportDelta merge, command model, error ADT, ports
  protocol/  src/io/worxbend/bambu/protocol/...  MQTT/TLS/FTPS adapters behind core ports (only module with network deps)
  config/    src/io/worxbend/bambu/config/...    XDG paths, config file decode/encode, secrets handling
  cli/       src/io/worxbend/bambu/cli/...       picocli command tree, output renderers (table/json), exit codes, BuildInfo
  tui/       src/io/worxbend/bambu/tui/...       Glyphora app, themes, screens; depends on tui-dsl
  app/       src/io/worxbend/bambu/app/Main.scala  entry point + NativeImageModule
             resources/META-INF/native-image/io.worxbend/bambu-a1-mini-ctl/native-image.properties
  scripts/   package.py, smoke-cli, smoke-pty, capture/check-snapshots
  docs/      research/, architecture.md, assets/ (renderer SVG + txt captures)
  .github/   workflows/{checks,release}.yml, dependabot.yml
```

Dependency direction: `app -> {cli, tui} -> {protocol, config} -> core`. `core` has no third-party
dependencies; picocli appears only in `cli`; Glyphora only in `tui`; the MQTT client only in `protocol`.
Whether `cli` launches `tui` directly (`bambuctl tui`) or `app` routes is a detail for the architecture doc.

### 8.3 Starting `build.mill` (sketch; versions as verified above, not yet compiled)

```scala
//| mill-version: 1.3.0
//| mvnDeps: ["com.goyeau::mill-scalafix::0.6.2"]
package build

import com.goyeau.mill.scalafix.ScalafixModule
import mill.*
import mill.javalib.NativeImageModule
import mill.scalalib.*
import mill.scalalib.scalafmt.ScalafmtModule

object Versions:
  val project   = "0.1.0"
  val scala     = "3.10.0"
  val glyphora  = "0.20.0"
  val picocli   = "4.7.7"
  val ujson     = "4.4.3"
  val scalatest = "3.2.20"
  val graalvm   = "graalvm-community:25.0.2"

trait BambuModule extends ScalaModule, ScalafmtModule, ScalafixModule:
  def scalaVersion  = Versions.scala
  def repositories  = Seq("https://repo.maven.apache.org/maven2")
  def scalacOptions = Seq("-deprecation", "-feature", "-unchecked", "-Werror", "-Wunused:all",
    "-Wvalue-discard", "-Wnonunit-statement", "-release:25")

  trait BambuTests extends ScalaTests, TestModule.ScalaTest, ScalafmtModule, ScalafixModule:
    def mvnDeps          = Seq(mvn"org.scalatest::scalatest:${Versions.scalatest}")
    def testForkGrouping = discoveredTestClasses().map(Seq(_))
```

Then `core`, `protocol`, `config`, `cli` (picocli + generated `BuildInfo`), `tui`
(`mvn"com.worxbend::tui-dsl:${Versions.glyphora}"`, tests add `tui-test`), and
`object app extends BambuModule, NativeImageModule` with `jvmVersion = Versions.graalvm`.
`ScalafixModule` needs SemanticDB; nerd-fonts additionally pins `ch.epfl.scala:scalafix-interfaces:0.14.9`
in the build header, copy that line if `__.fix` fails to resolve.
`TestModule.ScalaTest` import path differs between repos (`mill.javalib.TestModule` in airgradient): adjust on first compile.

### 8.4 CI skeleton

`checks.yml` (push to `main`, PRs, `workflow_dispatch`; `ubuntu-24.04`):

1. `./mill --no-daemon mill.scalalib.scalafmt/checkFormatAll`
2. `./mill --no-daemon __.fix --check`
3. `./mill --no-daemon __.compile`
4. `./mill --no-daemon __.test`
5. snapshot drift check (renderer SVG/text captures) and Glyphora dependency-boundary check
6. JVM assembly + smokes (`--version`, `--help`, `--demo --json`, PTY smoke of the TUI in demo mode)
7. native image build + the same smokes under `timeout`, asserting exit codes (unknown flag → 2)
8. `actionlint`

`release.yml`: tag `v*` → reuse checks → matrix `ubuntu-24.04` / `ubuntu-24.04-arm` → tarball
`bambu-a1-mini-ctl_<version>_<target>.tar.gz` + `checksums.txt` → `gh release create --verify-tag --generate-notes`.
No CI job may reach a real printer: everything runs against demo data and a fake broker.

### 8.5 Carry-over rules for `AGENTS.md`

- Never commit real access codes, serials, IPs, certificate fingerprints or captured job names; fixtures are sanitised.
- `--demo` is fully offline, deterministic, and touches neither config nor history.
- Network and disk IO stay off Glyphora's render thread; every polling/subscription scope is owned and closed.
- Stale or missing telemetry is shown as stale or missing, never as zero.
- Report mock/synthetic validation separately from validation on real hardware.
- Screenshots in the README come from the real renderer via the snapshot harness.

### 8.6 Outdated or inconsistent things worth fixing rather than copying

| Found | Where | Do instead |
| --- | --- | --- |
| Glyphora 0.20.0 pinned while repo tags `v0.21.0/0.21.1` exist but are **not on Maven Central** | airgradient, Central | Use 0.20.0; ask the owner to publish 0.21.x, then bump |
| Glyphora GitHub Releases stop at `v0.13.0` although tags go to `v0.21.1` | `gh release list -R worxbend/glyphora` | Informational; rely on Central metadata, not GitHub Releases |
| Java 21, `-release:21`, `graalvm/setup-graalvm@v1` with raw `native-image -jar` | dotbot | JDK 25 + Mill `NativeImageModule` |
| Unpinned `actions/*@v4`, `branches: [main, master]` | dotbot | SHA-pinned v6-v8 actions, `main` only |
| Mill 1.1.6 / 1.1.9, scalafmt 3.9.0, mill-scalafix 0.6.0 | dotbot, airgradient | Mill 1.3.0+, scalafmt 3.11.5, mill-scalafix 0.6.2 |
| No scalafix at all; four-line scalafmt config | airgradient | nerd-fonts rulesets |
| Version is a `val` in `Main.scala`, scraped by regex in Python and in the release workflow | airgradient | generated `BuildInfo` from `Versions.project` |
| Hand-rolled 20-line option parser, hand-written help text | airgradient | picocli (requested by the owner) |
| Single 1273-line `Dashboard.scala` | airgradient | split per screen/widget inside a `tui` module |
| Root package `com.worxbend.*` | airgradient | `io.worxbend.*` |
| Native release for linux-amd64 only | airgradient | add `ubuntu-24.04-arm` leg (dotbot and nerd-fonts already do) |
| TLS verification off with an *optional* pin | a1-mini-ext-camera | same mechanism is unavoidable for LAN certs, but make trust-on-first-use pinning the default and warn loudly when unpinned (design choice to confirm) |
| No secret-at-rest handling in any Scala repo | all | config file `0600`, env-var override, never echo the access code |

---

## 9. Open questions / unverified

1. **Glyphora version**: is 0.21.x going to be published to Central, and is 0.20.0 sufficient for the
   animation features wanted? (0.21.x: 404 on Central as of 2026-12-25.)
2. **picocli beyond dotbot's subset under native-image** (colour schemes, completion generation,
   converters, version providers): unproven in owner repos; needs a native smoke per feature.
3. **`picocli-codegen` with Scala**: assumed not applicable; not tested.
4. **MQTT client library for the JVM** and its native-image behaviour: no owner Scala repo uses MQTT
   (the camera project uses Go paho). To be settled by the protocol/library research doc.
5. **Control commands**: the owner's only A1 mini integration is read-only; request topic, payloads,
   sequence ids and any Developer-Mode requirement are not evidenced by these repos.
6. **Daemon or not**: obsctl's single-connection-owner daemon is the owner's precedent; whether the printer's
   broker tolerates concurrent CLI + TUI sessions is not evidenced here.
7. **Package root and binary name** (`io.worxbend.bambu`? `bambuctl`?): owner preference unknown.
8. **Mill 1.4.2 / Scala 3.10.1**: newer than anything the owner has in use; unvalidated with Glyphora 0.20.0.
9. The `build.mill` sketch in §8.3 was not compiled.
