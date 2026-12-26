# 05 — JVM stack, picocli from Scala 3, and prior art

> **History**, from before the code: how the libraries were chosen. What is used today is in `build.mill`. The tool is
> called `bambu` today.

Research date: 2026-12-25. Scope: library/toolchain choices (Part A) and prior-art survey with a feature wishlist (Part B).
No printer or LAN host was contacted. All placeholders: `<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>`.
`bctl` is used below as a **placeholder binary name** (final name is an open decision).

Verification legend:

- **[V-mvn]** version read from `repo1.maven.org/.../maven-metadata.xml` on 2026-12-25.
- **[V-src]** read in a reference clone under `$SCRATCH/refs/<name>` (path + line given).
- **[V-run]** executed locally (Temurin 25.0.5.1, Scala 3.9.0 via the `scala` runner 1.18.0, Ryzen 7 5700X). Sources: `$SCRATCH/picotest/smoke.scala`, `$SCRATCH/picotest2/repl.scala`.
- **[K]** from the author's prior knowledge of well-known docs, not re-fetched this session.
- **UNVERIFIED** — plausible, not checked; verify before relying on it.

---

## 0. TL;DR decisions

| Concern | Pick | Coordinates (Mill syntax) | Why in one line |
|---|---|---|---|
| Language / build | Scala **3.9.0**, Mill **1.1.9**, `-release:25` | same as glyphora | Match glyphora's own toolchain and the owner's sibling app |
| TUI | glyphora **0.21.1** | `mvn"com.worxbend::tui-dsl:0.21.1"`, test `mvn"com.worxbend::tui-test:0.21.1"` | Given |
| CLI parser | picocli **4.7.7** | `mvn"info.picocli:picocli:4.7.7"` | Latest; annotations work on Scala 3 classes [V-run] |
| REPL (v1) | picocli-shell-jline3 4.7.7 + JLine **4.4.5** split jars | `mvn"info.picocli:picocli-shell-jline3:4.7.7".exclude("org.jline" -> "jline")` + `jline-reader`/`jline-console`/`jline-builtins` 4.4.5 | Works against JLine 4.4.5 once the 3.29 bundle is excluded [V-run] |
| MQTT | Eclipse Paho v3 **1.2.5** behind an own `MqttPort` trait | `mvn"org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5"` | One 250 KB jar, no deps, has GraalVM reachability metadata; fallback = in-house MQTT 3.1.1 subset |
| FTPS | Apache Commons Net **3.13.0** | `mvn"commons-net:commons-net:3.13.0"` | Only mature JVM implicit-FTPS client; TLS session reuse needs care (§A5) |
| JSON | **ujson 4.4.3** (mutable AST + deep merge) | `mvn"com.lihaoyi::ujson:4.4.3"` | Loosely-typed partial reports; owner already uses it |
| Config | **HOCON** via Typesafe Config **1.4.10** | `mvn"com.typesafe:config:1.4.10"` | Layered `withFallback` = flag/env/project/user precedence for free |
| Logging | **scribe 3.19.1** to file + in-memory ring; stderr redirected in TUI mode | `mvn"com.outr::scribe:3.19.1"`, `mvn"com.outr::scribe-file:3.19.1"` | Programmatic, no reflection, never writes to the tty |
| Distribution | GraalVM native-image (`graalvm-community:25.0.2`, as glyphora) primary; JVM jar + JDK 25 AOT cache as fallback | Mill `NativeImageModule` | CLI startup; glyphora is built for it |
| Concurrency | Direct style: virtual threads + `java.util.concurrent`; glyphora `Async` / `RenderThread.capture()` to cross into the UI | — | glyphora has no effect system; do not add one |

---

# PART A — JVM stack

## A1. What glyphora dictates

Clone: `refs/glyphora` @ `eaf677bc` (2026-12-12).

- **Scala 3.9.0, Mill 1.1.9, JDK 25** (`.mill-version`, `.mill-jvm-version` = `temurin:25`, `build.mill` `def scalaVersion = "3.9.0"`, `-release:25`). Strict flags: `-deprecation -feature -unchecked -Wunused:all -Werror`. [V-src `refs/glyphora/build.mill`]
- Published as seven `com.worxbend::tui-*` artifacts at **0.21.1** on Maven Central; apps depend on `tui-dsl` only and `import io.worxbend.tui.dsl.*`. [V-src `refs/glyphora/README.md`]
- **No effect system.** Concurrency = one render thread per `Runner` plus plain worker threads. Rules [V-src `refs/glyphora/CLAUDE.md`, `refs/glyphora/website/docs/async-and-timers.md`]:
  - `Signal.set` must run on the render thread (`RenderThread.checkRenderThread()` throws off-thread).
  - Blocking work: `Async.run(work)(onDone)` / `Async.runCatching(work) { case Right(v) => …; case Left(e) => … }` — callback is delivered on the render thread.
  - Long-lived background producers (our MQTT callback thread) must call `RenderThread.capture()` **on the render thread before going async** and post through the captured loop / `RunnerHandle.runOnRenderThread(...)`.
  - Admission is bounded: worker pool `max(2, cores)`, 256 queued submissions, 1024 outstanding callbacks per render owner; overflow throws `RejectedExecutionException` synchronously. **Consequence: coalesce MQTT reports (latest-wins) before posting to the UI; never post one callback per message blindly.**
  - Anything printed to stderr lands on top of the alternate screen (the doc says so explicitly) — see §A8.
