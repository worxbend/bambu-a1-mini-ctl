# 01 — Glyphora developer reference (for the bambu-a1-mini-ctl TUI)

> **History**, from before the code: Glyphora 0.20.0 as it was then. The tool is called `bambu` today.

Research date: 2026-12-25. Source of truth: a clone of `https://github.com/worxbend/glyphora` at
`main` = `eaf677bc85410463202cc35fb088a526b8c91da4` (2026-12-12, `git describe` = `v0.21.1-120-geaf677bc`).
All `path:line` references below are relative to that clone
(`$SCRATCH/refs/glyphora`), unless they start with `website/docs/`
(same clone; also published at https://worxbend.github.io/glyphora/).

Verification legend: **[SRC]** read in source, **[DOC]** read in the repo's own docs,
**[COMPILED]** compiled by me against the published `0.20.0` jars with `scala compile`
(Scala 3.9.0, JDK 25), **UNVERIFIED** = not checked, do not rely on it.

---

## 0. Facts that decide the project setup (read first)

| Fact | Value | Evidence |
|---|---|---|
| Language | **Scala 3 only** (context functions, `export`, extension methods, macros). Not usable from Java. | `dsl/src/main/scala/io/worxbend/tui/dsl/dsl.scala` |
| Scala version | `3.9.0`; published POM depends on `org.scala-lang:scala-library:3.9.0` | `build.mill:17`, Central POM of `tui-dsl_3:0.20.0` |
| Minimum JDK | **25** (`-release:25` in every module; class files reject older JVMs) | `build.mill:25-32`, README "Build from source" |
| Build tool upstream | Mill `1.1.9` (`.mill-version`), JVM pin `temurin:25` (`.mill-jvm-version`) | repo root |
| License | MIT | `LICENSE` |
| Group / artifacts | `com.worxbend` : `tui-core`, `tui-terminal`, `tui-widgets`, `tui-runtime`, `tui-macros`, `tui-dsl`, `tui-test` (all `_3`, one shared version) | `*/package.mill`, `build.mill:164` |
| Version in the repo | `publishVersion = "0.21.1"`; newest tag `v0.21.1` (2026-10-22) | `build.mill:164`, `git tag` |
| **Version actually on Maven Central** | **`0.20.0`** (also `0.19.0`, `0.18.3`). `0.21.0` and `0.21.1` return **404** on `repo1.maven.org`. | `maven-metadata.xml` checked 2026-12-25; `gh run list -w Publish` shows the `v0.21.0` and `v0.21.1` Publish runs **failed** |
| GitHub Releases | Latest GitHub *Release* object is `v0.13.0`; later versions exist only as tags. | `gh release list` |
| GitHub Packages | README says the libs are also on GitHub Packages (needs a classic PAT with `read:packages`). Which versions are there: UNVERIFIED. | README |
| Terminal backend | JLine `org.jline:jline-terminal:4.4.5` + `jline-terminal-jni:4.4.5` (not the `jline` bundle) | `terminal/package.mill:44-45` |
| Other runtime deps | none (no JSON, no HTTP, no logging framework) | POMs / `package.mill` files |
| Platforms | Linux verified. macOS / Windows / tmux / kitty etc. are "untested" cells in the FAQ table. Windows: "Unknown". | `website/docs/faq.md:36-120` |
| Stability | pre-1.0: patch releases keep APIs, **minor releases may break source**. Pin an exact version. | `website/docs/faq.md:170`, `CHANGELOG.md` |

### 0.1 Which version to build against — decision needed

- `0.20.0` — resolvable from Central today, already in this machine's coursier cache
  (`~/.cache/coursier/v1/https/repo1.maven.org/maven2/com/worxbend/tui-dsl_3/0.20.0`). Every API
  used in the examples of section 14 was **[COMPILED]** against it.
- `0.21.1` — tagged, not published. Fixes many 0.20.0 defects (focus, secret input, stdio/JUL
  capture, layout allocation; see `CHANGELOG.md` 0.21.0). Obtain via `./mill __.publishLocal` in a
  checkout of tag `v0.21.1` (installs to `~/.ivy2/local`), or by re-running the failed Publish
  workflow once the Sonatype/PGP secrets are fixed (the owner controls that repo).
- `main` (HEAD) — 120 commits past `v0.21.1`, still declares `0.21.1`. Contains unreleased API,
  e.g. `KeyBinding.unhinted` (`dsl/.../KeyBinding.scala:36`) which exists in **neither** 0.20.0 nor
  0.21.1. The upstream examples on `main` use it, so they do not compile unmodified against a release.

API differences 0.20.0 -> 0.21.x that matter to us (`website/docs/versioning.md`, "Migrating to 0.21.0"):
`ImageIoLoader` exists only from 0.21.0 (in 0.20.0 JPEG decoding is `ImageLoader.fromFile/fromBytes`);
framework keymap ids gain a `framework.` prefix; `SyntaxHighlighter.highlight(code, lexer = …)`;
several tuples became named records (`GridCell`, `Rgb`, `LexedLine`, `TextRange`).

Recommendation: start on `0.20.0` from Central so the build is reproducible with no local state; ask
the owner to publish `0.21.x` (or cut `0.22.0` from `main`) and bump then. Do not depend on a
`publishLocal` of HEAD under the version string `0.21.1` — it is indistinguishable from the tag.

### 0.2 Dependency snippets

```scala
// Mill (build.mill)
def scalaVersion = "3.9.0"
def mvnDeps = Seq(mvn"com.worxbend::tui-dsl:0.20.0")           // brings core, terminal, widgets, runtime, macros
object test extends ScalaTests with TestModule.ScalaTest { def mvnDeps = Seq(mvn"com.worxbend::tui-test:0.20.0", mvn"org.scalatest::scalatest:3.2.20") }
```
```scala
// sbt
scalaVersion := "3.9.0"
libraryDependencies += "com.worxbend" %% "tui-dsl" % "0.20.0"
libraryDependencies += "com.worxbend" %% "tui-test" % "0.20.0" % Test
```
```xml
<!-- Maven: explicit _3 suffix; needs a Scala 3.9.0-capable compiler plugin. Maven+Scala 3.9 toolchain: UNVERIFIED -->
<dependency><groupId>com.worxbend</groupId><artifactId>tui-dsl_3</artifactId><version>0.20.0</version></dependency>
```
JVM flag worth setting on every launch: `--enable-native-access=ALL-UNNAMED` (silences four JEP 472
warnings JLine's JNI loader prints on JDK 24+; `build.mill:107-111`, `examples/scala-cli/hello.scala:7`).

### 0.3 Consequences for picocli

- `TuiApp.main(args)` is **`final` and ignores `args`** (`dsl/.../TuiApp.scala:643-650`). So picocli
  must own `main`; the TUI is a plain class and a subcommand calls `new PrinterTui(deps).run()`
  (`final def run(): Either[RunnerError, Unit]`, `TuiApp.scala:693`). On `Left(error)` print
  `error.message` to stderr and return a non-zero exit code — that is exactly what the built-in `main` does.
- Declare the app as a **class** taking its dependencies as constructor parameters (client, config),
  not an `object`: state lives on the instance and is not reset between runs (README "Your first app").
- Non-TUI subcommands can still use Glyphora for output: `Console.print(view)` (styled, one-shot,
  pipe-safe, honours `NO_COLOR`/`FORCE_COLOR`), `Prompt.*` (inline questions, spinner task, progress
  loader) — sections 11 and 12. Caveat: under `import io.worxbend.tui.dsl.*` the name `Console` is
  Glyphora's, not `scala.Console`.
- Glyphora is zero-reflection for native-image; picocli is reflection-based and its annotation
  processor (`picocli-codegen`) does not run on Scala sources. Native-image for the combined binary
  therefore needs picocli reflect-config generated another way (tracing agent or the programmatic
  `CommandSpec` API). That is a picocli-side issue; flagged here because it breaks Glyphora's
  "no config needed" promise. UNVERIFIED which approach is least painful.

---

## 1. Modules and architecture

| Artifact | Package | Owns |
|---|---|---|
| `tui-core` | `io.worxbend.tui.core` | `Cell`, `Buffer`, `Rect`/`Size`/`Position`, `Style`/`Color`/`Modifiers`, `Constraint`/`Layout`/`Flex`/`GridLayout`, events (`Event`, `KeyEvent`, `KeyCode`, `MouseEvent`), `CharWidth`, `Text`/`Line`/`Span`, motion values (`Easing`, `Effect`, `Tween`, `Spring`, `Pattern`, `CellFilter`), `RgbaImage`, palettes (`core.palette.Tailwind`, Material) |
| `tui-terminal` | `io.worxbend.tui.terminal` | `Backend` trait, `JLine3Backend`, `HeadlessBackend`, ANSI diff encoder, `InputDecoder`, `ColorDepth`, `TerminalCapabilities`, kitty graphics / iTerm2 image encoders, `MouseCaptureMode` |
| `tui-widgets` | `io.worxbend.tui.widgets` | 50+ backend-independent `Widget`s rendering into a `Buffer` (no dependency on terminal or signals) |
| `tui-runtime` | `io.worxbend.tui.runtime` | `Signal`/`Computed`/`Derived`/`Store`, `ReactiveScope`, `RenderThread`, `TerminalRunner`, `RunnerConfig`, `Async`, `TaskScope`, `Timer`/`Stopwatch`, `LogRing`, `JulBridge`, `Persisted`, `NonInteractivePolicy`, `FrameTiming`, asciicast recorder |
| `tui-macros` | `io.worxbend.tui.macros` | compile-time `deriveForm`, `Codec`, `Pretty` (no deps) |
| `tui-dsl` | `io.worxbend.tui.dsl` | `Element` tree + factories, `TuiApp`, `ElementHost`, focus/mouse routing, `Theme`, chrome (`scaffold`…), `Screen` stack, toasts, command palette, `Console` (print mode), `Prompt`, hooks (`useSignal`, `useEffect`, `useTask`), `AnimationClock` |
| `tui-test` | `io.worxbend.tui.testsupport` | `Pilot`, `BufferAssertions`, `GoldenFrames`, `ManualClock`, `Tape` |

One import gives the whole application vocabulary: `import io.worxbend.tui.dsl.*` (it re-exports the
needed core/runtime/terminal/widget names — the export lists are in `dsl/.../dsl.scala`).

Frame pipeline (README "One render pipeline"): input -> focus/event routing -> `view` re-evaluated when
a tracked signal invalidated it -> widgets render into a `Buffer` -> effects post-process the buffer ->
diff against previous frame -> minimal ANSI written (synchronised output mode 2026 when available).
Rule: *no widget depends on a terminal, no backend knows about signals*.

---

## 2. Application model and lifecycle

Not Elm/TEA. It is **signals + a pure `view` function** (closer to SolidJS/Compose):

```scala
trait TuiApp:                                            // dsl/.../TuiApp.scala:66
  def view(using ReactiveScope, Theme): Element          // required; re-run when a signal it read changes
  def config: RunnerConfig        = RunnerConfig()       // tick rate, mouse, stdio capture, viewport, …
  def theme: Theme                = Theme.auto           // follows terminal light/dark; override to pin
  def bindings: KeyBindings       = KeyBindings.empty    // app-wide commands
  def splash: Option[SplashScreen] = None
  def onStart(): Unit = ()        // render thread, terminal ready, before first frame: start subscriptions/timers HERE
  def onStop(): Unit  = ()        // every exit path (quit, Ctrl+C, backend failure, handler threw): cancel/close HERE
  def onTick(): Unit  = ()        // only if config.tickRate is set
  def onResize(size: Size): Unit = ()
  def onTerminalFocus(focused: Boolean): Unit = ()
  def onInterrupt(): Boolean = false  // return true to swallow Ctrl+C
  final def run(): Either[RunnerError, Unit]
  final def runWith(backend: Backend, nanoTime: () => Long = () => System.nanoTime()): Either[RunnerError, Unit]
```

Protected services available inside the app class (`TuiApp.scala:326-686`): `quit()`,
`requestRedraw()`, `notify(msg, level, duration)`, `dismissToasts()`, `pushScreen/popScreen/replaceScreen/resetScreens`,
`screenDepth` / `screenDepthNow` / `screenLabels` / `currentScreen`, `activeBindings`,
`runEffect(effect)` / `runEffect(key, effect)` / `runEffect(key, effect, scope = elementKey)`,
`openPalette()/closePalette()`, `focusTo(key)`, `clearFocus()`, `focusedKey`, `copyToClipboard(text)` (OSC 52),
`suspend { … }` (hand the terminal to a child process), `printAbove(lines*)`, `insertBefore(h)(widget)`,
`terminalSize`, `breakpoint`, `colorScheme`, `taskbarProgress(Reactive[Option[Double]])`,
`taskbarState(Reactive[TaskbarState])`, `notifyDesktop(title, body)`, `keyMode`.
Overridable seams: `colorDepth`, `createBackend()`, `printTarget`, `debugLayout`, `spatialNavigation`,
`whichKey`, `inspector`, `frameworkKeys`, `messages` (i18n of built-in labels), `sequenceTimeout`.

The same services as a value for helpers in other files: `(using AppServices)` (extends
`Notifications`); the app publishes `given AppServices`. `AppServices.NoOp` for tests
(`website/docs/app-shell.md:765-857`).

Teardown order (`app-shell.md:1349-1392`): detach services + cancel ambient ticker -> screens'
`onLeave` (innermost first) -> app `onStop` -> scope disposal -> queue closure -> backend close
(terminal restored). Framework-reserved keys by default: `Tab`/`Shift+Tab` focus, `Ctrl+P` command
palette, `Ctrl+C` quit, `Esc` closes dismissible modals.

### RunnerConfig (`runtime/.../RunnerConfig.scala:241-252`)

```scala
RunnerConfig(
  tickRate: Option[FiniteDuration] = None,          // drives onTick + smooth animation
  mouse: MouseCaptureMode = MouseCaptureMode.Off,   // Off | Buttons | AllMotion
  onTaskError: Option[RenderTaskErrorHandler] = None,
  onFrame: Option[CompletedFrame => Unit] = None,
  viewport: Viewport = Viewport.Fullscreen,          // or Viewport.Inline(height): no alt screen, stays in scrollback
  keyEventTypes: Boolean = false,                    // key release events (kitty protocol)
  onFrameTiming: Option[FrameTiming => Unit] = None,
  captureStdio: Option[CaptureStdio] = None,         // unset => TuiApp default "print above the UI"
  recording: Option[Path] = None,                    // asciicast of the run
  nonInteractive: NonInteractivePolicy = NonInteractivePolicy.Fail,
)
```
Prefer the binary-stable builder form: `RunnerConfig.Default.withTickRate(50.millis).withMouseCapture.withCaptureStdio(…)`.

### Run loop

Single render thread per runner. Each turn: drain a bounded FIFO batch of queued callbacks
(`TurnBudget = 256`, `runtime/.../RenderThread.scala:18`), read input, fire tick if due, re-run
`view` only if invalidated, paint, diff, write. With no `tickRate`, the loop wakes at roughly 10 Hz
only while something on screen asked for animation frames (section 8); a static screen costs nothing.

---

## 3. State: Signal / Computed / Store

`website/docs/state-and-signals.md`, `runtime/.../Reactive.scala`, `Store.scala`.

| API | Notes |
|---|---|
| `Signal(initial)` | `.get` (tracked; only inside `view`/`Computed`), `.peek` (untracked, any thread, volatile), `.set(v)`, `.update(f)` |
| `Computed { … }` | cached derivation; create as a **field**, never inside `view` (leaks a subscription per frame) |
| `signal.map(f)` | `Derived[B]`, uncached, safe to create inline |
| `Store(initial, history = n)` | Elm-ish: `dispatch(s => s.copy(…))`, `select(f)`, `undo()/redo()` |
| `persisted(path, initial)` | `Signal` backed by a file (derived `Codec`, atomic rename, coalesced off-thread writes) — good for prefs: last printer, theme |
| `signal.animateTo(target, duration, easing)` | tween a `Signal[Double]`/`Signal[Int]`, returns `Cancelable` |
| `given SignalEquality[A]` | custom "unchanged" test per type |

Hard rules:
1. **`Signal.set/update` only on the render thread** once a runner is active; off-thread throws
   `IllegalStateException` (`RenderThread.checkRenderThread`, `RenderThread.scala:256`). Safe places:
   key/mouse handlers, `KeyBindings` actions, `onStart/onTick/onResize/onStop`, `Async` continuations.
2. Setting an **equal** value (`==`) notifies nobody. Keep immutable values (`Vector`, case classes)
   in signals; mutate-in-place + set same reference = no repaint.
3. Widget state objects (`ListState`, `TextInputState`, `DataTableState`, `LogState`, `ScrollViewState`,
   `ProgressTask`, …) are **caller-owned**, created outside `view` (fields), render-thread-only, and
   `Versioned`: mutating one that was painted schedules a redraw without a signal.
4. A plain field read by `view`, or a `LogRing` filled off-thread, needs `requestRedraw()`.
5. One reactive graph belongs to one runner; do not share signals between two live runners.

Component-local state for reusable view helpers: `useSignal(initial)`, `useState(create)`,
`useEffect(deps*)(start: => Cancelable)`, `useTask(deps*)(work): Loadable[A]`, `useMemo`, `useArea()`,
`each(items)(keyOf)(render)`, `memo(deps*)(subtree)`, `keyed(key)(body)`
(`dsl/.../Hooks.scala:48-111`, `ViewState.scala:497-531`, `website/docs/component-state.md`).
Hook rule: same calls in the same order every frame; use `each` in loops.

---

## 4. Layout

`website/docs/layout-and-style.md`.

Containers: `row(children*)`, `column(children*)`, `panel(title)(children*)`,
`grid(cols: Seq[Constraint], rows: Seq[Constraint], gap = 0)(children*)` (children: `.at(row, col)`,
`.span(rows, cols)`, or `.area("name")` + grid `.areas("top top", "main side")`),
`flow(gap = 1, rowGap = 0)(children*)`, `dock(top, bottom, left, right)(center)`,
`layers(base, overlays*)`, `positioned(dx, dy, w, h)(content)`, `portal(dx, dy, w, h)(content)`
(escapes parent clipping), `scrollView(content, state)`, `splitPane(first, second, splitPercent: Signal[Int], axis)`,
`tabbedContent("A" -> pageA, …)(selected: Signal[Int])`, `collapsible(title, expanded)(body)`,
`centered(w, h)(content)`, `place(…)`, `sidebarLayout(pane, main, paneWidth)`, `masterDetail(master, detail, masterWidth)`,
`container(children*)(place, chrome, measure)` (custom placement), `responsive { size => … }` /
`responsive.local` (container queries; `website/docs/responsive.md`), `spacer`, `spacer(n)`, `rule(label, borderType)`, `clear(style)`.

Sizing extensions on any element (`dsl.scala`, `Constraint` enum at `core/.../Constraint.scala:20-28`):

| Call | Constraint |
|---|---|
| `.length(n)` | `Length(n)` — along the **parent's axis** (width in a row, height in a column) |
| `.rows(n)` | n rows tall regardless of axis (use for raw widgets) |
| `.percent(p)`, `.ratio(a, b)` | share of the axis |
| `.fill`, `.fill(weight)` | share of the leftover |
| `.auto` | measured content size |
| `.minSize(n)`, `.maxSize(n)` | bounds; compose with `.fill` -> `Bounded` |
| `.alignSelf(CrossAlign.…)`, container `.alignItems(…)` | cross-axis alignment |
| container `.gap(n)`, `.center`, `.spaceBetween`, `.spaceAround`, `.spaceEvenly`, `.flexEnd` | main-axis distribution |

Decorators on any element: `.border()`, `.border(BorderType.Rounded, style)`, `.padding(1)`,
`.padding(rows, cols)`, `.background(style)`, `.shadow`, `.clip`. Panels: `.rounded`, `.doubleBorder`,
`.thick`, `.borderType(t)`, `.frameStyle(f)`, `.titleStyle(f)`, `.titleBottom(text)`, `.header(el)`, `.footer(el)`,
side selection via `Borders`.

Gotchas (`layout-and-style.md:1305-1321`): borders eat cells (a 3-row panel has 1 inner row); a
`.fill` child is "unmeasurable", so a `scrollView` over content containing `.fill` cannot scroll — give
sections explicit `.length` (`examples/showcase/.../Main.scala:118-124`); give conditional/interactive
elements a stable `.key("name")`; debug with env `GLYPHORA_DEBUG_LAYOUT=1`.

---

## 5. Widget / element catalogue

All factories are members of `object Element` exported by `import io.worxbend.tui.dsl.*`
(`dsl/.../dsl.scala` export block; definitions in `dsl/.../ElementFactories.scala` — line numbers in
the last column). Fluent modifiers come from the per-element classes (`*Elements.scala`). Every
factory has a golden-frame page in `examples/gallery` (run `./mill examples.gallery.run` in the clone
to see them all; `./mill examples.showcase.run` for the chrome/loading tour).

### 5.1 Text and content

| Factory (signature) | Purpose | Line |
|---|---|---|
| `text(content: String)` / `text(content: Text)` | plain / rich text; `.bold .dim .fg(c) .bg(c) .styled(f)`, wrap/align options | 38, 48 |
| `line(parts: (String \| Span)*)` | one row with several styles: `line("a".dim, "b".bold)` | 65 |
| `bigText(content: String)` | block-letter banner (one built-in font; `BigText(content, style, pixel = "█")`) | 1222 |
| `markdown(source: String)` | CommonMark-ish incl. tables, task lists; themed | 919 |
| `markdownStream(stream)` | incrementally arriving markdown | 930 |
| `link(label, url)` | OSC 8 hyperlink | 908 |
| `notice(message, level: NoticeLevel = Info)` | icon + coloured line (`Info/Success/Warning/Error`) | 604 |
| `badge(label)` / `badge(level)` | pill | 610, 618 |
| `tooltip(text)` | sized box, position it with `positioned`/`layers` | 1254 |
| `log(state: LogState)` | append-only scrolling log (`state.append(line)`), searchable | 1146 |
| `logConsole(ring: LogRing)` | viewer over a thread-safe `LogRing` with `.minLevel(…)` | 1157 |
| `diffView(patch, state)`, `hexViewer(bytes, state)`, `inspect(value)` | diff pane, hex dump, structured value inspector | 952, 1322, 1336 |
| `qrCode(text, ecc = QrEcc.Medium)` | QR code in half blocks | 1365 |
| `image(source: Image)` | half-block picture | 892 |
| `pixelImage(image: RgbaImage, options = PixelImageOptions())` | real pixels via kitty graphics / iTerm2 OSC 1337, half-block fallback | 902 |
| `placeholder(label)` | layout prototyping box | 1281 |
| `errorBoundary(fallback: Throwable => Element)(subtree)` | confine a throwing subtree | 1189 |
| `widget(wrapped: Widget)` / `interactiveWidget(state, handlers)(…)` | escape hatch: any core `Widget` as a leaf / focusable custom control | 316, 319 |

### 5.2 Collections and navigation

| Factory | Purpose | Line |
|---|---|---|
| `list(items: Seq[String \| Line \| Text], state: ListState)` | selectable list; wheel + arrows | 369 |
| `lazyList(count, itemHeight, state: LazyListState)(i => Element)` | virtualised list of elements | 388 |
| `selectionList(items, selected: Signal[Set[Int]], state)` | multi-select | 848 |
| `table(rows: Seq[Seq[String]], widths: Constraint*)` | static table | 281 |
| `styledTable(rows: Seq[TableRow.Source], widths*)` | per-cell styles | 299 |
| `dataTable[K](table: DataTable[K], state: DataTableState[K])` | sortable/filterable/paged table with keyed rows (selection survives refresh) — see `examples/procmon` and `website/docs/tables-and-selection.md` | 991 |
| `tree(nodes, state)`, `treeTable(table, state)`, `directoryTree(state)` | trees (directoryTree is local filesystem) | 395, 1329, 1006 |
| `tabs(titles, selected = 0)` / `tabbedContent(pages*)(selected)` | tab bar / tabs + pages | 268, 1107 |
| `menu(items, state)(onSelect)`, `menuBar(…)`, `contextMenu(…)(target)`, `dropdown(…)` | menus | 1227-1455 |
| `breadcrumb(items, onSelect)`, `paginator(current, total)`, `accordion(state)(sections*)`, `wizard(state)(steps*)(onFinish)` | navigation chrome | 1372, 872, 1383, 1399 |
| `toolbar(buttons*)`, `buttonGroup(buttons*)`, `focusGroup(children*)` | one tab stop for a row of controls | 1407-1419, 1038 |
| `window(title, state)(content)`, `windowStack(windows*)` | floating, movable windows | 1469, 1478 |
| `scrollbar(contentLength, position = 0)` | standalone scrollbar | 507 |

### 5.3 Input

| Factory | Purpose | Line |
|---|---|---|
| `input(state: TextInputState, placeholder = "")` | single-line editor (emacs-ish chords, kill ring, undo) | 334 |
| `numberInput(state)`, `templateInput(state, template)` | numeric / masked (e.g. IP address, access code) | 861, 868 |
| `textArea(state, options)` | multi-line editor | 1017 |
| `searchBar(state: SearchState, placeholder)` | search field for searchable log/scrollView/markdown | 341 |
| `autocomplete(suggestions, state, onAccept)`, `tagInput(state, onChange)` | suggestions, tags | 820, 1428 |
| `button(label)(action)` | `.variant(ButtonRole.Primary \| Danger \| Secondary)` | 1032 |
| `checkbox(label, Signal[Boolean])`, `toggle(label, Signal[Boolean])` | booleans | 345, 349 |
| `select(options, Signal[Int])`, `radioGroup(options, Signal[Int])` | one of many | 353, 836 |
| `slider(value: Signal[Int], range = SliderRange.Percent)`, `rangeSlider(state, onChange)` | e.g. fan speed %, speed level | 842, 1302 |
| `datePicker`, `timePicker`, `colorPicker`, `filePicker(state)` | pickers (filePicker is local FS) | 1289-1311, 832 |
| `promptComposer(state)(onSubmit)` | chat-style composer | 1026 |
| `Form` / `deriveForm[A]` | compile-time derived forms with validation (`website/docs/forms-and-validation.md`, `examples/form-demo`) | `dsl/.../Form.scala` |
| `dialog(title, message, buttons, selected)`, `confirmDialog(…)(onSelect, onPress, onCancel)` | dialog picture / controller; or `Screen.confirm(title, message)(onConfirm, onCancel)` | 640, 656 |

### 5.4 Data visualisation

| Factory | Purpose | Line |
|---|---|---|
| `gauge(ratio: Double)` | block progress meter 0..1; `.label(s) .labelled(s) .bare .ramp(ColorRamp)`; raw `Gauge(ratio, label, style, filledStyle, fillRamp, preset, labelStyle)` (`widgets/.../Gauge.scala:28`) | 244 |
| `widget(LineGauge(ratio, label, style, filledStyle, preset, fillRamp))` | thin one-row gauge — **no DSL factory**, wrap the widget (`widgets/.../LineGauge.scala:13`) | — |
| `sparkline(data: Seq[Long])` | `.max(n)` (pin scale!), `.rightToLeft` (newest pinned right), `.styleFor((i, v) => Option[Style])`; raw `Sparkline.ofReadings(Seq[Option[Long]], max, absentSymbol)` draws gaps | 263 |
| `dualSparkline(upper, lower, direction)` | mirrored pair (e.g. nozzle vs bed) | 681 |
| `chart(datasets: Seq[Dataset], xBounds: Bounds, yBounds: Bounds, options = ChartOptions())` | line/scatter/bar/area plot. `Dataset(name, points: Seq[(Double, Double)], graphType = GraphType.Line \| Scatter \| Bar \| Area, fillToY, resolution, style, marker)`; `ChartOptions(axisStyle, marker, resolution: CanvasResolution, showLabels, showLegend, xTitle, yTitle, xLabels, yLabels, …)` (`widgets/.../Chart.scala:19-93`) | 478 |
| `barChart(data: Seq[(String, Long)], barWidth = 3, showValues = false)` + overload with `barStyleFor` | vertical bars | 406-432 |
| `horizontalBarChart(data, barHeight = 1, showValues = false)` | histogram rows | 451 |
| `stackedBarChart(data: Seq[(String, Seq[Long])], barWidth)` | stacked | 551 |
| `pieChart(data: Seq[(String, Double)])` | pie | 540 |
| `heatmap(values: Seq[Seq[Double]])` | matrix (candidate for bed-mesh/levelling view) | 564 |
| `canvas(xBounds, yBounds)(shapes: Shape*)` | free drawing at cell / half-block / braille resolution. Shapes (`widgets/.../Shape.scala`): `Points`, `SegmentShape`, `Polyline`, `Bars`, `FilledLine`, `FilledPolyline`, `FilledRectangle`, `RectangleShape`, `CircleShape`, `WorldMap`; custom shapes via `Painter` | 493 |
| `calendar(year, month, selected)` | month view | 526 |
| `multiProgress(tasks: Seq[ProgressTask], columns = ProgressColumn.Default)` | rich-style multi-row progress: `Description, Bar(width), Percentage, Eta, Rate(bytes), Bytes, Elapsed, Remaining, SpinnerColumn` | 796 |

### 5.5 Feedback and motion widgets (all animate on the ambient clock; each has an `…At(elapsed)` twin)

| Factory | Notes | Line |
|---|---|---|
| `spinner(label = "")` | `.preset(SpinnerPreset.X)`, `.atFps(n)`, `.slowedBy(n)`; presets: ASCII `line ellipsis bouncing-bar`; braille `dots dots-orbit dots-pulse dots-ring dots-wave`; block `grow-vertical grow-horizontal quadrant square circle-halves circle-quarters arc triangle pipe star toggle points arrow bouncing-ball layers balloon`; emoji `moon earth clock hearts`; `SpinnerPreset.byName(s)`, `SpinnerPreset.All` | 573 |
| `progressBar(ratio)` / `progressBar(current, total)` | `.preset(ProgressPreset.Line \| Blocks \| BlocksShaded \| Shaded \| Ascii \| Arrow \| Dots \| Baseline \| Minimal)` (sub-cell eighth blocks = 8x resolution), `.label(s) .labelled(s) .bare`, `.ramp(ColorRamp.Traffic \| Recovery \| Heat \| custom)`, `.fillStyle(f) .trackStyle(f)` | 774, 788 |
| `indeterminateBar()` | `.motion(IndeterminateMotion.Bounce \| Sweep \| Comet \| Pulse)`, `.preset(…)`, `.period(d)` | 753 |
| `skeleton()` | shimmer placeholder while loading | 689 |
| `marquee(content)` | ticker; `.speed(cellsPerSec) .gap(n) .period(d)` | 881 |
| `animatedText(content)` | `.effect(TextEffect.Wave \| Typewriter \| Gradient(ramp) \| Shimmer \| Bounce)` | 594 |
| `orbitSpinner()` | braille ring with comet arc: `.path(OrbitPath.Circle \| Square) .radius(dots) .sweep(f) .solid .ramp(r) .thickness(n) .reversed .period(d)` | 706 |
| `linearSpinner()` | `.vertical .bouncing .reversed .solid .period(d)` | 721 |
| `spinnerGrid()` | area-filling: `.preset(p) .phase(GridPhase.Uniform \| Diagonal(n) \| Radial(n)) .ramp(r)` | 734 |

### 5.6 App chrome (top-level functions, `dsl/.../Chrome.scala`)

`scaffold(topBar: Option[Element], sidebar: Option[Sidebar], statusBar: Option[Element])(content)` (:73),
`topBar(title, tabs = Seq.empty, selectedTab = 0, right = "")` (:11), `sidebar(content, width = 24, side = Side.Left)` (:67),
`statusBar(bindings: KeyBindings)` / `statusBar(hints: Seq[(String, String)])` (:34, :46),
`helpOverlay(bindings, title)` (:97), `whichKeyPopup`, `dismissibleOverlay(content)(onOutsidePress)` (:163),
toasts (`notify`), command palette (`Ctrl+P`, fuzzy over all bindings), splash (`SplashScreen(content, effect, minimumDuration = 1500.millis)`).

---

## 6. Styling, colours, themes, borders

- `Style`: `Style.Default`, `Style.fg(c)`, `Style.bg(c)`, `Style.of(fg, bg)`, `.withFg/.withBg`,
  `.bold .dim .italic .underline .reverse .blink .hidden .crossedOut`, `.patch(other)`, `Style.parse("bold #88c0d0 on #2e3440")`.
- `Color`: 16 named (`Color.Red`, `Color.BrightBlue`, … follow the user's terminal palette),
  `Color.Indexed(n)`, `Color.Rgb(r, g, b)`, `Color.hex("#c83232"): Either`, compile-checked hex literal
  (`layout-and-style.md:1090`), `Color.lighten/darken/mix/gradient(from, to, steps)`,
  `.withLightness/.withSaturation/.rotateHue/.asHsl/.mixedWith`. Fixed palettes: `io.worxbend.tui.core.palette.Tailwind`
  (`Tailwind.Emerald.c500`, 22 ramps x 11 shades) and Material. Contrast check helper exists (`layout-and-style.md:1118`).
- `ColorRamp(from, to)` / `ColorRamp(from, through, to)` / any stops; `.at(fraction)`; built-ins `Traffic`, `Recovery`, `Heat` (`widgets/.../ColorRamp.scala:30-44`).
- Markup literal: `markup"[bold]done[/] in [green]1.2s[/]"` -> `Text` (compile-time checked).
- `BorderType`: `Plain`, `Rounded`, `Double`, `Thick` (+ border merging between touching panels, ASCII fallback set).
- `Theme` (final class, no `copy`; build from a preset with `with*`): roles `primary accent muted error warning success surface border focus`,
  sub-palettes `loading: LoadingTheme(spinner, label, track, fill, band, fillRamp)`, `markdown`, `syntax`, `glyphs`.
  Presets in `Theme.presets`: `Dark`, `Light`, `HighContrast`, `Dracula`, `Catppuccin`, `Nord`, `Gruvbox`, `Solarized`, `Ansi16`
  (`dsl/.../Theme.scala:389-505`). `Theme.auto` follows the terminal's light/dark (OSC 11 / mode 2031).
  Component styles: `theme.withComponent(ButtonRole.Primary, StateStyles(base, focused, hovered, pressed, disabled))`;
  roles `ButtonRole.*`, `InputRole`, `ListRole(.Selected)`, `TableHeaderRole`, `DialogRole(.Selected)`, `SearchRole.*`, `ComponentRole.named("…")`.
  **User theme files**: `Theme.parse(text): Either[LineError, Theme]` / `Theme.render(theme)` — `key = value` format with
  `extends = nord` (`app-shell.md:1000-1042`). Lets us ship `~/.config/<app>/theme` for free.
- Live theme switching: keep an index in a `Signal`, `override def theme = themes(idx.peek)` and
  `given Theme = themes(idx.get)` at the top of `view` (`examples/showcase/.../Main.scala:30-32,71`).
- Colour depth degrades automatically (`TrueColor -> Ansi256 -> Ansi16 -> Monochrome -> NoColor`); never encode a state by hue alone.

## 7. Text and Unicode

- Every width computation goes through `CharWidth` (`core/.../CharWidth.scala:24`): `of(text)`,
  `substringByWidth(text, maxWidth)`, `dropByWidth`, `graphemeClusters(text)`, `clusterCount`, `withoutControls`.
  Grapheme clusters, CJK wide, emoji ZWJ, combining marks, ambiguous-width mode (`WidthMode`). Never use
  `String.length`/`substring` for layout in our own widgets (upstream CI gate).
- Output is always UTF-8. Glyph tiers: `GlyphSupport` full / box-drawing / ascii; `GLYPHORA_ASCII=1` or
  `Theme.detected()` lowers the ceiling (ASCII borders and spinners). Braille presets need a font with the braille block.
- Number formatting: use `String.format(Locale.ROOT, …)`, not the `f""` interpolator (locale digits/separators;
  `examples/dashboard/.../Main.scala:36-38`).
- `AnsiParser` turns captured ANSI output into `Text`; `Masked` for secrets (use for the **access code** field:
  hidden input paints a fixed blank row and never reaches clipboard/kill ring in 0.21+).

---

## 8. Input: keys, mouse, focus

### Keys
- Declarative (preferred): `override def bindings = KeyBindings(binding("ctrl+s", "save")(save()), …)`.
  One declaration feeds dispatch, `statusBar` hints, `helpOverlay`, and the `Ctrl+P` palette.
  Overloads (`dsl/.../KeyBinding.scala:45-85`): `binding(key: String, desc)(action)`, `binding(keys: Seq[String], desc)(action)`,
  `binding(trigger: KeyEvent, label, desc)`, `binding(trigger: KeySequence, desc)`.
- Spec syntax (`KeyEvent.parse`; `app-shell.md:95-180`): `"q"`, `"G"` (shifted letters by case), `"ctrl+s"`, `"alt+enter"`,
  `"shift+tab"`/`"backtab"`, `"esc"`, `"space"`, `"enter"`, arrows, `"f1"`..`"f35"`, `"+"`. Rejected at declaration:
  `ctrl+i ctrl+m ctrl+j ctrl+h ctrl+[`. Compile-time checked literal: `key"ctrl+s"`.
- Sequences / leader key / vim-style modes / which-key popup / user-rebindable keymap files:
  `website/docs/keybindings.md` (`KeyBindings.modes(…)`, `rebindEither(keymap)`, `Keymap.validate`).
- Per-element: `.onKey(Key.Escape) { … }`, `.onKeyEvent { case KeyEvent(KeyCode.Char('q'), _) => quit(); true; case _ => false }`
  (return `true` = consumed), `.onPaste`, `.onKeyRelease`.
- Per-screen keys: `Screen(view, keys = KeyBindings(…))`; show `activeBindings` (not `bindings`) in the status bar.
- Precedence: focused element (bubbling) -> top screen keys -> app bindings -> framework keys (Tab, Ctrl+P, Esc-dismiss, Ctrl+C).
- `KeyCode` (`core/.../KeyCode.scala:21`): `Char(codePoint)`, `Enter Escape Backspace Tab Delete Insert Home End PageUp PageDown Up Down Left Right`, `F(n)`, lock/media/modifier keys (kitty protocol only).

### Mouse (`website/docs/mouse.md`)
- Off by default. Enable: `RunnerConfig.Default.withMouseCapture` (clicks/drag/wheel) or `.withMouse(MouseCaptureMode.AllMotion)` (hover).
- Built-in: click focuses/activates buttons, checkboxes, toggles; click selects list/table rows; wheel scrolls
  list/menu/tree/log/scrollView; slider drag; splitPane divider drag. `dataTable` has **no wheel** behaviour.
- Custom: `.onMouseEvent(e => …)`, `.onClick`-style helpers, `.hoverStyle(style)`, `.pressedStyle(style)`, drag and drop,
  text selection + copy, pointer shapes (OSC 22). Enabling capture disables the terminal's native text selection
  (framework offers its own select/copy).
- Env override for users: `GLYPHORA_MOUSE=off|buttons`.

### Focus
Tab order = tree order of focusable elements. `.focusable`, `.autofocus`, `.key("name")` (stable identity),
`.trapFocus`, `.disabled(cond)`, `focusGroup(…)`, `focusTo("name")`, `spatialNavigation = true` (Alt+arrows).
Modal screens trap focus and restore it on pop.

---

## 9. Async, effects, subscriptions — feeding MQTT into the UI

`website/docs/async-and-timers.md`, `website/docs/live-data.md`, `runtime/.../Async.scala`, `RenderThread.scala`, `TaskScope.scala`.

| API | Signature | Use |
|---|---|---|
| `Async.run` | `run[A](work: => A)(onResult: A => Unit)(using AsyncErrorHandler): Unit` (`Async.scala:97`) | blocking call off-thread, result on render thread |
| `Async.runCatching` | `runCatching[A](work: => A)(onDone: Either[Throwable, A] => Unit): Unit` (:114) | same, errors as values — use for publish/FTP/HTTP commands |
| `Async.after` / `Async.every` | `(d: FiniteDuration)(body: => Unit): Cancelable` (:138, :152) | timers on the render thread; `every` fires first after one full interval; no "change interval" (cancel + re-arm) |
| `Async.scope()` | `TaskScope` with `runCatching`, `latest(key)(work)(onDone)` (latest-wins), `after`, `every`, `close()` | per-screen ownership; create in `onStart`/`onEnter`, close in `onStop`/`onLeave` |
| `RenderThread.capture()` | `RenderLoop` (:299); `loop.execute(body: => Unit): Boolean` (:134) | **bridge for third-party callback threads (MQTT client)** |
| `RenderThread.runOnRenderThread { }` / `runLater { }` | (:265, :271) | re-resolves target at call time; ambiguous with >1 runner — prefer a captured loop |
| `useEffect(deps*)(start)` / `useTask(deps*)(work)` | hooks | panel-scoped polling / loading |

Capacity (all non-blocking, throw `java.util.concurrent.RejectedExecutionException` synchronously):
worker pool `max(2, cores)` threads + 256 queued submissions (`Async.scala:255`); **1024 outstanding
callbacks per render owner** (`RenderThread.scala:24`); 256 on the detached queue. A repeating timer
holds one reservation and coalesces missed ticks.

### Recommended MQTT bridge (two valid patterns)

**A. Direct hop** — for low-rate messages (Bambu `push_status` reports are ~1/s; UNVERIFIED here, see the MQTT research doc):
capture the loop in `onStart`, call `owner.execute { signal.update(…) }` from the MQTT callback.
Must catch `RejectedExecutionException` (burst > 1024 pending) and ignore a `false` return (app stopped).

**B. Queue + tick drain** — for bursts (e.g. full `pushall` dumps, log streams, FTP progress): the callback only
`offer`s onto a `ConcurrentLinkedQueue` (or keeps just the latest value in an `AtomicReference`), and
`onTick()` drains it once per frame (`live-data.md` "Stream partial progress back"; `examples/loadtest/.../LoadRunner.scala`
+ `Main.scala`). Never one `Async.run` per message.

Rules that bite:
- Start subscriptions in `onStart`, never in constructors/field initialisers (the loop does not exist yet ->
  callbacks land on the detached queue).
- Close the MQTT client in `onStop`; `onStop` runs on every exit path. Nothing is cancelled for you.
- Never block in `view`, a key handler, `onTick`, or a continuation (MQTT `publish().get()` -> use `Async.runCatching`).
- Parse JSON on the MQTT thread (or a worker), hand an **immutable snapshot** to the render thread.
- Merge partial reports into a new immutable state value (`state.update(_.merge(delta))`), since equal values do not repaint.
- Keep histories bounded: `history.update(h => (h :+ x).takeRight(N))`.
- Give every timer-driven action an equivalent key (`r` refresh) so `Pilot` tests are deterministic.
- "Age since last report" readouts: recompute in `onTick` into their own signal (`examples/airsensor/.../Main.scala:104-107`).
- Stdout/stderr from libraries (MQTT client logging!) is captured while the TUI runs and printed above the UI by default;
  route it into the app instead with `RunnerConfig().withCaptureStdio(CaptureStdio.Console(ring))` + `JulBridge.attach(ring)`
  and show `logConsole(ring)` on a key (`app-shell.md:1184-1250`). SLF4J/logback are not bridged — configure those to a
  file or write a small appender that calls `ring.log(level, logger, message, throwable)` (`runtime/.../LogRing.scala:50`).
- Queued-callback exceptions do not kill the app; they are returned from `run()` as `Left(RunnerError.QueuedTask(…))`
  at exit unless `RunnerConfig.withOnTaskError(handler)` is set. Set it and surface errors as toasts.

---

## 10. Timers and animation

`website/docs/motion.md`, `dsl/.../AnimationClock.scala`, `core/.../{Effect,Easing,Tween,Spring,Pattern,CellFilter}.scala`.

### Tick model
- `RunnerConfig.tickRate = Some(d)`: fixed heartbeat; drives `onTick()` and smooth animation. Docs suggest
  50 ms (20 fps) for deliberate motion, 80–100 ms for dashboards; examples use 100–250 ms.
- **No tick rate needed for built-in animated widgets**: reading the ambient `AnimationClock` registers frame
  demand; the app auto-arms a ticker at the shortest interval any on-screen widget requested and disarms it when
  nothing animates (about 10 Hz cadence when unconfigured). `onTick` is *not* called by these negotiated ticks.
- Toasts age on the same negotiated ticks, so `notify` needs no `tickRate` either (measured, ROADMAP M0-07).
- All speeds are wall-clock (`frameDuration`), independent of tick rate.
- `AnimationClock.elapsed(using ReactiveScope)`, `.elapsedEvery(interval)`, `.peek`, `.freezeAt(d)`, `.resume()`.
- `Stopwatch` / `Timer(30.seconds)` (`tick(delta)`, `justExpired()`, `remaining`, `formatted`) — caller-advanced from `onTick`.

### Three kinds of motion
1. **Animated widgets** (section 5.5) — ongoing status.
2. **Frame effects** — `runEffect(effect)`, keyed `runEffect("flash", effect)` (restart instead of stacking), scoped to
   one element `runEffect("flash", effect, scope = "panel-key")` + `.key("panel-key")`, or declaratively
   `element.withEffect(Effect.fadeIn(250.millis))`.
   Effects (`core/.../Effect.scala`): `fadeIn fadeOut coalesce dissolve sweepIn slideIn(direction, …) slideInFromRight
   typewriter pulse(endless) hslShift paint(color, …) glitch(intensity, …) evolve(symbols, …)`.
   Combinators: `sequence parallel delay repeat(fx, times) reversed pingPong`, `fx.filtered(CellFilter.text | fg(c) | bg(c) | inner(n) | outer(n) | where(pred))`,
   `Effect.patterned(Pattern.radial(center) | diagonal() | sweep(dir) | checker(n) | wave(freq))(fx)`.
   `ColorTarget.Foreground | Background | Both` for `paint`/`hslShift`.
3. **Value animation** — `Tween(from, to, duration, easing).at(AnimationClock.elapsed)`; `signal.animateTo(target, duration, easing)`;
   `Spring(frequency, damping, deltaTime).step(State(pos, vel), target)` for retargetable motion.

`Easing`: `Linear`, `{Quad,Cubic,Quart,Quint,Sine,Expo,Circ}{In,Out,InOut}`, `Back*`, `Elastic*`, `Bounce*`.
Gradients: `ColorRamp` on bars/gauges/spinners/orbit, `TextEffect.Gradient(ramp)`, `Color.gradient`.
Splash: `override def splash = Some(SplashScreen(content, Effect.coalesce(700.millis), minimumDuration = 1.second))` (any key skips).
Reduced motion: offer a `--no-motion` flag mapping to `IndeterminateMotion.Pulse`, `GridPhase.Uniform`, `SpinnerPreset.Ellipsis`, no effects.

Ideas this enables for the printer UI: smooth percent gauge via `animateTo` on each report; `Effect.paint(Color.Red, …, scope = "hms")`
flash when an HMS error arrives; `orbitSpinner` while heating; `animatedText("PRINTING").effect(Gradient(Heat))`; `sweepIn` on screen
change; `marquee` for long file names; `skeleton()` before the first report; `taskbarProgress(signal)` to mirror print % in the
terminal tab/taskbar (OSC 9;4); `notifications.desktop("print finished", …)` when the terminal is unfocused.

---

## 11. Images (camera frames)

`website/docs/widgets.md:752-813`, `website/docs/native-image.md:142-163`.

- `pixelImage(image: RgbaImage, options = PixelImageOptions(fit = ImageFit.Contain | Stretch, cellAspect = 2.0, background))`.
  Protocol chosen at start-up: **kitty graphics** (kitty, Ghostty, WezTerm — probed), **iTerm2 OSC 1337** (env-detected),
  else **half-block** fallback (also always under tmux/screen). `ImageProtocol` has only `Kitty` and `ITerm2`
  (`terminal/.../ImageProtocol.scala:6-12`) — **no sixel**.
- `RgbaImage.tabulate(w, h)((x, y) => argb)`, `RgbaImage.fromColors(rows)` (`core/.../RgbaImage.scala:76,103`).
- Decoders: `ImageLoader.readPng(path)` / `decodePng(bytes)` — pure JVM, native-image safe, non-interlaced PNG, <= 4 Mi pixels.
  JPEG/GIF/BMP: `ImageIoLoader.fromBytes(bytes)` (0.21+; `ImageLoader.fromBytes` in 0.20.0) — uses `javax.imageio`/AWT; fine on
  the JVM, **breaks in native-image without AWT metadata + shared libs**.
- Encoding happens off the render thread; first frame of a new picture shows the half-block fallback until the payload is ready;
  payload cache keeps the 16 most recent pictures (`dsl/.../PictureEncodings.scala:112`).
- Not designed as a video widget. Replacing the `RgbaImage` every second or so should work (each new image = new encode + resend);
  flicker/CPU for a ~1 fps camera stream is **UNVERIFIED** — prototype early.

---

## 12. CLI-side helpers (no full-screen app)

- **Print mode** (`website/docs/print-mode.md`, `dsl/.../Console.scala`): `Console.print(view, width, colors, height, theme)`,
  `Console.render(view, width, colors): String`, `Console.printLines(markup"…")`, `Console.print(widget, Size(w, h))`.
  Callable from any thread, no runner. Honors `NO_COLOR`, `FORCE_COLOR`, `CLICOLOR_FORCE`, `TERM=dumb`; no colour into pipes.
  => `a1ctl status` can print the same `panel`/`table`/`gauge` elements the TUI uses.
- **Non-TTY TUI**: `RunnerConfig().withNonInteractive(NonInteractivePolicy.PrintFinalFrame.awaitIdle(5.seconds))` (also
  `PrintEveryFrame`, `Plain`, default `Fail` = stderr `glyphora: terminal not supported: …`, exit 1).
- **Prompts** (`website/docs/prompts.md`, `dsl/.../Prompt.scala`): `Prompt.text/password/confirm/select/multiSelect/number/path/form[A]`,
  `Prompt.task(label)(log => work)` (spinner + log tail), `Prompt.loader(label, items)(f)` (progress + ETA). All return `Option`
  (`None` on Ctrl-C). Degrade to line prompts without a TTY or with `CI` set. Scriptable: `given PromptSession = Prompt.answers(Seq(…))`.
  => first-run pairing wizard (IP, serial, access code via `Prompt.password`), upload progress.
- **Inline viewport**: `RunnerConfig.Default.withViewport(Viewport.Inline(height))` — a live strip in the scrollback instead of the
  alternate screen; good for `a1ctl watch` style commands.

---

## 13. Terminal capabilities, env overrides, testing, native-image

### Capability detection (`website/docs/troubleshooting.md:299-357`, `unicode-and-accessibility.md:341-400`)
Start-up probe (bounded 100 ms): DECRQM for 2026 (sync output), 2004 (paste), 1004 (focus), 2031, 2048, 2027; kitty keyboard
(`CSI ? u`); OSC 11 background; XTVERSION; DA1 as fence. Result in `Backend.capabilities: TerminalCapabilities` with
`Support.Yes/No/Unknown` (Unknown = use anyway). Colour depth from `GLYPHORA_COLOR_DEPTH`, `NO_COLOR`, `CLICOLOR(_FORCE)`,
`TERM=dumb`, `COLORTERM`, `TERM` (tmux/screen capped to 256 unless `tmux-direct`). Minimum terminal: xterm-compatible with alt
screen (`smcup`); Linux console is refused. No TTY -> clean error exit 1.

Env switches: `GLYPHORA_COLOR_DEPTH=truecolor|256|16|mono|none`, `GLYPHORA_KEYBOARD=legacy`, `GLYPHORA_MOUSE=off|buttons`,
`GLYPHORA_ESCAPE_DELAY=<ms>` (default 50), `GLYPHORA_ASCII=1`, `GLYPHORA_NO_CAPABILITY_PROBE=1`, `GLYPHORA_DEBUG_LAYOUT=1`, `GLYPHORA_DEBUG=1`.
Diagnostic app to copy as an `a1ctl doctor --terminal` command: `examples/doctor`.

### Testing (`website/docs/testing.md`, `test-support/.../Pilot.scala`)
```scala
val app = PrinterTui(fakeClient)
Pilot.using(Size(100, 30))(backend => app.runWith(backend)) { pilot =>
  pilot.waitForIdle().press("2").typeText("abc").press("enter").waitForIdle()
  assert(pilot.screenText.contains("Files"))
  pilot.assertGolden("files-tab")                 // src/test/resources/golden/files-tab.txt; GLYPHORA_GOLDEN_UPDATE to record
}
```
`Pilot`: `press(specs*)`, `pressKey`, `typeText`, `click/drag/scrollUp/scrollDown/hover`, `resize`, `paste`, `tick(times)`,
`interrupt()`, `waitForIdle`, `waitUntil(desc, timeout)(cond)`, `waitForDraws`, `screenText`, `screenLines`, `lastFrame`, `cellAt`,
`assertGolden` / `assertGoldenStyled`, `a11yReport(app)`, `advanceClock(ManualClock, delta)`, `awaitTermination`.
Without a runner: `Snapshot.render(Size(80, 24))(view): Buffer` + `BufferAssertions.text(buffer)`; `Console.render` for print mode.
Animation determinism: prefer `spinnerAt(elapsed)` etc.; `AnimationClock.freezeAt` is process-global (serialise such suites;
upstream forks one JVM per test class, `build.mill:57`). Time: pass `ManualClock.reading` as `runWith(backend, nanoTime)`.
Design implication: put the printer behind a trait with a deterministic fake as default (`SensorClient`/`FakeSensor` pattern,
`examples/airsensor/.../Sensor.scala`) so the TUI runs and tests without a printer. Frames export to SVG/HTML/ANSI and runs record
to asciicast (`testing.md:289-333, 809-840`) — useful for README screenshots.

### GraalVM native-image (`website/docs/native-image.md`)
- Designed for it: zero reflection, no resource scanning; all 12 examples build with `--no-fallback` and **no reflect-config** on
  `graalvm-community:25.0.2` (`build.mill:101-111`); `hello-world` binary is about 21 MB.
- Options used upstream: `--no-fallback --enable-native-access=ALL-UNNAMED`; add `-march=compatibility` (portable binaries) and `-Os`.
- `java.net.http` examples need no extra config. Our extra deps (MQTT client, TLS, JSON, picocli) each need their own check —
  that is where native-image risk lives, not in Glyphora.
- JSON: upstream examples avoid codec libraries and ship `examples/weather/.../Json.scala` (195 lines, recursive descent, MIT) —
  copyable if we want a reflection-free parser.
- ImageIO (JPEG) is the one Glyphora feature that is not native-safe (section 11).

---

## 14. Code examples

Sources are the repo's own examples; where I changed anything it is stated. Examples 3 and 4 and the dashboard variant were
**[COMPILED]** against `com.worxbend::tui-dsl:0.20.0` (Scala 3.9.0, JDK 25) in
`$SCRATCH/glyphcheck/check.scala`.

### 14.1 Hello app
Verbatim from `examples/hello-world/src/main/scala/io/worxbend/tui/examples/helloworld/Main.scala`.

```scala
package io.worxbend.tui.examples.helloworld

import io.worxbend.tui.dsl.*

class HelloWorldApp extends TuiApp:

  def view(using ReactiveScope, Theme): Element =
    panel("Hello")(
      text("Welcome to glyphora!").bold.fg(Color.Cyan),
      spacer,
      text("Press 'q' to quit").dim,
    ).rounded.onKeyEvent {
      case KeyEvent(KeyCode.Char('q'), _) =>
        quit()
        true
      case _                              => false
    }

/** `TuiApp` supplies `main`, so the entry point is one line naming the app the launcher should start. */
object Main extends HelloWorldApp
```
Single-file variant runnable with `scala run hello.scala` (needs `//> using scala 3.9.0`, `//> using jvm 25`,
`//> using dep com.worxbend::tui-dsl:<version>`, `//> using javaOpt --enable-native-access=ALL-UNNAMED`):
`examples/scala-cli/hello.scala` (pinned there to the unpublished `0.21.1`; use `0.20.0`).

### 14.2 Live-updating dashboard with a timer
Condensed from `examples/dashboard/src/main/scala/io/worxbend/tui/examples/dashboard/Main.scala` (constants inlined).

```scala
import io.worxbend.tui.dsl.*
import java.util.Locale
import scala.concurrent.duration.DurationInt

class DashboardApp extends TuiApp:
  override def config: RunnerConfig = RunnerConfig(tickRate = Some(100.millis))

  val tick: Signal[Int] = Signal(0)
  override def onTick(): Unit = tick.update(_ + 1)

  def view(using ReactiveScope, Theme): Element =
    val t       = tick.get                                    // tracked read: every tick repaints this view
    val load    = (math.sin(t * 0.1) + 1) / 2
    val samples = Vector.tabulate(60)(i => (math.sin((t + i) * 0.25) * 40 + 50).toLong)
    val wave    = Vector.tabulate(120)(i => (i * 0.5, math.sin((t * 0.5 + i) * 0.1) * 40 + 50))
    column(
      row(
        panel("Load")(gauge(load)).percent(50),
        panel("Throughput")(sparkline(samples).fill).percent(50),
      ).length(4),
      panel("Signal")(
        chart(
          Seq(Dataset("wave", wave, graphType = GraphType.Line)),
          xBounds = Bounds(0.0, 60.0),
          yBounds = Bounds(0.0, 100.0),
        ).fill
      ).titleBottom(String.format(Locale.ROOT, "load %.0f%%", load * 100)).fill,
      line(s"tick $t · press ".styled(_.dim), "q".styled(_.bold), " to quit".styled(_.dim)),
    ).onKeyEvent {
      case KeyEvent(KeyCode.Char('q'), _) => quit(); true
      case _                              => false
    }

object Main extends DashboardApp
```
Headless test for it: `examples/dashboard/src/test/scala/.../DashboardAppSpec.scala` (asserts ticks drive redraws via
`backend.drawCount`). For a *polling* dashboard (timer -> background read -> signals, loading/ready/failed state machine,
threshold bands, trend arrows, metric cards on a `grid`) the model to copy is
`examples/airsensor/src/main/scala/io/worxbend/tui/examples/airsensor/Main.scala` (`SensorPoller`, lines 216-285) and its
walkthrough `website/docs/build-a-sensor-dashboard.md`.

### 14.3 Key handling with multiple screens
Adapted from `examples/showcase/.../Main.scala` (scaffold, tabs, modal) and `website/docs/app-shell.md` ("Navigate with screens",
"Ask are you sure?"). [COMPILED]

```scala
import io.worxbend.tui.dsl.*
import scala.concurrent.duration.*

class ScreensApp extends TuiApp:
  private val tab   = Signal(0)
  private val files = ListState()                      // widget state: a field, never created inside view

  override def config: RunnerConfig =
    RunnerConfig.Default.withTickRate(100.millis).withMouseCapture   // ticks: toasts expire; mouse: clicks + wheel

  override def bindings: KeyBindings = KeyBindings(
    binding("1", "status")(tab.set(0)),
    binding("2", "files")(tab.set(1)),
    binding("?", "help")(
      pushScreen(Screen(centered(48, 12)(helpOverlay(bindings)), dismissal = Dismissal.EscapeOrClickOutside, label = "Help"))
    ),
    binding("s", "settings")(pushScreen(settings)),
    binding("x", "cancel print")(
      pushScreen(
        Screen.confirm("Cancel print", "Stop the running job?")(
          onConfirm = { popScreen(); notify("stop sent", NoticeLevel.Warning) },   // neither callback pops for you
          onCancel = popScreen(),
        )
      )
    ),
    binding("esc", "back / quit")(if screenDepthNow > 0 then popScreen() else quit()),
    binding("q", "quit")(quit()),
  )

  // Screen.full replaces the view; Screen(...) is a modal over it. Screen keys shadow app keys while on top.
  private val settings: Screen = Screen.full(
    panel("Settings")(text("full-screen page")).rounded,
    label = "Settings",
    keys = KeyBindings(binding("esc", "back")(popScreen())),
    onEnter = () => (),          // start this screen's pollers here
    onLeave = () => (),          // …and cancel them here
  )

  def view(using ReactiveScope, Theme): Element =
    scaffold(
      topBar = Some(
        topBar("a1ctl", tabs = Seq("Status", "Files"), selectedTab = tab.get, right = ("Home" +: screenLabels).mkString(" > "))
      ),
      statusBar = Some(statusBar(activeBindings)),    // activeBindings = top screen's keys merged over the app's
    )(tab.get match
      case 0 => panel("Status")(text("idle")).fill
      case _ => panel("Files")(list(Seq("a.3mf", "b.3mf"), files)).fill
    )
```
A screen with its own state/lifecycle is written as `new Screen: def view(…) = …; override def onEnter()…; override def bindings…`
(`dsl/.../Screen.scala:59-125`).

### 14.4 Feeding an external event stream in (MQTT-shaped)
Adapted from `website/docs/async-and-timers.md` ("Integrate an existing callback API"), `website/docs/live-data.md`
("Stream partial progress back") and `examples/loadtest`. `PrinterFeed`/`FakeFeed` are illustrative stand-ins for an MQTT
client whose callbacks arrive on the client's own thread. Shows both bridge patterns from section 9. [COMPILED]

```scala
import io.worxbend.tui.dsl.*
import java.util.concurrent.{ConcurrentLinkedQueue, Executors, RejectedExecutionException, TimeUnit}
import scala.concurrent.duration.*

trait PrinterFeed:
  def subscribe(onMessage: String => Unit): AutoCloseable        // onMessage is called on a foreign thread

final class FakeFeed extends PrinterFeed:                        // deterministic default: app runs with no printer
  def subscribe(onMessage: String => Unit): AutoCloseable =
    val pool = Executors.newSingleThreadScheduledExecutor { r => val t = Thread(r, "fake-mqtt"); t.setDaemon(true); t }
    var n    = 0
    val _    = pool.scheduleAtFixedRate(() => { n += 1; onMessage(s"""{"mc_percent":${n % 101}}""") }, 0, 500, TimeUnit.MILLISECONDS)
    () => pool.shutdownNow()

class FeedApp(feed: PrinterFeed = FakeFeed()) extends TuiApp:
  private val percent = Signal(0)
  private val shown   = Signal(0.0)                               // eased copy of percent, for a smooth gauge
  private val events  = LogState()
  private val inbox   = ConcurrentLinkedQueue[String]()           // pattern B buffer
  private var subscription: Option[AutoCloseable] = None
  private val Percent = """"mc_percent"\s*:\s*(\d+)""".r

  override def config: RunnerConfig = RunnerConfig(tickRate = Some(100.millis))

  override def onStart(): Unit =                                   // render thread; the loop exists now
    val owner = RenderThread.capture()                             // capture BEFORE handing the callback out
    subscription = Some(feed.subscribe { payload =>
      // Pattern A: hop per message. execute() returns false once the app has stopped;
      // it throws RejectedExecutionException when >1024 callbacks are pending.
      try
        val _ = owner.execute(accept(payload))
      catch case _: RejectedExecutionException => ()               // or: inbox.offer(payload) and let onTick drain it
    })

  override def onStop(): Unit =                                    // every exit path
    subscription.foreach(_.close())
    subscription = None

  override def onTick(): Unit =                                    // Pattern B: drain once per frame
    var next = inbox.poll()
    while next != null do
      accept(next)
      next = inbox.poll()

  private def accept(payload: String): Unit =                      // render thread only
    events.append(payload)                                         // Versioned widget state: repaints by itself
    Percent.findFirstMatchIn(payload).map(_.group(1).toInt).foreach { value =>
      percent.set(value)
      val _ = shown.animateTo(value / 100.0, 400.millis, Easing.CubicOut)
    }

  override def bindings: KeyBindings = KeyBindings(binding("q", "quit")(quit()))

  def view(using ReactiveScope, Theme): Element =
    column(
      panel("Job")(
        gauge(shown.get).labelled(s"layer progress ${percent.get}%").ramp(ColorRamp.Recovery).length(1),
        row(spinner("printing").preset(SpinnerPreset.Arc), spacer, text(s"${AnimationClock.elapsed.toSeconds}s").dim).length(1),
      ).rounded.length(4),
      panel("MQTT")(log(events)).fill,
      statusBar(bindings),
    )

object Main extends FeedApp()
```
(`null` comparison is fine in our code; upstream forbids it only by its own Scalafix rule.)
For request/response style calls (send a command, upload a file) use `Async.runCatching(client.send(cmd)) { case Right(_) => … ; case Left(e) => … }`
as in `examples/weather/.../Main.scala`.

---

## 15. Gaps and rough edges for a printer dashboard

| # | Gap / edge | Impact | Suggested handling |
|---|---|---|---|
| 1 | `0.21.x` not on Maven Central (Publish workflow failed twice); README/docs advertise `0.21.1` | build cannot resolve the documented version | **Upstream**: fix publish secrets, release. Meanwhile pin `0.20.0`. |
| 2 | Upstream `main` examples use unreleased API (`KeyBinding.unhinted`) | copy-paste from `main` fails on a release | copy from the tag matching the pinned version (`git show v0.20.0:…`) |
| 3 | No stream/observable adapter: no `Signal.fromCallback`, no reactive-streams/Flow bridge; `Async.run*` not cancellable; `Async.every` interval immutable | every external source needs hand-written capture/execute/queue code | **Local** small `RenderBridge` helper (capture loop, coalescing latest-value mailbox, overflow policy, close). Good **upstream** candidate (`Signal.subscribeTo`/`Async.stream`). |
| 4 | 1024-callback bound per owner throws `RejectedExecutionException` on the *calling* (MQTT) thread | an uncaught throw inside an MQTT callback can kill the client's callback thread | always wrap; prefer the coalescing mailbox (pattern B) |
| 5 | No native-safe JPEG decoder (only PNG); JPEG via ImageIO/AWT | camera frames (JPEG — per camera research, UNVERIFIED here) work on JVM, break native-image | **Upstream** pure-Scala baseline JPEG decoder, or accept JVM-only camera, or decode with a tiny pure-Java lib |
| 6 | `pixelImage` is not a video widget; no sixel; half-block fallback in tmux/most terminals | camera view quality varies by terminal; refresh cost unverified | prototype; cap to ~1 fps; half-block is the baseline UX; **upstream** sixel + "replace payload in place" (kitty image id reuse) |
| 7 | No radial/arc gauge, no thermometer/"big number with unit" card, no dual target-vs-actual meter | temperature panels need composing | **Local** components from `gauge`/`LineGauge`/`bigText`/`canvas`; arc gauge is an **upstream** candidate (`orbitSpinner` already has the braille ring maths) |
| 8 | `chart` has no time axis / auto-scaling / streaming window; takes `(Double, Double)` and manual `xLabels` | temperature history chart needs glue | **Local** `TimeSeries` ring buffer -> `Dataset` + bounds + labels helper |
| 9 | `sparkline` takes `Seq[Long]` only | scale doubles (x10) yourself (`charts-and-status.md:75`) | local helper |
| 10 | No G-code / toolpath / build-plate preview widget | nice-to-have layer preview | **Local** on `canvas` + `Shape.Polyline` at braille resolution |
| 11 | `filePicker`/`directoryTree` are local-filesystem only | printer SD/FTP browser must be custom | **Local** `dataTable` or `tree` over our own listing model |
| 12 | `dataTable` has no mouse-wheel behaviour | minor UX | `.onMouseEvent` to page |
| 13 | `TuiApp.main` is final and ignores args | cannot be the picocli entry | picocli owns `main`; call `app.run()` |
| 14 | `Console` shadows `scala.Console` under the DSL import | surprising compile errors / wrong stream | use `System.err` / `scala.Console` explicitly |
| 15 | `onTick` is not driven by ambient animation ticks (toasts are: they expire without a `tickRate`) | app code in `onTick` never runs without a `tickRate` | app-owned timers, no `tickRate` |
| 16 | Only JUL is bridged into `LogRing`; SLF4J/logback output goes to captured stdout or needs our own appender | MQTT/TLS library logs | **Local** appender -> `LogRing.log`; upstream candidate (`Slf4jBridge` as separate module) |
| 17 | Scala 3.9.0 + JDK 25 hard floor; Scala-only API | constrains toolchain; no Java TUI code | whole TUI module in Scala 3.9; core/protocol module may be Java or Scala |
| 18 | Pre-1.0: minor versions break source | upgrade cost | pin exact version; read `website/docs/versioning.md` per bump |
| 19 | Real-terminal verification matrix is mostly empty (kitty, WezTerm, tmux, macOS, Windows untested; Ctrl+C restore pending re-verification after JLine 4) | possible terminal-specific bugs | test in the owner's actual terminal early; report upstream |
| 20 | `AnimationClock.freezeAt` is process-global; parallel suites race | flaky animation tests | use `…At(elapsed)` twins; fork per test class |
| 21 | One `bigText` font, no configurable fonts | limited hero typography | fine; or local figlet-style widget |
| 22 | No built-in JSON | need a parser for MQTT payloads | pick a reflection-free JSON lib or copy `examples/weather/.../Json.scala` |
| 23 | Native-image: Glyphora is clean, but picocli (reflection) and the MQTT/TLS stack are not covered by its guarantee | extra config | separate spike; keep JVM launcher as the primary distribution |

### Upstream wishlist (owner controls the repo), in priority order
1. Publish `0.21.1` (or a new release from `main`) to Maven Central; make docs' coordinates match what resolves.
2. Stream bridge in `tui-runtime`: `RenderThread.mailbox[A](onBatch: Seq[A] => Unit)` (coalescing, bounded, drop-oldest/latest policies)
   and/or `Signal.fedBy(subscribe: (A => Unit) => Cancelable)`.
3. Native-safe JPEG decoder + sixel protocol + cheap in-place image replacement for live camera frames.
4. Arc/radial gauge and a "metric card" (value, unit, target, trend, mini-sparkline) widget.
5. Time-series chart helper (time axis labels, rolling window, auto bounds, multiple series legend).
6. `lineGauge(...)` DSL factory (the widget exists, only the factory is missing); wheel support on `dataTable`.
7. Optional `tui-slf4j` bridge module feeding `LogRing`.

---

## 16. Upstream files worth reading before coding

| Topic | Path in the clone |
|---|---|
| Polling dashboard (closest to our app) | `examples/airsensor/src/main/scala/…/airsensor/{Main,Bands,Sensor}.scala`, `website/docs/build-a-sensor-dashboard.md` |
| Concurrent work streamed to the UI | `examples/loadtest/src/main/scala/…/loadtest/{Main,LoadRunner,RunStats}.scala`, `website/docs/build-a-load-generator.md` |
| Sortable table over refreshing data | `examples/procmon/…/Main.scala`, `website/docs/tables-and-selection.md` |
| Chrome, themes, splash, toasts, loading gallery | `examples/showcase/…/Main.scala`, `website/docs/app-shell.md` |
| Every factory rendered | `examples/gallery/src/main/scala/…/gallery/*.scala` (+ golden frames in its test resources) |
| Capability dump | `examples/doctor/…/Main.scala` |
| Recipes | `website/docs/cookbook.md`, `live-data.md`, `charts-and-status.md`, `motion.md`, `testing.md` |
| Exact API | Scaladoc https://worxbend.github.io/glyphora/api/ ; DSL surface `dsl/src/main/scala/io/worxbend/tui/dsl/{dsl,ElementFactories,TuiApp,Chrome,Screen}.scala` |
| House rules (if we upstream) | `CONTRIBUTING.md`, `SCALA_CODE_STYLE.md`, `CLAUDE.md`, `website/docs/contributing.md` |

## 17. Open questions

1. Pin `0.20.0` (Central) now, or does the owner prefer to publish `0.21.x` first? (Blocks nothing; affects a few API spellings.)
2. Build tool for this project: Mill (matches upstream, `NativeImageModule` built in) vs sbt vs Maven/Gradle (both installed here;
   Scala 3.9 support in their Scala plugins UNVERIFIED).
3. Is a single native binary a goal? If yes, the picocli + MQTT + TLS + JPEG pieces need a native-image spike.
4. Which terminal emulator does the owner use (kitty-graphics capable or not)? Decides how much to invest in the camera pane.
5. Camera refresh via `pixelImage` at ~1 fps — needs a prototype (flicker, CPU, tmux behaviour).