- **Zero reflection is a CI-enforced rule in glyphora** (`java.lang.reflect` / `Class.forName` grepped out); examples build with `--no-fallback` and no `reflect-config.json`. Native image options used: `--no-fallback --enable-native-access=ALL-UNNAMED` (second one silences JEP 472 warnings from JLine 4's JNI loader). GraalVM pin: `graalvm-community:25.0.2`. For shipped binaries the docs add `-march=compatibility` and `-Os`. [V-src `refs/glyphora/build.mill`, `refs/glyphora/website/docs/native-image.md`]
- Terminal backend uses **`org.jline:jline-terminal:4.4.5` + `org.jline:jline-terminal-jni:4.4.5`**, deliberately *not* the `org.jline:jline` bundle. [V-src `refs/glyphora/terminal/package.mill:44-45`]
- **Print mode exists**: `Console.print(view, width=…, colors=…, height=…, theme=…)` renders any glyphora view once to stdout with no runner, honours `NO_COLOR` / `FORCE_COLOR`, falls back to `COLUMNS`/80 when not a tty. `NonInteractivePolicy` decides what a `TuiApp` does with no tty. [V-src `refs/glyphora/website/docs/print-mode.md`] **Use this for CLI human output (tables, panels, progress) so CLI and TUI share one visual language.**
- Tests: ScalaTest 3.2.20; `Pilot`, `BufferAssertions`, `GoldenFrames` in `tui-test`; one forked JVM per test class because `RenderThread` registry is process-global (`testForkGrouping`).
- Owner's sibling app `refs/airgradient-tui-scala/build.mill` is the template to copy: `app` module (`SbtModule`, `tui-dsl`, `ujson:4.4.3`) + separate `native` module with `NativeImageModule`, `jvmVersion = "graalvm-community:25.0.2"`, `nativeImageOptions = Seq("--no-fallback", "-march=compatibility", "--enable-native-access=ALL-UNNAMED")`. [V-src]

Recommended module layout (Mill):

```
core/      protocol model, report merge, command payloads, ports (MqttPort, FtpsPort)   deps: ujson
transport/ Paho + commons-net adapters, TLS trust                                       deps: core, paho, commons-net
cli/       picocli commands, output renderers, config, completion                       deps: core, transport, picocli, config, tui-dsl (Console.print)
tui/       glyphora TuiApp                                                             deps: core, transport, tui-dsl
app/       Main (dispatch: no args + tty → TUI? or `bctl tui`), NativeImageModule
```

## A2. Versions snapshot (Maven Central, 2026-12-25) [V-mvn]

| Artifact | Latest | Last publish | Note |
|---|---|---|---|
| `info.picocli:picocli` / `-shell-jline3` / `-codegen` | 4.7.7 | 2025-04-19 | No release since; repo still gets commits (last seen 2026-08) |
| `com.hivemq:hivemq-mqtt-client` | 1.4.2 | 2026-11-03 | Netty 4.1.140.Final, RxJava 2.2.21, jctools 4.0.7, dagger 2.42 (from its POM) |
| `org.eclipse.paho:org.eclipse.paho.client.mqttv3` | 1.2.5 | 2020-07-14 | Unmaintained; last repo commit 2024-01 (security file only) |
| `org.eclipse.paho:org.eclipse.paho.mqttv5.client` | 1.2.5 | 2020-07-14 | MQTT 5 only — not needed |
| `io.vertx:vertx-mqtt` | 5.2.5 | 2026-12-17 | Pulls all of Vert.x core + Netty; rejected |
| `commons-net:commons-net` | 3.13.0 | 2026-03-18 | |
| `com.lihaoyi:ujson_3` / `upickle_3` | 4.4.3 | 2026-02-14 | |
| `com.github.plokhotnyuk.jsoniter-scala:jsoniter-scala-core_3` | 2.45.0 | 2026-12-02 | |
| `io.circe:circe-core_3` | 0.14.17 (0.15.0-M1 milestone) | 2026-10 | |
| `dev.zio:zio-json_3` | 1.1.3 | 2026-11-18 | |
| `com.typesafe:config` | 1.4.10 | 2026-11-06 | |
| `org.ekrich:sconfig_3` | 2.2.0 | 2026-12-06 | Pure-Scala HOCON port |
| `com.github.pureconfig:pureconfig-core_3` | 0.17.12 | 2026-12-04 | |
| `org.virtuslab:scala-yaml_3` | 0.3.3 | 2026-07-21 | |
| `org.tomlj:tomlj` | 2.2.0 | 2026-09-30 | read-only parser, ANTLR runtime |
| `com.electronwill.night-config:toml` | 3.9.0 | 2026-06-06 | read + write |
| `com.indoorvivants:toml_3` | 0.3.0 | 2025-02-09 | |
| `com.outr:scribe_3` | 3.19.1 | 2026-11-09 | |
| `org.slf4j:slf4j-api` | 2.0.20 stable (2.1.0-alpha1) | 2026-09 | |
| `ch.qos.logback:logback-classic` | 1.6.10 | 2026-12-17 | |
| `org.jline:jline` | 4.7.1 | 2026-11-26 | glyphora pins 4.4.5 split jars — follow glyphora |
| `org.scala-lang:scala3-library_3` | 3.10.1 stable (3.10.2-RC3) | 2026-12 | Use 3.9.0 to match glyphora; newer minor can consume 3.9 artifacts, not vice versa |
| `com.softwaremill.ox:core_3` | 1.1.3 | 2026-12-14 | Not needed |
| `org.scalameta:munit_3` | 1.3.7 | 2026-12-17 | glyphora uses ScalaTest 3.2.20 — follow glyphora |
| `org.jmdns:jmdns` | 3.6.5 | 2026-10-31 | Only if mDNS discovery is wanted; Bambu discovery is SSDP on UDP 2021 (see protocol docs), so likely unnecessary |
| `org.bouncycastle:bcprov-jdk18on` | 1.87 | 2026-11-11 | Only if FTPS session reuse forces it (§A5) |
| `org.graalvm.buildtools:native-maven-plugin` | 1.1.21 | 2026-12-09 | Irrelevant when using Mill |

GraalVM CE builds (GitHub `graalvm/graalvm-ce-builds` releases, read via `gh api`): latest tag **`graal-25.6.5.1`** (2026-11-24, "GraalVM Community 25 Innovation 6", base JDK 25.0.5.1); monthly since `25.1` (May 2026).

## A3. picocli 4.7.7 from Scala 3

Clone: `refs/picocli` @ tag `v4.7.7`. Everything marked [V-run] was executed in `picotest/smoke.scala`.

### A3.1 Annotated classes — works, with these Scala rules

```scala
import picocli.CommandLine
import picocli.CommandLine.{ArgGroup, Command, Mixin, Parameters, ParentCommand, ScopeType, Spec, Option as Opt}
import picocli.CommandLine.Model.CommandSpec
import java.util.concurrent.Callable
import scala.compiletime.uninitialized

@Command(name = "speed", description = Array("Set print speed profile"))
final class SpeedCmd extends Callable[Integer]:
  @ParentCommand var parent: Root = uninitialized
  @Parameters(index = "0", description = Array("one of: ${COMPLETION-CANDIDATES}")) var level: Speed = uninitialized
  @Opt(names = Array("-y", "--yes")) var yes: Boolean = false
  def call(): Integer = 0
```

Rules (each one bit during the smoke test or is enforced in picocli source):

1. **Rename the import**: `picocli.CommandLine.Option as Opt` — otherwise it shadows `scala.Option`.
2. **Every annotation array is `Array(...)`** (`names`, `description`, `version`, `header`, `subcommands`, `converter`). Arguments must be compile-time constants: no interpolation, no `.stripMargin`. Use picocli's `%n` and `${...}` variables instead.
3. **Fields are `var`, never `val`** for primitives/Strings: a Scala `val` compiles to a `final` field and picocli throws `InitializationException("Constant (final) primitive and String fields like … cannot be used as @Option")`. [V-run] [V-src `refs/picocli/src/main/java/picocli/CommandLine.java:12045`]. Use `scala.compiletime.uninitialized` for reference-typed vars (`@Spec`, `@Mixin`, `@ParentCommand`, `@ArgGroup`).
4. Java annotations on a Scala `var` land on the private JVM field, which is what picocli reflects on — no `@field` meta-annotation needed. [V-run]
5. **Scala 3 enums**: only `enum X extends java.lang.Enum[X]` is a JVM enum and gets picocli's built-in conversion, `${COMPLETION-CANDIDATES}`, and case-insensitive matching via `cmd.setCaseInsensitiveEnumValuesAllowed(true)`. [V-run] A plain Scala `enum` needs an `ITypeConverter` (`converter = Array(classOf[FmtConverter])`). [V-run]
6. **`scala.Option[T]` fields are not understood.** Use nullable vars / sentinel defaults at the picocli boundary and convert to `Option` immediately in `call()`; or `java.util.Optional[T]` (supported by picocli). Keep picocli types out of `core`.
7. Command classes need a **no-arg constructor** when referenced via `subcommands = Array(classOf[...])`. To inject dependencies, pass a custom `CommandLine.IFactory` (`new CommandLine(classOf[Root], factory)`) that constructs commands with an `AppContext`; fall back to `CommandLine.defaultFactory()` for converters/mixins. This is also the test seam.
8. Scala `object`s cannot be listed in `subcommands = Array(...)`; register with `cmd.addSubcommand("name", TheObject)`. Prefer classes.
9. `Callable[Integer]` (boxed `java.lang.Integer`), not `Callable[Int]`.

Verified behaviours [V-run]: nested subcommands via `subcommands`, `mixinStandardHelpOptions`, `@Mixin` with `scope = ScopeType.INHERIT` (global `-p/--printer` accepted both before and after the subcommand), exclusive `@ArgGroup(exclusive = true, multiplicity = "1")`, `ParameterException(spec.commandLine(), msg)` → exit 2 + usage, `setAbbreviatedSubcommandsAllowed(true)` (`bctl sp sport`), `IDefaultValueProvider`, `IExecutionExceptionHandler` returning a custom exit code, `picocli.AutoComplete.bash("bctl", cmd)`.

### A3.2 Programmatic `CommandSpec` API (reflection-free option)

Works, more verbose. Two traps found [V-run]:

- A `CommandSpec.create()` with no user object fails at execute time with `Parsed command (null) is not a Method, Runnable or Callable`; `setExecutionStrategy` on the *sub* `CommandLine` is ignored (the root's strategy runs). **Use `CommandSpec.wrapWithoutInspection(runnableOrCallable)`** — the user object is run, and no reflection inspects it.
- Setters are invoked with `null` to reset state before each parse (`[picocli WARN] Could not set initial value … null`); a setter must accept `null` and treat it as "reset to default". Forgetting this leaks option values between REPL invocations (observed: `--node` value from call 1 visible in call 2).

```scala
val l = Light()                                             // plain class with vars, implements Runnable
val light = CommandSpec.wrapWithoutInspection(l).name("light")
light.addPositional(PositionalParamSpec.builder().index("0").paramLabel("on|off").`type`(classOf[String]).arity("1")
  .completionCandidates(java.util.List.of("on", "off"))
  .setter(new CommandLine.Model.ISetter { def set[T](v: T): T = { l.on = v == "on"; v } }).build())
root.addSubcommand("light", light)
```

**Recommendation:** annotations for the command tree (readability, mixins, ArgGroups, generated help), plus a generated reflect-config for native-image (§A3.9). Keep the programmatic API for dynamically generated commands (e.g. user-defined macros/aliases from config). If the owner wants to keep glyphora's "no reflect config at all" purity, a thin Scala DSL over `wrapWithoutInspection` is the alternative — decide once, in the spike (§A10).

### A3.3 Shared options: mixins, inherited options, ArgGroups

- `GlobalOpts` mixin on root: `-p/--printer`, `-o/--output`, `--json`, `-q/--quiet`, `-v/--verbose` (repeatable `Array[Boolean]` → count), `--color=auto|always|never`, `--no-input`, `--timeout`, `--config`. Mark those that must work after the subcommand with `scope = ScopeType.INHERIT`.
- `ConnectionOpts` ArgGroup (non-exclusive, `heading = "Connection overrides:%n"`): `--host`, `--serial`, `--access-code-file`, `--access-code-stdin`. Deliberately **no `--access-code <value>` flag** (leaks into shell history/`ps`); the Go CLI makes the same choice [V-src `refs/tobiasbischoff_bambu-cli/cmd/bambu-cli/main.go:152-153`].
- `ConfirmOpts` mixin for destructive commands: `-y/--yes`, `--dry-run`.
- Exclusive groups: `temp set (--nozzle | --bed) <°C>`, `files rm (<path>… | --all)`.
- `@Opt(names = Array("--access-code"), interactive = true, arity = "0..1")` gives a no-echo prompt. Hiding that prompt when stdin is not a tty is an upstream commit ("[#2516]", 2026-05) made *after* the 4.7.7 release, so it is not in the released jar — guard interactive options with our own tty check.

### A3.4 Converters

`ITypeConverter[T]` classes (no-arg ctor) registered per option (`converter = Array(classOf[X])`) or globally (`cmd.registerConverter(classOf[T], conv)`). Planned: `Celsius` (range-checked per target), `Percent`, `SpeedLevel`, `Duration` (`5s`, `2m`; picocli has built-in ISO `java.time.Duration` but `PT5S` is user-hostile), `PlateRef`, `AmsSlot` (`0-3`, `ext`), `RemotePath`, `HexColor`. Throw `CommandLine.TypeConversionException(msg)` for clean exit-2 errors.

### A3.5 @-files and config-backed defaults

- **@-files** are on by default (`cmd.setExpandAtFiles(true)`); `bctl print start @benchy.args`. An argument that legitimately starts with `@` must be written `@@x`. `picocli.useSimplifiedAtFiles` / `setUseSimplifiedAtFiles(true)` switches to one-arg-per-line with `#` comments [V-src `refs/picocli/src/main/java/picocli/CommandLine.java:3585-3600`]. `showAtFileInUsageHelp = true` documents it in help.
- **Defaults precedence in picocli: command line > `IDefaultValueProvider` > annotation `defaultValue`.** Built-in `PropertiesDefaultProvider` reads `${user.home}/.<cmd>.properties` (override with `-Dpicocli.defaults.<cmd>.path`) — properties format only. For HOCON, write `ConfigDefaultProvider(config: com.typesafe.config.Config) extends IDefaultValueProvider`:
  - key = `defaults.<qualified.command.path>.<long-option-without-dashes>`, e.g. `defaults.print.start.bed-leveling = true`; walk up to parent command paths, then `defaults.<option>`.
  - env layer first: `BCTL_<OPTION_UPPER_SNAKE>` (so env beats file) — implement in the provider, because annotation-level `${env:VAR}` in `defaultValue` would lose to the provider.
  - return `null` for "no opinion".
  - Profile resolution (which printer) is **not** a default-provider job; it is done in `AppContext` after parsing (needs `--printer`, env `BCTL_PRINTER`, project file, `current-profile`).
- Variables usable in annotation strings: `${DEFAULT-VALUE}`, `${COMPLETION-CANDIDATES}`, `${env:NAME}`, `${sys:name}`, `${NAME:-fallback}`, `${COMMAND-NAME}`, `${ROOT-COMMAND-NAME}`. [K]

### A3.6 Help styling, colour schemes, banners

- Markup in any help string: `@|bold,fg(208) text|@`. `fg(n)` with 0–255 = 256-colour palette (`fg(208)` → `ESC[38;5;208m` [V-run]); `fg(r;g;b)` with components 0–5 = 6×6×6 cube. **No true-colour in picocli markup** — for gradients render the banner with glyphora instead.
- Colour scheme: `new CommandLine.Help.ColorScheme.Builder().commands(Style.bold, Style.fg_cyan).options(Style.fg_yellow).parameters(…).optionParams(Style.italic).errors(Style.fg_red, Style.bold).stackTraces(Style.italic).ansi(Ansi.AUTO).build()` then `cmd.setColorScheme(scheme)` (applies to subcommands added before the call). `Ansi.Style.parse("fg(208)")` for palette colours.
- `Ansi.AUTO` logic [V-src `refs/picocli/src/main/java/picocli/CommandLine.java:17905-17929`]: `NO_COLOR` set → off; `CLICOLOR_FORCE` set and ≠ `0` → on; `CLICOLOR=0` / `ConEmuANSI=OFF` → hint off; otherwise tty check that calls `java.io.Console.isTerminal` reflectively (correct on JDK 22+, where `System.console()` is non-null when redirected). `-Dpicocli.ansi=true|false|tty` overrides. Wire `--color=always|never|auto` to `Ansi.ON/OFF/AUTO` in a pre-parse step and pass the same decision to glyphora `Console.print(colors = …)`. **Native-image note:** that reflective `Console.isTerminal` lookup needs a reflection entry or AUTO silently degrades — covered by the picocli entry in the reachability-metadata repo / generated config (UNVERIFIED which; test `bctl --help | cat` vs tty in the native smoke test).
- Banner/sections: `header`, `headerHeading`, `descriptionHeading`, `optionListHeading`, `commandListHeading`, `footer`, `footerHeading`, `synopsisHeading`, `usageHelpAutoWidth = true`, `sortOptions = false`, `sortSynopsis = false`, `abbreviateSynopsis = true`, `showDefaultValues = true`, `exitCodeListHeading` + `exitCodeList = Array("0:OK", "2:Usage", …)`.
- Full control: `cmd.getHelpSectionMap().put(SECTION_KEY_HEADER, help => …)` with `IHelpSectionRenderer`; reorder with `cmd.setHelpSectionKeys(...)`. Keys [V-src]: `HEADER_HEADING, HEADER, SYNOPSIS_HEADING, SYNOPSIS, DESCRIPTION_HEADING, DESCRIPTION, PARAMETER_LIST_HEADING, AT_FILE_PARAMETER, PARAMETER_LIST, OPTION_LIST_HEADING, OPTION_LIST, END_OF_OPTIONS, COMMAND_LIST_HEADING, COMMAND_LIST, EXIT_CODE_LIST_HEADING, EXIT_CODE_LIST, FOOTER_HEADING, FOOTER`. Use a custom `SECTION_KEY_COMMAND_LIST` renderer for `gh`-style grouped commands ("PRINT", "HARDWARE", "FILES", "SETUP"), and a custom `SECTION_KEY_HEADER` on the root only that prints a glyphora-rendered gradient logo when stdout is a tty and width ≥ 60 (plain one-liner otherwise).
- `@Command(aliases = Array("ls"))`, `hidden = true` (internal `__complete`), `subcommandsRepeatable`, `helpCommand`, `scope`.

### A3.7 Shell completion

- `picocli.AutoComplete.bash(scriptName, commandLine)` returns the script as a string; built-in subcommand class `picocli.AutoComplete.GenerateCompletion` (command name `generate-completion`). The output is a **bash script that also works in zsh** (it self-enables `bashcompinit`). [V-run: 331 lines for the smoke tree]
- **No fish support in 4.7.7** (no occurrence of "fish" in `refs/picocli/src/main/java/picocli/AutoComplete.java`). Write `FishCompletion.generate(spec: CommandSpec): String` (~60 LOC) walking `spec.subcommands()`, `spec.options()` (`names()`, `description()`, `completionCandidates()`, `arity()`), emitting `complete -c bctl -n '__fish_seen_subcommand_from print' -l plate -d '…' -x -a '…'`.
- Expose as `bctl completion bash|zsh|fish` (gh/kubectl convention) rather than picocli's `generate-completion`; print install hints on stderr.
- Candidates are **static at generation time** (`completionCandidates = classOf[…]` is evaluated when the script is generated). For dynamic values (profile names, remote file names, AMS slots) add a hidden `bctl __complete <kind> [prefix]` command and post-process the generated script (or the fish generator) to call it. Profile names: read config only (fast, offline). Remote files: serve from a short-TTL cache file, never open a network connection from a completion hook. Dynamic completion is only pleasant with native-image startup.

### A3.8 Interactive REPL — `picocli-shell-jline3`

- `info.picocli:picocli-shell-jline3:4.7.7` is compiled against `org.jline:jline:3.29.0` [V-src `refs/picocli/dependencies.gradle:24`] and pulls that **bundle jar transitively**, which duplicates the classes of glyphora's split 4.4.5 jars. **Exclude it** and add `org.jline:jline-reader:4.4.5`, `jline-console:4.4.5`, `jline-builtins:4.4.5` (same version as glyphora's `jline-terminal`).
- With that exclusion, on JLine 4.4.5 [V-run `picotest2/repl.scala`]: `new PicocliCommands(cmd)`, `new SystemRegistryImpl(parser, terminal, () => workDir, null)`, `sys.setCommandRegistries(pc)`, `sys.execute("light off")` ran the command and `sys.completer()` returned `[exit, help, light]` for prefix `li`. Smoke-level only: widgets (`TailTipWidgets`), history, and Ctrl-C handling were not exercised — UNVERIFIED on JLine 4.
- Native-image: jline-reader/console need the JLine reachability metadata (present in the GraalVM metadata repo for `jline-reader`, `jline-console`, `jline-terminal`, `jline-terminal-jni`, `jline-native` — directory listing verified, content/versions not).
- State hygiene: picocli reuses command instances across REPL lines; annotated options are reset per parse, programmatic setters only if they honour `null` (§A3.2).
- **Positioning**: the REPL is a v1 item. The TUI's command palette (glyphora ships a fuzzy command palette) can feed the *same* picocli tree (`cmd.execute(tokens*)` on a worker, output captured via `cmd.setOut/​setErr(PrintWriter)`), which gives 90% of the REPL value inside the TUI with zero extra dependencies. Consider doing that first.

### A3.9 Native-image: `picocli-codegen` does not see Scala

`picocli-codegen`'s annotation processor is a `javac` processor; Scala sources never pass through it. Options, in order of practicality:

1. **Run the generator as a build step against compiled classes (recommended).** `picocli.codegen.aot.graalvm.ReflectionConfigGenerator` has a `main` [V-src `refs/picocli/picocli-codegen/src/main/java/picocli/codegen/aot/graalvm/ReflectionConfigGenerator.java:133`] taking fully-qualified command class names (`arity = "1..*"`, line 105), `-o <file>`, `-c/--factory <IFactory class>`. It instantiates the commands, walks the resulting `CommandSpec` (subcommands, mixins, arg groups, converters, field/method bindings), so it is language-agnostic. Siblings in the same package: `ResourceConfigGenerator` (resource bundles), `DynamicProxyConfigGenerator` (interface-style commands — we use none), `JniConfigGenerator`.
   Mill task sketch (UNVERIFIED against Mill 1.1.9 API details — adapt):
   ```scala
   def picocliReflectConfig = Task {
     val out = Task.dest / "META-INF" / "native-image" / "io.worxbend" / "bctl" / "reflect-config.json"
     os.proc("java", "-cp", (runClasspath().map(_.path) ++ codegenCp().map(_.path)).mkString(":"),
       "picocli.codegen.aot.graalvm.ReflectionConfigGenerator", "-o", out, "io.worxbend.bctl.cli.Root").call()
     PathRef(Task.dest)
   }
   // add picocliReflectConfig() to the native module's resources; codegenCp resolves mvn"info.picocli:picocli-codegen:4.7.7"
   ```
   Caveats: commands must be constructible with the default factory (or pass `-c`), i.e. the `AppContext` must be lazily resolved, not a constructor requirement — or provide a generator-time factory that passes a stub. The file is the legacy `reflect-config.json` format; GraalVM 25 still reads legacy files alongside `reachability-metadata.json` (UNVERIFIED for 25.x "Innovation" builds — confirm in the spike).
2. **Tracing agent**: run the test suite (which must touch every command, including `--help` for each) with `-agentlib:native-image-agent=config-merge-dir=…/META-INF/native-image/…`. Complete only to the extent tests are; good as a cross-check of option 1 and as the way to capture non-picocli reflection (Paho, commons-net).
3. **Programmatic API only** (`wrapWithoutInspection`, §A3.2): no command-class reflection at all. Residual picocli-internal reflection is `Class.forName("<constant>")` for optional built-in converters (`java.sql.*`, `java.time.*`, `java.nio.file.Path`) [V-src `CommandLine.java:13427-13444`, comment "#698 use direct calls … with constant Strings"] which native-image resolves statically; failures are caught and only disable that converter. The GraalVM reachability-metadata repo has an `info.picocli/picocli` entry (metadata-version 4.7.6, marked latest) [verified via `gh api` on the repo's `index.json`].
4. **Java command classes + annotation processor** in a mixed module: works (`javac` runs the processor) but splits the CLI across two languages. Not worth it.

Whichever is chosen: **CI must build the native binary and run `bctl --help`, every `<sub> --help`, `bctl completion bash`, and one parse-error case** — reflection gaps show up as missing options or `InitializationException` only at runtime.

Whether Mill's `NativeImageModule` consumes the GraalVM reachability-metadata repository automatically (as the Gradle/Maven Native Build Tools do) is **UNVERIFIED**; if not, vendor the needed JSON under `resources/META-INF/native-image/<group>/<artifact>/`.

### A3.10 Exit codes

picocli defaults [V-src `refs/picocli/src/main/java/picocli/CommandLine.java:1167-1175`]: `ExitCode.OK = 0`, `SOFTWARE = 1` (exception in command), `USAGE = 2` (parse error). Proposed table (document in `exitCodeList`, keep stable — scripts depend on it):

| Code | Meaning | Source |
|---|---|---|
| 0 | success (for `wait`: print finished OK) | |
| 1 | unexpected internal error | uncaught exception |
| 2 | usage error | picocli `ParameterException` |
| 3 | configuration/profile error (no profile, bad file, missing access code) | `CtlError.Config` |
| 4 | printer unreachable / connect or response timeout | `CtlError.Unreachable` |
| 5 | authentication rejected (wrong access code / serial) | `CtlError.Auth` |
| 6 | printer refused or wrong state (e.g. `pause` while idle, HMS error active) | `CtlError.Rejected` |
| 7 | confirmation required but not given (`--no-input` / no tty without `--yes`), or declined | `CtlError.NotConfirmed` |
| 8 | awaited job ended in failure/cancel (`wait`, `print start --wait`) | |
| 130 | interrupted (SIGINT) | shell convention |

Implementation: sealed `CtlError` ADT with `exitCode`; commands return `Either[CtlError, A]` internally (matches glyphora's `Either` style) and the boundary maps to an int. For exceptions: `cmd.setExitCodeExceptionMapper(IExitCodeExceptionMapper)` and `cmd.setExecutionExceptionHandler((ex, cl, pr) => …)` — print a one-line `error: …` in `cl.getColorScheme.errorText`, a hint line, stack trace only with `-v`; `cmd.setParameterExceptionHandler(...)` to print "error + short usage + `Try 'bctl <cmd> --help'`" instead of the full usage dump. Never call `System.exit` inside commands; only `Main` does `System.exit(cmd.execute(args*))`.

### A3.11 Testing commands

- Build the tree via one `Cli.build(ctx: AppContext): CommandLine` function. In tests pass a fake `AppContext` (in-memory `MqttPort`/`FtpsPort`, fixed clock, temp config dir).
- `val out = StringWriter(); cmd.setOut(PrintWriter(out)); cmd.setErr(PrintWriter(err)); val code = cmd.execute("temp", "set", "--bed", "60")`; assert `code`, `out.toString`, `err.toString`, and the payloads recorded by the fake port. Commands must write only through `spec.commandLine().getOut/getErr` (never `println`) for this to work.
- Force deterministic help: `cmd.setColorScheme(Help.defaultColorScheme(Ansi.OFF))`, `cmd.setUsageHelpWidth(100)`; golden-file every `--help`.
- Parse-only assertions: `cmd.parseArgs(args*)` → `ParseResult` (`hasSubcommand`, `matchedOptionValue`).
- Table-driven matrix test for the safety contract: every command flagged destructive must return 7 with `--no-input` and no `--yes`.
- Completion scripts: golden-file `AutoComplete.bash` output and the fish generator.
- TUI: glyphora `Pilot` + `HeadlessBackend` + `GoldenFrames`; fork one JVM per test class (copy `testForkGrouping` from `refs/glyphora/build.mill`).

## A4. MQTT client

Requirements from the printer side (details live in the protocol research docs): MQTT 3.1.1 over TLS on port 8883, username `bblp`, password `<ACCESS_CODE>`, printer certificate signed by a Bambu private CA with the serial as CN (so hostname verification against an IP always fails; trust must be custom), one `subscribe` to `device/<SERIAL>/report`, publishes to `device/<SERIAL>/request`, QoS 0/1, frequent small JSON messages, reconnect on Wi-Fi drops. The A1 mini accepts very few concurrent MQTT clients [V-src `refs/Sunwood-ai-labs_bambu-cli/README.md` troubleshooting section] — so the CLI must connect/disconnect quickly and cleanly.

| | HiveMQ MQTT Client 1.4.2 | Eclipse Paho mqttv3 1.2.5 | In-house MQTT 3.1.1 subset |
|---|---|---|---|
| Maintenance | Active (1.4.2 on 2026-11-03; toolchain moved to Java 25 in 1.3.17) [V via `gh api` releases] | Dead since 2020-07 [V-mvn] | Ours |
| Footprint | Netty 4.1.140 (buffer, codec, common, handler, transport, + codec-http, handler-proxy, native-epoll as runtime deps), RxJava 2.2.21, jctools 4.0.7, dagger 2.42 [V from POM] | Single jar, zero dependencies | ~400 LOC on `SSLSocket` |
| API | Blocking / async (`CompletableFuture`) / RxJava; `Mqtt3Client` | Callback (`MqttCallbackExtended`) + `IMqttToken`; own threads | Direct-style, virtual threads |
| TLS custom trust | `MqttClientSslConfig.builder().trustManagerFactory(tmf).hostnameVerifier((h, s) => true)` [K] | `MqttConnectOptions.setSocketFactory(sslContext.getSocketFactory)`, `setHttpsHostnameVerificationEnabled(false)` or `setSSLHostnameVerifier(...)` [K] | Full control (incl. SNI, pinning) |
| Reconnect | `.automaticReconnect().initialDelay(…).maxDelay(…)`, resubscribe handled [K] | `setAutomaticReconnect(true)`, `setMaxReconnectDelay(ms)`; must resubscribe in `connectComplete(reconnect, uri)`; historical reconnect/deadlock bugs never fixed [K] | Explicit loop with backoff + jitter |
| GraalVM native-image | No `META-INF/native-image` in the repo at v1.4.2 [V-src `refs/hivemq-mqtt-client`]; **no `com.hivemq` entry in the reachability-metadata repo** (404) [V]; a community PR adding reflect config (#578) was closed unmerged [V]. Netty and jctools entries exist but are old (`netty-handler` tested 4.1.80.Final, `jctools-core` tested 2.1.1 vs. the 4.0.7 used) [V]. Works under Quarkus via its extension [K] — standalone is hand-work, UNVERIFIED | **Reachability metadata exists** for `org.eclipse.paho.client.mqttv3` at 1.2.5, marked latest [V] (covers its JUL logger class loading, NLS resource bundles, `NetworkModuleFactory` ServiceLoader) — native build itself not run here, UNVERIFIED | Nothing to configure |
| JDK 25 | Netty 4.1 / jctools use `sun.misc.Unsafe`; JDK 24+ prints a terminal-deprecation warning to stderr on first use unless disabled (`-Dio.netty.noUnsafe=true`) or allowed (`--sun-misc-unsafe-memory-access=allow`) — whether 4.1.140 avoids it by default is UNVERIFIED. A stderr warning is a TUI-corrupting event | Plain sockets and `synchronized`; fine on 25 (JEP 491 removed virtual-thread pinning on monitors in JDK 24) [K] | Fine |
| Startup cost | Netty event loop + Dagger graph init; tens of ms on JVM (UNVERIFIED) | Negligible | Negligible |

**Recommendation: Paho mqttv3 1.2.5, strictly behind an own port**, so replacing it is a one-file change:

```scala
trait MqttPort extends AutoCloseable:
  def connect(): Either[CtlError, Unit]                       // blocking, bounded by timeout
  def subscribe(topic: String)(onMessage: Array[Byte] => Unit): Either[CtlError, Unit]
  def publish(topic: String, payload: Array[Byte], qos: Int = 0): Either[CtlError, Unit]
  def state: ConnectionState                                   // Disconnected | Connecting | Connected | Reconnecting(attempt, nextIn)
  def onStateChange(f: ConnectionState => Unit): Unit
```

Paho specifics to get right [K — standard Paho API; verify signatures against the jar when coding]:

- `new MqttAsyncClient("ssl://<PRINTER_IP>:8883", clientId, new MemoryPersistence())` — **pass `MemoryPersistence`**; the default `MqttDefaultFilePersistence` creates lock directories in the current working directory.
- `MqttConnectOptions`: `setUserName("bblp")`, `setPassword(code.toCharArray)`, `setCleanSession(true)`, `setKeepAliveInterval(30)`, `setConnectionTimeout(5)`, `setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1)`, `setAutomaticReconnect(true)` for the TUI only (CLI one-shots fail fast with exit 4), `setSocketFactory(...)`, `setHttpsHostnameVerificationEnabled(false)`.
- Unique client id per process (`bctl-<pid>-<rand>`); a duplicate id kicks the other session.
- `MqttCallbackExtended.connectComplete(reconnect, uri)`: (re)subscribe, then request a full status push; `connectionLost` → state change; `messageArrived` runs on Paho's callback thread — **do the merge there or hand off to one dedicated virtual thread; never block it and never touch Signals from it**.
- Paho logs through `java.util.logging`; call `LogManager.getLogManager.reset()` at startup and attach one JUL `Handler` forwarding to scribe (§A8).
- Authentication failure surfaces as `MqttException` with reason code 4/5 (`REASON_CODE_FAILED_AUTHENTICATION` / `REASON_CODE_NOT_AUTHORIZED`) → `CtlError.Auth` (exit 5).

TLS trust policy (independent of the client library): build an `SSLContext` from a `TrustManagerFactory` over a `KeyStore` containing the Bambu CA certificate(s) shipped as a classpath resource, and verify the peer certificate's subject CN equals the profile's `<SERIAL>` in place of hostname verification. Offer `tls.verify = ca | pin | insecure` per profile: `pin` = trust-on-first-use SHA-256 fingerprint stored in the profile; `insecure` = accept anything, loudly warned. Prior art overwhelmingly uses "insecure" (`InsecureSkipVerify: true` in `refs/tobiasbischoff_bambu-cli/internal/printer/mqtt.go:46` and `ftp.go:36`) — doing better is a cheap differentiator. Where to obtain the CA bundle is covered by the protocol/reference-project docs (UNVERIFIED here).

**Escalation path:** if Paho misbehaves (reconnect hangs, native-image trouble), implement `MqttPort` in-house: CONNECT/CONNACK, SUBSCRIBE/SUBACK, PUBLISH QoS 0 out, QoS 0/1 in (PUBACK), PINGREQ/PINGRESP, DISCONNECT, remaining-length varint; one reader virtual thread, one writer lock, one keep-alive timer. It is the option most in the spirit of glyphora's zero-reflection rule and the only one with nothing to configure for native-image. Test it against an embedded broker in CI. HiveMQ is the right choice only if the tool were JVM-only and needed MQTT 5 / backpressure — neither applies.

## A5. FTPS — Apache Commons Net 3.13.0

`mvn"commons-net:commons-net:3.13.0"` [V-mvn]. Printer side: **implicit** FTPS on port 990, user `bblp`, password `<ACCESS_CODE>` (the Go CLI names 990 as the FTPS port [V-src `refs/tobiasbischoff_bambu-cli/README.md`]).

```scala
val ftps = new org.apache.commons.net.ftp.FTPSClient(/* isImplicit = */ true, sslContext)
ftps.setConnectTimeout(5000); ftps.setDefaultTimeout(10000); ftps.setDataTimeout(java.time.Duration.ofSeconds(30))
ftps.connect("<PRINTER_IP>", 990)
ftps.login("bblp", "<ACCESS_CODE>")
ftps.execPBSZ(0); ftps.execPROT("P")          // encrypted data channel
ftps.enterLocalPassiveMode()
ftps.setFileType(org.apache.commons.net.ftp.FTP.BINARY_FILE_TYPE)
ftps.setCopyStreamListener(listener)          // progress → CLI progress bar / TUI gauge
ftps.storeFile("/model.gcode.3mf", in)        // also listFiles, retrieveFile, deleteFile
```

Known risk — **TLS session reuse on the data connection**: `bambulabs_api` subclasses Python's FTP client specifically to share the control-channel TLS session with the data socket ("with shared TLS session", `session=self.sock.session`) [V-src `refs/BambuTools_bambulabs_api/bambulabs_api/ftp_client.py:24-30`], which implies the printer's FTP server requires (or at least benefits from) session resumption. Commons Net does not do this out of the box; upstream issue/PR "FTPES with TLS Session Reuse … (need also BouncyCastle and a subclass)" (apache/commons-net #321) is still **open** [V via `gh api search/issues`]. The folk workaround (override `_prepareDataSocket_` and poke JSSE's internal session cache by reflection, plus `-Djdk.tls.useExtendedMasterSecret=false`) is hostile to JDK 25 strong encapsulation and to native-image. **This must be the first thing the transport spike tests against the real printer**: (a) plain Commons Net with a shared `SSLContext` (JSSE may resume on its own when host:port cache keys line up — they do not for the data port, hence the hack); (b) subclass + `SSLSocket` created from the same `SSLContext` with TLS 1.2 forced; (c) BouncyCastle JSSE (`bctls-jdk18on`) which exposes session APIs; (d) hand-rolled minimal implicit-FTPS client (USER/PASS/PBSZ/PROT/TYPE/PASV|EPSV/STOR/RETR/LIST/DELE/SIZE) on `SSLSocket` where we control `SSLSession` reuse directly. UNVERIFIED which is needed for A1 mini firmware.

Other notes: reachability metadata for `commons-net` exists but is ancient (metadata-version 3.1) [V]; Commons Net core FTP uses little reflection, so native-image is expected to work (UNVERIFIED). Wire `ProtocolCommandListener` to the log at debug level with the `PASS` argument redacted. One FTPS connection at a time; open per operation in the CLI, keep-alive (`NOOP`) only while the TUI file browser is open.

## A6. JSON

The printer's `push_status` report is a large, loosely-typed, firmware-dependent object, and P1/A1-class printers send **partial deltas** after an initial full push (details in the protocol docs). The core data structure is therefore "one mutable JSON tree per printer + deep-merge of each delta + typed read-only projections".

| Library | Model | Fit for partial-merge of loose reports | Native-image |
|---|---|---|---|
| **ujson 4.4.3** (`com.lihaoyi::ujson`) | Mutable AST (`ujson.Obj` over `LinkedHashMap`, `Arr`, `Num`, `Str`, `Bool`, `Null`); `ujson.read(bytes)`, `.obj.get("k")`, `ujson.write(v, indent = 2)` | Best: in-place deep merge is ~10 lines; raw passthrough for `--json`/`status --raw` is free | No reflection; metadata entry exists (4.4.0) [V]; owner's airgradient app already ships it natively |
| upickle 4.4.3 | Macro-derived `ReadWriter`s on top of ujson | Optional, for typed *command* payloads | Compile-time macros |
| jsoniter-scala 2.45.0 | Macro codecs straight to case classes, fastest, strict by default | Poor for merge (no AST unless paired with circe/own AST); great for fixed schemas | Compile-time; metadata exists [V] |
| circe 0.14.17 | Immutable AST + `deepMerge` built in, cats dependency | `deepMerge` exists, but immutable rebuild per message and a cats-core dependency for one function | Fine, heavier |
| zio-json 1.1.3 | Typed codecs + AST | Pulls ZIO; wrong ecosystem here | — |

**Recommendation: ujson for the report tree and all wire I/O; hand-written tolerant extractors into immutable case classes** (`PrinterSnapshot`, `AmsState`, `Temps`, `JobProgress`, `HmsEntry`) — no macro codecs needed in MVP.

Merge rules (implement once in `core`, property-test it):

```scala
def merge(into: ujson.Obj, delta: ujson.Obj): Unit =
  delta.value.foreach { (k, v) =>
    (into.value.get(k), v) match
      case (Some(a: ujson.Obj), b: ujson.Obj) => merge(a, b)   // objects merge recursively
      case _                                  => into.value(k) = v   // scalars AND arrays replace wholesale
  }
```

- Arrays replace, never merge element-wise (AMS tray arrays, HMS lists) — UNVERIFIED against real A1 mini traffic for the AMS `tray` array; capture fixtures early and pin behaviour with tests.
- Keep `lastFullPushAt`, `lastDeltaAt`, `sequence_id`; if no full snapshot yet, mark the projection `Partial` so the UI shows placeholders instead of zeros.
- Extractors return `Option` for every field and never throw; unknown fields are preserved in the tree (forward-compatible with new firmware) and visible via `status --raw`.
- After merge, project to an immutable snapshot and publish *that* (latest-wins, coalesced to ≤ ~10 Hz) to the UI thread; never share the mutable tree across threads.
- Store captured reports as JSONL fixtures (`bctl debug record`, redacting serial/IP/access code) — they double as `--replay` input for developing the TUI without a printer.

## A7. Configuration

Prior art uses JSON files in `~/.config/bambu/config.json` / `~/.bambu-cli/config.json` / `~/.bambu-mcp/printers.json` with the access code inline or in a side file [V-src READMEs under `refs/`].

**Format: HOCON, parsed with `com.typesafe:config:1.4.10`** (pure Java, zero dependencies, reachability metadata present [V]).

- Layering is the library's core feature: `flagsCfg.withFallback(envCfg).withFallback(projectCfg).withFallback(userCfg).withFallback(ConfigFactory.parseResources("reference.conf")).resolve()` — exactly the `flags > env > project > user > defaults` precedence the Go CLI documents [V-src `refs/tobiasbischoff_bambu-cli/README.md`].
- Comments, unquoted keys, durations (`timeout = 5s` → `getDuration`), optional env substitution (`access-code = ${?BCTL_ACCESS_CODE}`), `include`.
- Superset of JSON: a strict-JSON file is valid HOCON, so `bctl config export --json` round-trips.
- Read into hand-written case classes with explicit, path-qualified error messages (`ConfigException` carries origin file + line). Skip PureConfig: it works on Scala 3 (0.17.12) but its derivation adds little here and is one more native-image variable.
- Write-back (`bctl profile add`, `bctl config set`) via `cfg.withValue(path, ConfigValueFactory.fromAnyRef(v)).root().render(ConfigRenderOptions.defaults().setOriginComments(false).setJson(false))`. **This drops user comments and reorders keys** — accepted trade-off; to minimise damage keep machine-written state in a separate file from hand-edited settings.

Alternatives considered: **TOML** is the modern CLI convention, but the JVM libraries are weaker (`tomlj` 2.2.0 is read-only and drags ANTLR; `night-config` 3.9.0 writes but is reflection-flavoured; `com.indoorvivants:toml` 0.3.0 has had no release since 2025-02). **YAML** (`scala-yaml` 0.3.3 pure Scala; SnakeYAML) matches kubectl/gh but brings indentation footguns and no layering. `org.ekrich:sconfig` 2.2.0 is a pure-Scala HOCON port — drop-in fallback if Typesafe Config misbehaves under native-image.

Files (XDG; honour `BCTL_CONFIG_DIR`):

```
$XDG_CONFIG_HOME/bctl/config.conf        hand-edited: ui, defaults.<cmd>.<opt>, safety limits, keybindings, theme
$XDG_CONFIG_HOME/bctl/profiles.conf      machine-written: profiles.<name> { host, serial, model, tls { verify, fingerprint }, access-code-file }, current-profile
$XDG_CONFIG_HOME/bctl/secrets/<name>.code  access code, mode 0600, directory 0700 (refuse to read if group/world readable)
./.bctl.conf                             optional project overrides (default printer, print defaults)
$XDG_STATE_HOME/bctl/bctl.log            logs (rotated)
$XDG_STATE_HOME/bctl/history.jsonl       local job history (the A1 mini keeps none usable over LAN — UNVERIFIED)
$XDG_CACHE_HOME/bctl/                    file-list cache for completion, thumbnails
```

Secret resolution order: `--access-code-stdin` > `--access-code-file` > `BCTL_ACCESS_CODE` > profile `access-code-file` > optional `access-code-command = ["secret-tool", "lookup", "bctl", "<name>"]` (keyring via external command; no JNI keyring library). Always mask the code in `config view` and logs.

## A8. Logging that cannot corrupt the TUI

Facts: glyphora draws on the alternate screen via stdout; anything on **stderr or stdout** from another thread lands on top of the frame and is not repainted until those cells change [V-src `refs/glyphora/website/docs/async-and-timers.md`]. Sources of stray output in this stack: Paho (JUL → default `ConsoleHandler` on stderr at INFO+), JVM warnings (JEP 472 native access from JLine — hence `--enable-native-access=ALL-UNNAMED`; `sun.misc.Unsafe` warnings if Netty were used), picocli tracing (`-Dpicocli.trace`), uncaught exceptions on worker threads, `e.printStackTrace()` in libraries.

Plan:

1. **scribe 3.19.1** (`com.outr::scribe`, `com.outr::scribe-file`): programmatic configuration, compile-time macros for source positions, no config-file discovery, no reflection. At startup: `scribe.Logger.root.clearHandlers()`, add a rolling file writer to `$XDG_STATE_HOME/bctl/bctl.log` and an in-memory ring buffer handler (last ~500 records) that feeds a TUI "log" pane and `bctl debug logs`.
2. CLI mode: additionally a stderr handler at WARN (INFO with `-v`, DEBUG with `-vv`, TRACE protocol dump with `-vvv`), coloured only when stderr is a tty. **Data → stdout, diagnostics → stderr**, always.
3. TUI mode: **no console handler at all**, plus a safety net — before starting the runner, `System.setErr(new PrintStream(logFileStream, true))` (and restore on exit) so stray writes and JVM warnings go to the log file; install `Thread.setDefaultUncaughtExceptionHandler` that logs instead of printing; use glyphora's `AsyncErrorHandler.onRenderThread` (never `rethrow`).
4. JUL: `java.util.logging.LogManager.getLogManager.reset()` then one `Handler` forwarding records to scribe. If any dependency uses SLF4J, add `com.outr::scribe-slf4j2` rather than Logback.
5. Redaction at the handler: replace the access code and (optionally, `--redact`) serial/IP in every record; `davglass/bambu-cli` lists "redact logging personal info for easier screenshots" as a shipped feature [V-src `refs/davglass_bambu-cli/README.md`].
6. On abnormal exit, print "see log: <path>" after the terminal is restored.

Rejected: SLF4J 2.0.20 + Logback 1.6.10 — XML/Joran configuration, larger native-image surface, nothing gained for a single-process CLI.

## A9. Packaging: native-image vs JVM, JDK 25

**GraalVM state (late 2026).** GraalVM for JDK 25 is the current line; since May 2026 it ships **monthly feature releases 25.1, 25.2, …** (CE GitHub tags `graal-25.2.4` 2026-07-28 … `graal-25.6.5.1` 2026-11-24, the latter based on JDK 25.0.5.1) [V via `gh api repos/graalvm/graalvm-ce-builds/releases`; release notes https://www.graalvm.org/release-notes/25.6/]. The GraalVM team announced there are no plans for GraalVM releases for JDK 26/27/28 ("Detaching GraalVM from the Java Ecosystem Train", "Accelerating the GraalVM Release Train"); Oracle's release calendar pages still list a 26 line — conflicting, **UNVERIFIED**; treat **JDK 25 as the native-image target for the foreseeable future**. glyphora pins `graalvm-community:25.0.2` in Mill; whether Mill/coursier's JVM index can resolve the newer `25.x` innovation builds by that naming is UNVERIFIED — start with glyphora's pin, bump together with glyphora.

**Measured here [V-run]** (JVM only; no GraalVM installed on this machine). Workload = `picotest/smoke.scala`: build a 5-command picocli tree ~13 times, 11 parses, bash completion generation, one usage render; classpath = app jar + scala3-library + scala-library 3.9.0 + picocli; mean of 10 runs:

| Mode | Wall time |
|---|---|
| `java -cp …` (default CDS) | ~240 ms |
| `java -Xshare:off -cp …` | ~276 ms |
| `java -XX:AOTCache=app.aot -cp …` (JDK 25 AOT cache, JEP 483/514/515) | **~152 ms** |
| `java H.java` hello-world source launcher, for scale | ~265 ms |

AOT cache creation is one command on JDK 25: `java -XX:AOTCacheOutput=app.aot -cp <jars> Main <training args>` (cache file was 19.8 MB). It requires a jar-only classpath (a class *directory* on the classpath silently produced no cache in the first attempt) and the identical classpath/JDK build at run time.

**Expectations for the native binary** (from general GraalVM experience, not measured here — UNVERIFIED; measure in the spike): start-to-`--help` in roughly 5–20 ms, 15–35 MB binary for Scala stdlib + picocli + JLine + glyphora + TLS (`-Os` helps), RSS 20–50 MB, peak throughput lower than C2 (irrelevant here). The JVM numbers above (150–250 ms before any network I/O, and a real app with config + TLS init will be higher) are acceptable for one-shot commands but poor for shell-completion hooks and prompt segments — **native-image is the primary distribution**.

Native-image checklist for this stack:

- Options: `--no-fallback`, `--enable-native-access=ALL-UNNAMED`, `-march=compatibility`, `-Os` (as glyphora docs); TLS/crypto is supported out of the box in native-image; custom truststore loaded from a classpath resource needs `-H:IncludeResources=…` or a `resource-config.json` entry; charset/locale defaults are fine for UTF-8.
- Reflection consumers: picocli (generated config, §A3.9), Paho (metadata repo entry), Typesafe Config (metadata repo entry), commons-net (expected none), scribe/ujson/glyphora (none).
- CI: build native on every push, run the `--help` matrix + a loopback integration test (embedded MQTT broker + local FTPS server) against the **binary**, not just the JVM.

Alternatives, ranked:

1. **Fat jar + launcher script + AOT cache** generated at install time (`bctl self aot-train` or in the package post-install): ~150 ms starts, needs a JDK 25 on the machine. Good developer/fallback path and the only option on platforms without a GraalVM build (glyphora notes macOS x64 CE builds stopped after 25.0.1).
2. **jlink + jpackage**: self-contained ~40–60 MB image with a trimmed runtime (`java.base`, `java.logging`, `jdk.crypto.ec`, `jdk.unsupported` as needed); same startup as the JVM; can bundle the AOT cache. Useful for a `.deb`/`.pkg` without native-image.
3. **Leyden beyond JDK 25**: JDK 26 adds JEP 516 (AOT object caching with any GC); AOT *code* compilation is still a draft JEP. Promising, but it will not reach native-image startup in 2026–27; not a reason to wait.
4. AppCDS alone (`-XX:ArchiveClassesAtExit`): superseded by the AOT cache on JDK 25.

## A10. Day-0 spike list (risk burn-down, in order)

1. Mill skeleton copying `refs/airgradient-tui-scala/build.mill`; `bctl --help` as a native binary with annotation-based picocli + generated reflect-config (decides §A3.9 option 1 vs 3).
2. Paho in native-image: connect to a local Mosquitto with TLS + custom trust; then (with the owner's go-ahead, against the real printer) connect, subscribe, receive a full push. Check for any stderr noise.
3. FTPS against the real printer: list + small upload with plain Commons Net; resolve the session-reuse question (§A5).
4. glyphora `Console.print` table for `bctl status` + `TuiApp` hello with a Signal fed from a fake `MqttPort` via `RenderThread.capture()`.
5. picocli-shell-jline3 on JLine 4.4.5 inside native-image (only if the REPL stays in scope).

---

# PART B — Prior art

## B1. Bambu-specific tools surveyed

GitHub search (2026-12-25, `gh search repos`) for "bambu tui", "bambulab tui", "bambu ratatui/bubbletea/textual", "bambu terminal dashboard" returned **no dedicated TUI project** — the niche is open. Closest: `The-Geek-Tech-Workshop/bambu-cli`'s `monitor` (Rich-based live view).

| Project | Lang | Notes (clone under `refs/`) |
|---|---|---|
| `tobiasbischoff/bambu-cli` (28★, @`bba9349`) | Go | Best-designed CLI of the set; LAN-only MQTT/FTPS/camera; Homebrew tap. Reference for flags, confirmation, config precedence |
| `davglass/bambu-cli` (96★, @`d02dc27`) | JS | Multi-printer tables; declared **unusable** by its author since Bambu's auth changes (relied on cloud login for discovery) — lesson: never depend on the cloud |
| `The-Geek-Tech-Workshop/bambu-cli` (@`74c733e`) | Python | `add-local` (SSDP), `print` with live keys (`p` pause, `r` resume, `c` cancel, `q` quit without affecting the job), `3mf` inspect, multi-printer `monitor`; deps: paho-mqtt, rich, enlighten, ssdp |
| `Sunwood-ai-labs/bambu-cli` (@`f5bdd94`) | Python | **Verified on A1 mini**; slice (Bambu Studio CLI) → upload → print pipeline; `ams` reads AMS Lite slots; `--json`; documents the A1 mini MQTT connection-limit pitfall |
| `BambuTools/bambulabs_api` (@`c34af6d`) | Python lib | De-facto API surface list (below); FTPS with shared TLS session |
| `griches/bambu-mcp` (70★, @`ca6db60`) | TS (MCP) | Fleet tools; tested on A1 Mini; temp limits + G-code blocklist |
| `schwarztim/bambu-mcp` (27★, @`c8be014`) | TS (MCP) | 25 tools; `confirmDangerousAction` gate; G-code blocklist; documents the Jan-2025 firmware authorization change and Developer Mode |
| `synman/bambu-mcp`, `Eyalm321/bambu-mcp`, `JohnnyTheTank/bambulab-mcp-v2` | Py/TS | Active Dec 2026; LAN-mode MQTT+FTPS; not read in depth |
| ha-bambulab (Home Assistant), OrcaSlicer/Bambu Studio "Device" tab, Bambu Handy | — | From knowledge [K], not re-read this session |

**Operational prerequisite repeated by every 2026 project**: the printer must be in **LAN Only Mode with Developer Mode enabled** for third-party MQTT control commands to be accepted on current firmware; enabling it disables cloud/Handy features [V-src `refs/griches_bambu-mcp/README.md`, `refs/Sunwood-ai-labs_bambu-cli/README.md`, `refs/schwarztim_bambu-mcp/README.md`]. `bctl doctor` should detect and explain this (exact detection signal: see protocol docs; UNVERIFIED here).

### B1.1 Command surface users expect

Union of `tobiasbischoff/bambu-cli` commands [V-src `refs/tobiasbischoff_bambu-cli/cmd/bambu-cli/main.go:87-119`], `bambulabs_api.Printer` methods [V-src `refs/BambuTools_bambulabs_api/bambulabs_api/client.py`] and the MCP tool lists:

| Area | Go CLI | bambulabs_api | MCP servers |
|---|---|---|---|
| Status | `status`, `watch [--interval N] [--refresh]`, `temps get` | `get_state`, `get_current_state`, `get_percentage`, `get_time`, `current_layer_num`, `total_layer_num`, `get_file_name`, `subtask_name`, `gcode_file`, `print_type`, `print_error_code`, `wifi_signal`, `nozzle_type`, `nozzle_diameter`, `mqtt_dump` | `get_status`, `get_version` |
| Job | `print start <file> [--plate N] [--no-upload] [--no-ams] [--ams-mapping 0,1] [--skip-objects ids] [--flow-calibration] [--remote-name]`, `print pause/resume/stop` | `start_print`, `pause_print`, `resume_print`, `stop_print`, `skip_objects`, `get_skipped_objects` | `start_print` (auto-detects plate in multi-plate 3MF), `pause_print`, `resume_print`, `stop_print`, `skip_objects` |
| Speed | — | `get_print_speed`, `set_print_speed` | `set_speed` silent/standard/sport/ludicrous or % |
| Temps | `temps set --bed --nozzle --chamber` | `set_bed_temperature`, `set_nozzle_temperature`, `get_*_temperature` | `set_temperature` (limits) |
| Fans | `fans --part --aux --chamber` (0-255 or 0-1) | `set_part_fan_speed`, `set_aux_fan_speed`, `set_chamber_fan_speed` | — |
| Light | `light on/off` | `turn_light_on/off`, `get_light_state` | `set_light` |
| Motion | `home`, `move z --height` | `home_printer`, `move_z_axis` | — |
| Filament/AMS | `ams …` | `load_filament_spool`, `unload_filament_spool`, `retry_filament_action`, `set_filament_printer`, `vt_tray`, `ams_hub` | change tray, unload |
| Calibration | `calibrate [--no-bed-level] [--no-motor-noise] [--no-vibration]` | `calibrate_printer`, `set_auto_step_recovery` | — |
| Files | `files list [--dir]`, `upload [--as]`, `download [--out file\|-]`, `delete` | `upload_file`, `delete_file` | `list_files`, `upload_file`, `download_file`, `delete_file` |
| Camera | `camera snapshot [--out file\|-]` (port 6000) | `get_camera_frame`, `get_camera_image` | record/timelapse toggles |
| Raw | `gcode <line…> [--stdin] [--no-check]` | `gcode` | `send_gcode` (blocklist) |
| System | `reboot`, `doctor` (TCP-dials mqtt/ftp/camera ports, prints `name: ok\|failed` [V-src main.go:1308-1324]), `config list/get/set/remove` | `reboot`, `connect`, `disconnect` | `add_printer`, `remove_printer`, `list_printers`, `reconnect_printer` |
| Offline | — | — | Geek-Tech `3mf <file>`: model, nozzle, filament type/grams, print time |

A1-mini-specific filtering: no chamber temperature sensor/heater and no chamber fan control, no LiDAR, AMS **Lite** (4 slots) rather than AMS — hide or reject inapplicable commands per `profile.model` instead of sending no-ops (capability matrix lives in the protocol docs; UNVERIFIED here).

### B1.2 Output conventions seen

- Go CLI global flags [V-src main.go:133-156]: `--json`, `--plain` (sorted `key=value` lines [V-src `refs/tobiasbischoff_bambu-cli/internal/output/output.go`]), `-q/--quiet`, `-v/--verbose`, `--no-color`, `--no-input`, `-f/--force`, `--confirm <token>`, `-n/--dry-run`, `--printer <profile>`, `--ip`, `--serial`, `--access-code-file`, `--access-code-stdin`, `--no-camera`, `--timeout`, `--config`. Exit codes: only 0 / 1 / 2 (usage) — no semantic codes.
- Binary safety: `download`/`snapshot` refuse to write binary to a tty ("refusing to write binary data to terminal; use --force or --out <file>") [V-src main.go:789, 867].
- `davglass`: aligned human tables with ✔ marks for FTP/MQTT reachability, a files table with a totals footer, `--filter`, partial-name / partial-id printer matching and command prefix shortcuts (`bambu-cli s`, `f`) [V-src README].
- `Sunwood`: `status --json` dumps the raw MQTT report; access code masked when config is printed.

### B1.3 Profiles / multi-printer

- Go CLI: named profiles in `~/.config/bambu/config.json`, `--default`, project file `./.bambu.json`, env `BAMBU_PROFILE` etc., precedence flags > env > project > user [V-src README].
- `griches`: "target a specific printer, all printers, or auto-select when only one is configured".
- `davglass`: partial name/id match.
- kubectl/gh analogue [K]: `kubectl config get-contexts | use-context | current-context`, `--context`; `gh auth switch`, `GH_HOST`.

### B1.4 Safety patterns

- Go CLI `RequireConfirmation` [V-src `refs/tobiasbischoff_bambu-cli/internal/ui/confirm.go:19-53`]: bypass with `--force`; or `--confirm=<action>` must equal the action word; if `--no-input` or not a tty → error "confirmation required: pass --force or --confirm=<action>"; otherwise prompt on **stderr** `Type "stop" to confirm:`. Applied to `stop`, `delete`, `gcode`, `calibrate`, `reboot` [V-src main.go:651, 816, 889, 990, 1131].
- G-code validation regex `^[GM]\d+` + parameter regex, skippable with `--no-check` [V-src `refs/tobiasbischoff_bambu-cli/internal/printer/gcode.go:6-7`].
- MCP servers: blocklist `M112` (e-stop), `M502` (factory reset), `M500`, `M501`, `M997` (firmware update), `M999` [V-src `refs/griches_bambu-mcp/src/tools/gcode.ts:5`, `refs/schwarztim_bambu-mcp/src/safety.ts:4`]; temperature caps `MAX_NOZZLE_TEMP = 300`, `MAX_BED_TEMP = 120` [V-src `refs/griches_bambu-mcp/src/tools/hardware.ts:12-13`] (generic caps — the A1 mini bed maximum is lower; take per-model limits from the protocol/hardware docs); explicit `confirmDangerousAction: true` parameter on state-changing tools [V-src `refs/schwarztim_bambu-mcp/src/write-protection.ts`].

### B1.5 Dashboards (features worth stealing) [K unless noted]

- **Bambu Studio / OrcaSlicer Device tab**: camera view; job card (thumbnail, name, layer n/N, %, remaining, pause/stop); temperature tiles with click-to-set (nozzle, bed); speed-level selector; lamp toggle; XY/Z jog pad + home; extruder load/unload; AMS slots with colour swatch, material, humidity/remaining indicators, per-slot edit; HMS (health) message list with error codes linking to the wiki; print options toggles; SD-card file browser; firmware/module versions; calibration launcher.
- **Bambu Handy**: job-finished / error push notifications, skip-object map, timelapse list, remote start from history.
- **ha-bambulab**: one sensor per datum — print stage (human-readable `stg_cur` names such as auto bed levelling, heatbed preheating, changing filament), start/end time, remaining time, current/total layer, speed profile, per-fan speeds, Wi-Fi signal, nozzle size/type, active AMS tray, per-tray colour/type/remaining, HMS errors, plus a cover-image entity; automations on "print finished/failed/paused".
- **The-Geek-Tech `monitor`** [V-src README]: several printers side by side, single-key pause/resume/cancel.

## B2. General CLI/TUI references [K]

- **clig.dev** (https://clig.dev): human-first output, machine output on request; stdout for data, stderr for messaging; `--json`, `--plain`, `-q`; `--no-input`; `NO_COLOR`, `TERM=dumb`, colour only on a tty; show progress for anything slow; confirm dangerous actions, `--force`/`--yes` for scripts, "type the name" for severe ones, `--dry-run`; respond within 100 ms; suggest the next command; errors rewritten for humans with a fix hint; config precedence flags > env > project > user > system; XDG dirs; never read secrets from flags.
- **gh**: grouped help ("CORE COMMANDS", "ADDITIONAL COMMANDS"), examples in every help, `--json fields` + `--jq` + `--template`, table output that drops colour/truncation and becomes TSV when piped, `gh completion -s bash|zsh|fish`, `gh alias set`, `gh extension`, `gh status`, exit codes 0/1/2/4 (4 = auth), `--web`.
- **kubectl**: noun/verb regularity, `-o json|yaml|wide|name|jsonpath=`, `-w/--watch`, `kubectl wait --for=condition=… --timeout=`, contexts, `--dry-run=client|server`, `kubectl explain`, plugin lookup `kubectl-<name>` on `PATH`.
- **k9s**: `:command` palette with aliases, `/` filter, `?` contextual key help, header with cluster info + key hints, breadcrumbs, skins (YAML themes), pulses overview, logs view with follow/wrap toggles, `ctrl-d` delete with confirm dialog, plugin hotkeys.
- **btop**: braille/block graphs with gradients, rounded boxes with titles embedded in borders, presets/layout toggles by number key, mouse support, theme files, adaptive layout by terminal size, smooth update interval control (`+`/`-`).
- **lazygit**: panel-per-concern with number-key focus, bottom line of context-sensitive keys, `?` full keymap, confirmation popups naming exactly what will happen, undo, command log panel showing the underlying git commands (teaches the CLI), custom commands in config.
- **Others worth a look**: `nvtop`/`bottom` (sparklines for temperatures), `oha`/`trippy` (animated latency charts), `glow`/`gum` (Charm visual polish), `docker` (`--format` Go templates), `systemctl` (status glyph + colour summary line), `fzf` (fuzzy pickers).

## B3. Synthesis for this tool

### B3.1 Proposed command tree

```
bctl                                   # no args: tty → TUI (or short status + hint; decide), non-tty → help, exit 2
bctl tui [--printer P] [--replay file.jsonl] [--theme T]
bctl status [--watch[=2s]] [-o table|wide|json|yaml|plain|raw] [--field path]    alias: st
bctl watch                              # line-oriented event stream (state changes, layer, HMS); --json → JSONL
bctl wait [--for finished|paused|idle|layer=N|percent=N|temp.bed=60] [--timeout 2h]   # exit 0 / 8 / 4
bctl print start <file|remote:path> [--plate N] [--ams-map 0,1,-1|--no-ams] [--bed-leveling/--no-…]
                 [--flow-cali] [--vibration-cali] [--timelapse] [--wait] [--dry-run] [-y]
bctl print pause | resume | stop [-y] | skip <object-id…> | objects
bctl speed [silent|standard|sport|ludicrous]          # no arg = show
bctl temp [show] | temp set (--nozzle | --bed) <°C> | temp off
bctl fan set (--part | --aux) <0-100%>
bctl light on|off|toggle
bctl move home [--axis xyz] | move jog --x/--y/--z <mm> [-y]
bctl filament | ams  list | load <slot|ext> | unload | set <slot> --type PLA --color #RRGGBB | retry
bctl files ls [path] [-l] | put <local> [remote] | get <remote> [-o file|-] | rm <remote…> [-y] | tree | df
bctl camera snapshot [-o file|-] | camera watch          # in-terminal preview = delight tier
bctl gcode <line…> | gcode -f file | gcode --stdin   [--unsafe] [-y]
bctl calibrate [--bed-level] [--vibration] [--motor-noise] [-y]
bctl hms [list] | hms explain <code>                     # health/error messages
bctl history [-n 20] [--json]                            # local job log
bctl 3mf inspect <file>                                  # offline: plates, filaments, time, thumbnails
bctl profile add [name] | ls | use <name> | show | rm | rename        # `bctl discover` feeds `profile add`
bctl discover [--timeout 5s]                             # passive SSDP listen (see protocol docs)
bctl doctor                                              # config, perms, DNS/TCP 8883/990/6000, TLS chain, auth, LAN/dev mode, clock
bctl config view | get <key> | set <key> <v> | edit | path
bctl completion bash|zsh|fish
bctl shell                                               # REPL (v1)
bctl debug record [-o file.jsonl] | debug raw-publish <json> [--unsafe] | debug logs
bctl reboot [-y]            bctl version [--json]
```

Conventions: noun-first groups with verb subcommands (kubectl/gh style); a bare group prints its "show" view (`bctl temp`, `bctl speed`); aliases `st`, `ls`, `rm`; abbreviations enabled (`setAbbreviatedSubcommandsAllowed(true)`); every help has an `Examples:` footer.

### B3.2 Output contract

- `-o/--output table|wide|json|yaml|plain|raw` + `--json` shorthand. Human formats rendered with glyphora `Console.print` (same widgets/theme as the TUI). `json` = our **stable, documented, versioned** schema (`{"schemaVersion":1,…}` with normalized units and names); `raw` = the merged printer report untouched; `plain` = sorted `key=value` lines for `grep`/`cut`.
- **Not a tty ⇒ no colour, no spinners, no cursor movement, no truncation, no prompts**; tables degrade to tab-separated (gh behaviour).
- `--watch`: tty → redraw in place (a mini glyphora view, `q`/Ctrl-C to leave, exit 0); non-tty → one line (or one JSON object) per change = JSONL. `bctl watch` is the explicit event stream.
- `-q/--quiet`: only essential data (ids, paths) or nothing; errors still on stderr. `-v/-vv/-vvv`: diagnostics on stderr.
- Colour: `--color=auto|always|never`; honour `NO_COLOR`, `CLICOLOR_FORCE`/`FORCE_COLOR`, `TERM=dumb`; one decision shared by picocli `Ansi` and glyphora `ColorDepth`. Glyph fallback `--ascii` / `BCTL_ASCII=1` for fonts without box/braille glyphs.
- Progress (upload, `--wait`): progress bar on **stderr**, final result on stdout.
- Exit codes per §A3.10; `--timeout` on every networked command (default 5–10 s for one-shots).
- Mutating commands print what was sent and the printer's acknowledgement (or "sent, unconfirmed" on timeout — distinguish "command published" from "state observed"); `--wait-ack` default on.

### B3.3 Safety model

Three tiers, declared per command as data (so the test matrix in §A3.11 can enumerate them):

| Tier | Commands | Interactive tty | Non-interactive |
|---|---|---|---|
| safe | read-only, light, speed | run | run |
| caution | pause/resume, temps within limits, fan, load/unload, upload, jog, home, calibrate | run; `--dry-run` available; jog/home/calibrate ask y/N if a print is active | run |
| destructive | `print stop`, `print start` (heats and moves), `files rm`, `reboot`, raw `gcode`, `debug raw-publish`, temps above soft limit | confirmation dialog stating the consequence ("Stop 'benchy.3mf' at 63 %? This cannot be resumed.") — y/N for most, **type the job/file name** for stop/rm --all | require `-y/--yes`, else exit 7 with the exact flag to add |

Plus: state-aware pre-checks from the last snapshot (refuse `print start` while printing, `jog` while printing, `unload` while hot-end cold → exit 6 with reason, `--force` to override); per-model hard temperature/fan limits and configurable soft limits; G-code blocklist (`M112`, `M500`, `M501`, `M502`, `M997`, `M999`) unless `--unsafe`; `--dry-run` prints the exact topic + JSON payload without connecting; path-traversal-safe remote paths; refuse binary to a tty; in the TUI, destructive keys are never single lowercase letters adjacent to common ones (e.g. `S` + confirm dialog, not `s`).

### B3.4 Profiles / contexts

`bctl profile add` (interactive wizard with glyphora prompts, or fully flag-driven), `use`, `ls` (marks current with `*`, shows reachability ✔/✘ with `--check`), `show` (code masked), `rm`. Selection precedence: `-p/--printer` > `BCTL_PRINTER` > `./.bctl.conf` > `current-profile` > the only profile if exactly one. Unique-prefix matching of profile names. Design the data model for N printers from day one (the TUI gets a printer switcher later) even though MVP targets one A1 mini.

### B3.5 TUI features worth stealing

- **Layout (btop/k9s)**: header bar (profile, model, firmware, Wi-Fi bars, connection state with reconnect countdown, clock); job hero panel (name, big animated progress, layer n/N, elapsed/remaining/ETA wall-clock, stage name, speed profile); temperature panel with sparkline history + target markers and heating/cooling gradient; AMS Lite strip (4 slots as colour swatches with material and active-slot animation + external spool); fans/light toggles; HMS/alerts list; event log pane; footer of context-sensitive keys.
- **Interaction (k9s/lazygit)**: `:` or `Ctrl-P` fuzzy command palette backed by the same picocli tree (§A3.8); `?` keymap overlay; number keys focus panels; `/` filter in file browser; confirmation dialogs that restate the consequence; a "command log" pane showing the equivalent `bctl …` CLI line and the MQTT payload for every action (teaches scripting, doubles as a debugger).
- **Screens**: Dashboard, Files (SD browser with upload/print/delete, 3MF plate preview), Filament/AMS editor, Temperature chart (full-screen), Control (jog pad, home, extrude), HMS, Logs, Settings/Profiles.
- **Motion (glyphora effects/springs)**: eased progress and gauge transitions, shimmer on the active progress bar, spinner per stage, toast notifications (layer milestones, filament change, finished/failed), connection-lost dimming with a pulsing reconnect indicator, subtle nozzle-position/layer animation, completion celebration. All motion gated by `ui.motion = full|reduced|off` and auto-reduced over slow links/`TERM=dumb`.
- **Resilience**: stale-data indicator (age of last report), partial-snapshot placeholders, offline/replay mode (`--replay`), adaptive layout below 80×24, themes (dark/light/custom), desktop notification hook (`notify-send` via configured command) and terminal bell/OSC 9 on finish/failure.

## B4. Prioritized wishlist

**MVP (one A1 mini, LAN + Developer Mode)**

1. Profiles: `profile add/ls/use/show/rm`, secrets file 0600, env/flag overrides, `doctor`.
2. Transport core: MQTT connect with CA/pin trust, full-push request, delta merge, typed snapshot; clean fast disconnect.
3. `status` (table/json/raw/plain, `--watch`), `watch`, `wait` with semantic exit codes.
4. Job control: `print pause/resume/stop`, `speed`, `light`, `temp set`, with the tiered safety model, `--dry-run`, `-y`.
5. Files: `files ls/put/get/rm` over FTPS with progress; `print start <local file>` = upload + start (+ `--wait`).
6. TUI dashboard v0: header, job hero, temps with sparklines, AMS Lite strip, alerts, key footer, confirm dialogs, reconnect handling, `--replay`.
7. Output contract (colour/NO_COLOR/tty detection, stdout vs stderr), stable `--json` schema v1, exit-code table.
8. `completion bash|zsh|fish`, golden-tested help with grouped commands and examples, native binary in CI.
9. Logging to file with redaction; `debug record`.

**v1**

10. `ams/filament` list/load/unload/set; `fan`; `move home/jog`; `calibrate`; `gcode` with blocklist; `reboot`.
11. `hms list/explain` with a bundled code table; stage-name mapping.
12. `discover` (SSDP) feeding the `profile add` wizard; TOFU fingerprint pinning.
13. TUI screens: Files browser, AMS editor, full-screen temperature chart, Control pad, Logs, command palette driving the picocli tree, `?` overlay, command-log pane, themes.
14. `3mf inspect` (plates, filaments, estimates) and plate picker + AMS mapping dialog before `print start`; `print skip`/`objects`.
15. Local `history`; notifications hook on finish/fail; config defaults provider (`defaults.<cmd>.<opt>`), aliases/macros from config.
16. `shell` REPL (picocli-shell-jline3) if the palette does not already cover the need; dynamic completion for profiles and remote files.
17. Packaging: release binaries (linux x64/arm64, macOS arm64), Homebrew tap/AUR, JVM fallback jar with AOT-cache training.

**Delight**

18. Camera: `camera snapshot` and an in-terminal live preview (Kitty/iTerm2/Sixel graphics, half-block fallback) — A1-series camera transport differs from X1 RTSP; see protocol docs.
19. Motion polish: spring gauges, shimmer progress, stage-specific animations, finish celebration, animated gradient logo in `--help` on a tty.
20. Multi-printer fleet view and `--all`/`-p a,b` fan-out with a side-by-side monitor.
21. Shell prompt/status-bar segment (`bctl status -o plain --field percent` from a cached snapshot, < 10 ms), tmux/waybar snippets.
22. Filament accounting per spool from job history; ETA learning from past jobs.
23. `bctl print start --when idle|HH:MM` local queue; pause-at-layer helpers.
24. Plugin lookup `bctl-<name>` on `PATH` (kubectl style); MCP server mode reusing the same command core and safety tiers.
25. `debug replay`/simulator: fake printer broker for demos, screenshots (glyphora `Tape`/golden frames) and tests.

---

## Open questions

1. Annotation-based picocli + generated reflect-config vs. reflection-free `CommandSpec` DSL — is deviating from glyphora's "no reflect config" rule acceptable? (§A3.9)
2. Does plain Commons Net FTPS work against A1 mini firmware, or is data-channel TLS session reuse mandatory? (§A5)
3. Paho 1.2.5 under native-image on GraalVM 25, and its reconnect behaviour on Wi-Fi drops — good enough, or go in-house from the start? (§A4)
4. Source and exact contents of the Bambu CA bundle for `tls.verify = ca`; does the A1 mini cert CN equal the serial? (protocol docs)
5. Final binary name; behaviour of bare `bctl` on a tty (TUI vs. status + hint).
6. HOCON (recommended) vs TOML for the user-facing config — owner preference.
7. Does Mill's `NativeImageModule` pull GraalVM reachability metadata automatically, and can it resolve the 25.x "Innovation" GraalVM builds?
8. Is the REPL wanted at all if the TUI command palette executes the same command tree?

## Sources

- Maven Central metadata: `https://repo1.maven.org/maven2/<group path>/<artifact>/maven-metadata.xml` (all rows in §A2)
- picocli: https://github.com/remkop/picocli (tag v4.7.7), manual https://picocli.info/, completion https://picocli.info/autocomplete.html, GraalVM notes https://picocli.info/picocli-on-graalvm.html
- glyphora: https://github.com/worxbend/glyphora, docs https://worxbend.github.io/glyphora/
- HiveMQ MQTT client: https://github.com/hivemq/hivemq-mqtt-client (releases, PR #578)
- Eclipse Paho Java: https://github.com/eclipse-paho/paho.mqtt.java
- GraalVM reachability metadata: https://github.com/oracle/graalvm-reachability-metadata (`metadata/<group>/<artifact>/index.json`)
- Apache Commons Net: https://commons.apache.org/proper/commons-net/ , https://github.com/apache/commons-net/pull/321
- GraalVM: https://github.com/graalvm/graalvm-ce-builds/releases , https://www.graalvm.org/release-notes/25.6/ , https://medium.com/graalvm/accelerating-the-graalvm-release-train-26b0d7cff2ab , https://blogs.oracle.com/java/post/detaching-graalvm-from-the-java-ecosystem-train , https://www.graalvm.org/release-calendar/
- Leyden / AOT cache: https://openjdk.org/jeps/483 , https://openjdk.org/jeps/514 , https://openjdk.org/jeps/515 , https://openjdk.org/jeps/516 , https://inside.java/2026/01/09/run-aot-cache/
- Prior art: https://github.com/tobiasbischoff/bambu-cli , https://github.com/davglass/bambu-cli , https://github.com/The-Geek-Tech-Workshop/bambu-cli , https://github.com/Sunwood-ai-labs/bambu-cli , https://github.com/BambuTools/bambulabs_api , https://github.com/griches/bambu-mcp , https://github.com/schwarztim/bambu-mcp , https://github.com/greghesp/ha-bambulab , https://github.com/Doridian/OpenBambuAPI
- Design references: https://clig.dev , https://no-color.org , https://cli.github.com/manual/ , https://kubernetes.io/docs/reference/kubectl/ , https://k9scli.io , https://github.com/aristocratos/btop , https://github.com/jesseduffield/lazygit
