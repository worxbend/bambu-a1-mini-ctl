# 30 — TUI design spec: the "Molten Graphite" dashboard

> **Reference.** All screens that were ever planned; five of them are built (see the scope note). What there is today:
> [the dashboard in pictures](../guide/dashboard.md) and [its keys](../guide/keys.md). To add a screen read
> [Adding things](../develop/extending.md). Never run against a printer; in CI it runs in a pseudo-terminal.

Written 2026-12-25 before the code; the parts of v0.1 are kept in step with it. Lane: the full-screen TUI only.

**What this document owns:** screens, layout, visual identity, key bindings, animation. **What it only links to:**
types and signatures (`10-architecture.md` §5 and the seams of §3.1; section 6.2 here lists what the TUI uses and
defines nothing), which action needs which confirmation (core's catalog, 10-arch §7.4 and §8), command names shown in
the command log (`20-cli.md`), config keys and where preferences are stored (10-arch §14), simulator scenarios
(10-arch §13.2). Order of work and the v0.1 scope: `docs/ROADMAP.md`.

**Scope note.** This is the complete design: 11 screens, three themes, 30 animations. v0.1 ships a deliberate subset
(section 8): Dashboard, Job, Temps, Files and Log, one theme (`molten`) plus the ASCII/16-colour fallback, and at most
six animations (A04, A07, A08, A14 spinner only, A17, A19) after a splash (A01). Everything else is backlog and must not be started before
the v0.1 gate in the roadmap.

Assumptions stated up front:

| Item | Assumed value | Source |
|---|---|---|
| Binary name | `bambu`; the TUI starts with `bambu tui` (bare `bambu` prints help; OPEN-QUESTIONS D6) | 20-cli |
| Module / package | Mill module `tui`, package `io.worxbend.bambu.tui`, depends on `core` and `uikit` only; never imports `protocol`, `config` or `cli` (it receives a `TuiDeps`) | 10-arch §3.1 |
| Glyphora | `com.worxbend::tui-dsl:0.20.0` (the only version on Maven Central); every API named below was checked at tag `v0.20.0` of the clone unless marked otherwise | research 01 section 0.1 |
| Scala / JDK | Scala 3.10.0, JDK 25 | research 01, 02 |
| Printer mode | LAN Only + Developer Mode for control; without it the TUI runs monitor-only | research 03 section 7 |
| Mockup data | job names, times, colours and percentages are illustrative; `<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>` are placeholders and the TUI masks the real ones | AGENTS rule, research 02 section 8.5 |

Verification legend: **[G]** read in Glyphora source at `v0.20.0`
(`$SCRATCH/refs/glyphora`, `git show v0.20.0:<path>`); **[R01]..[R05]** stated in the
research doc of that number; **CUSTOM** we build it; **UPSTREAM** a candidate to move into Glyphora (the owner controls
it); **UNVERIFIED** not checked, a fallback is given.

Mockups in this doc are generated at exactly 120x36 and 80x24 cells by
`$SCRATCH/tui/mock.py` (ephemeral; copy to `scripts/mockups.py` if they should be kept
reproducible). They show layout and content, not colour.

---

## 1. Design principles and visual identity

### 1.1 Principles

1. **Glanceable from across the room.** One hero number (percent), one clock (finish time), one state word. Everything
   else is secondary and smaller.
2. **Every pixel maps to a protocol field.** No decorative data. Each widget names the MQTT/FTPS/camera field it shows
   (tables in section 3). Things the printer does not report (toolhead XYZ position, SD free space, plate-clear state) are
   not drawn.
3. **Honest staleness.** Missing is drawn as `—`, stale as dimmed with an age, never as zero [R02 2.3]. Before the first
   full push panels show `skeleton()` placeholders [G `ElementFactories.scala` `def skeleton`].
4. **Motion means something.** Animation encodes live state (heating, feeding, spinning, receiving). When nothing changes,
   nothing moves and the app issues zero frames (section 5.4).
5. **Keyboard first, vim-shaped, discoverable.** Every action has a key, appears in `?` help, the key bar and `Ctrl+P`,
   from one declaration [G `KeyBindings.scala`]. Mouse is optional.
6. **Dangerous things are slow, safe things are fast.** Light, speed and **pause** are one key: pause is the safe
   direction and must never be slower than the problem it reacts to. Stop needs the word typed. Motion is locked while a
   job is active *or paused*. Which action asks what is decided by core, never by this UI (section 6.2). The interlock
   reason is always on screen (section 3.7).
7. **The TUI teaches the CLI.** Every action shows its equivalent `bambu …` command line and MQTT payload in the command
   log, and can be yanked.
8. **Degrade, never break.** Truecolor to 256 to 16 colours, Unicode to ASCII, 120x36 to 80x24 to a one-column
   essentials view. Never encode state by hue alone: each state also has a glyph and a word [R01 section 6].

### 1.2 The look: "Molten Graphite"

A warm near-black graphite surface with one hot accent that behaves like filament leaving a nozzle: molten orange for
anything active or selected, cooling to amber for progress fill, teal for the bed and "cool/safe" states. Rounded thin
borders, titles embedded in the border, state words right-aligned in the title row. Heavy borders are reserved for
interlocks, confirmations and failure; double borders for the two "event" states (finished, connection lost); dashed
borders for stale panels.

Three built-in themes. Each token is given as truecolor hex / xterm-256 index (nearest in the 6x6x6 cube or grey ramp,
computed) / ANSI-16 name used when the depth is 16.

**`molten` (default, dark)**

| Token | Hex | 256 | ANSI-16 | Use |
|---|---|---|---|---|
| `bg.base` | `#14110F` | 233 | default bg | app background |
| `bg.surface` | `#1C1917` | 234 | default bg | panel interior |
| `bg.raised` | `#26211D` | 235 | Black | modals, selected row background |
| `border` | `#3B332C` | 236 | BrightBlack | panel borders, rules |
| `border.focus` | `#FF8A3D` | 209 | BrightYellow | focused panel border, active tab |
| `text` | `#EDE6DD` | 254 | White | primary text, numbers |
| `text.muted` | `#9C9087` | 246 | BrightBlack | labels, units |
| `text.faint` | `#5E554E` | 240 | BrightBlack + dim | track cells, ghost layers, hints |
| `accent` | `#FF8A3D` | 209 | BrightYellow | selection, active stage, nozzle series |
| `accent2` | `#FFC857` | 221 | Yellow | progress fill end, highlights |
| `hot` | `#FF4D2E` | 202 | BrightRed | heating glow peak, nozzle above 250 C |
| `cool` | `#3EC9C0` | 79 | Cyan | bed series, cooling, "safe to touch" |
| `ok` | `#4BD37B` | 78 | Green | success, connected, checks passed |
| `warn` | `#FFB020` | 214 | Yellow | HMS common/serious, stale banner |
| `error` | `#FF4D5E` | 203 | Red | HMS fatal, failed, rejected |
| `info` | `#5FA8FF` | 75 | Blue | info HMS, links, cold end of heat ramp |
| `shimmer` | `#FFF1D6` | 230 | BrightWhite | moving highlight on the hero bar |

**`frost` (light)**

| Token | Hex | 256 | ANSI-16 |
|---|---|---|---|
| `bg.base` / `bg.surface` / `bg.raised` | `#F7F4EF` / `#FFFFFF` / `#EDE8E0` | 255 / 231 / 254 | default bg / default bg / White |
| `border` / `border.focus` | `#CFC6BA` / `#D9480F` | 251 / 166 | White / Red |
| `text` / `text.muted` / `text.faint` | `#26211D` / `#6B6259` / `#A39A90` | 235 / 241 / 247 | Black / BrightBlack / BrightBlack |
| `accent` / `accent2` | `#D9480F` / `#B7791F` | 166 / 136 | Red / Yellow |
| `hot` / `cool` | `#C92A2A` / `#0B7285` | 160 / 24 | Red / Cyan |
| `ok` / `warn` / `error` / `info` | `#2B8A3E` / `#B35C00` / `#C92A2A` / `#1864AB` | 29 / 130 / 160 / 25 | Green / Yellow / Red / Blue |
| `shimmer` | `#FFD8A8` | 223 | BrightYellow |

**`phosphor` (retro, safe on 16 colours and on unknown terminal palettes)** — built only from the 16 named colours
(`Color.Green`, `Color.BrightYellow`, … follow the user's terminal palette [R01 section 6]); the hex values are the
nominal look on a default palette and are used only when the depth is truecolor.

| Token | Nominal hex | 256 | ANSI-16 |
|---|---|---|---|
| `bg.base` / `bg.surface` / `bg.raised` | `#0A0F0A` / `#0F160F` / `#162016` | 232 / 233 / 234 | default bg / default bg / Black |
| `border` / `border.focus` | `#2F6B40` / `#FFB000` | 238 / 214 | Green + dim / BrightYellow |
| `text` / `text.muted` / `text.faint` | `#7CFC9A` / `#3E8F55` / `#26573A` | 120 / 65 / 237 | BrightGreen / Green / Green + dim |
| `accent` / `accent2` | `#FFB000` / `#FFD866` | 214 / 221 | BrightYellow / Yellow |
| `hot` / `cool` | `#FF5F56` / `#5FD7FF` | 203 / 81 | BrightRed / BrightCyan |
| `ok` / `warn` / `error` / `info` | `#7CFC9A` / `#FFB000` / `#FF5F56` / `#5FD7FF` | 120 / 214 / 203 / 81 | BrightGreen / BrightYellow / BrightRed / BrightCyan |
| `shimmer` | `#E8FFE8` | 255 | BrightWhite |

Depth handling: Glyphora downsamples colours by depth on its own (`TrueColor -> Ansi256 -> Ansi16 -> Monochrome ->
NoColor`, [R01 section 6]; `TuiApp.colorDepth` is an overridable seam [G `TuiApp.scala:630`]). We do not rely on the
automatic nearest-colour mapping for 16 colours, because warm greys collapse to one value: `Themes.resolve(name, depth)`
returns the explicit ANSI-16 column when the depth is `Ansi16`, and under `Monochrome`/`NoColor` every state is carried
by glyph + word + `bold`/`dim`/`reverse` only. `NO_COLOR` and `GLYPHORA_COLOR_DEPTH` are honoured by Glyphora itself.

The `molten` column and its ramps are `uikit.Palette.molten(depth)`, shared with print mode; the ramps space their stops
evenly. `BambuTheme.on(ramp, fraction)` is the style to draw with: on 16 colours it takes the nearest stop instead of
mixing named colours, and without colours it is plain text. `BambuTheme.screen` is the TUI's variant (it paints its own background), `BambuTheme.print` the CLI's.

**Ramps** (`ColorRamp(stops…)`, `.at(fraction)` [R01 section 6]; fields of `uikit.Palette`):

| Ramp | Stops (molten) | Used by |
|---|---|---|
| `heat` (nozzle, 0..300 C) | `info #5FA8FF` (0) -> `cool #3EC9C0` (60) -> `accent2 #FFC857` (150) -> `accent #FF8A3D` (220) -> `hot #FF4D2E` (300) | nozzle gauge fill, nozzle sparkline, big temperature number |
| `bed` (0..80 C) | `info #5FA8FF` -> `cool #3EC9C0` -> `accent2 #FFC857` | bed gauge and sparkline |
| `progress` | `accent #FF8A3D` -> `accent2 #FFC857` | hero bar fill, layer bar |
| `signal` (-90..-30 dBm) | `error` -> `warn` -> `ok` | Wi-Fi bars |
| `remain` (0..100 %) | `error` -> `warn` -> `text.muted` | spool remaining bar |
| `done` | `accent2` -> `ok` | the word of a finished job |

Filament swatches are the one place that shows foreign colours: `tray_color` is `RRGGBBAA` [R03 4.7]; drop alpha, draw
as background-coloured cells, and outline with `border` when the contrast against `bg.surface` is below 1.5:1 (a black
or white spool must stay visible). On 16 colours a swatch becomes the nearest named colour plus the hex text beside it.

### 1.3 Mapping to Glyphora's `Theme`

Glyphora's `Theme` has fixed roles `primary accent muted error warning success surface border focus` plus `loading`,
`markdown`, `syntax`, `glyphs` and component styles, built with `with*` from a preset
[G `Theme.scala:172-231`, presets `:374-498`]. Our richer token set lives in our own `Palette` and both are provided:

```scala
// uikit/BambuTheme.scala, shared with print mode
final case class Palette(bgBase: Color, bgSurface: Color, bgRaised: Color, border: Color, …, shimmer: Color):
  val heat, bed, progress, signal, remain, done: ColorRamp
object Palette:
  def molten(depth: ColorDepth): Palette          // frost, phosphor and a file: backlog

final case class BambuTheme(palette: Palette, glyphs: Glyphs, colored: Boolean, plain: Boolean, faint: Style, glyphora: Theme):
  val text, muted, accent, ok, warning, error: Style
  def strong(style: Style): Style
  def on(ramp: ColorRamp, fraction: Double): Style
object BambuTheme:
  def screen(depth: ColorDepth, ascii: Boolean): BambuTheme  // Glyphora's Theme.Dark with our nine roles, LoadingTheme and glyphs
```

`given Theme` and `given BambuTheme` are both established at the top of `view` so built-in chrome (toasts, palette, help,
dialogs) and our widgets agree. Live switching follows the upstream pattern: index in a `Signal`,
`override def theme = …peek`, `given Theme = …get` in `view` [R01 section 6]. User theme files: Glyphora's `key = value`
format with `extends = …` parsed by `Theme.parse` [G `Theme.scala:504`] covers the nine roles; our extra tokens are read
from the same file by `theme/ThemeFile.scala` (keys `x.hot`, `x.cool`, `x.heat.0`…) which strips them before handing the
rest to `Theme.parse`. Location: `$XDG_CONFIG_HOME/bambu-a1-mini-ctl/theme` (10-arch §14.1), selected with
`ui.theme = "file"`.

### 1.4 Borders and glyph vocabulary

Glyphora has three glyph tiers (`GlyphSupport` full / box-drawing / ascii; `GLYPHORA_ASCII=1` lowers the ceiling
[R01 section 7]) and `BorderType.Plain | Rounded | Double | Thick` with an ASCII fallback set [R01 section 6]. We add a
fourth, optional tier for Nerd Fonts (backlog). `uikit.Glyphs` holds one value per tier, shared with print mode; widgets never hard-code
a symbol. Setting `ui.glyphs = nerd | unicode | ascii` (default `unicode`; `ascii` is forced when Glyphora's ceiling is
ascii). Nerd Font presence cannot be detected, so it is opt-in.

| Meaning | `nerd` (code point) | `unicode` | `ascii` |
|---|---|---|---|
| App mark | nf-md-printer_3d `U+F042B` | `◆` | `*` |
| Nozzle / hotend | nf-md-printer_3d_nozzle `U+F0E5B` | `▼` | `V` |
| Bed | nf-md-radiator `U+F0438` | `▔` | `_` |
| Fan (spins, 4 frames) | nf-md-fan `U+F0210` + frame dot | `◴ ◷ ◶ ◵` | `\| / - \` |
| Light on / off | nf-md-lightbulb_on `U+F06E8` / nf-md-lightbulb_outline `U+F0336` | `●` / `○` | `*` / `o` |
| Wi-Fi bars | nf-md-wifi_strength_1..4 `U+F091F..U+F0928` | `▂▄▆█` | `.oO@` |
| Connected / stale / lost | nf-md-lan_connect / lan_pending / lan_disconnect | `●` / `◐` / `◌` | `*` / `~` / `x` |
| Spool | nf-md-movie_roll `U+F07DE` | swatch `████` | `####` |
| Nothing there (empty slot, quiet alert strip) | — | `╌` | `-` |
| Camera | nf-md-camera `U+F0100` | `◉` | `(o)` |
| Sliced 3MF / unsliced / gcode / folder | nf-md-cube / cube_outline / file_code / folder | `▣` / `▢` / `◇` / `▸` | `#` / `o` / `g` / `>` |
| Running / paused / done / failed | play / pause / check / close | `▶` / `◐` / `✔` / `✘` | `>` / `~` / `ok` / `FAIL` |
| Severity fatal / serious, common / info | alert_octagon / alert / information | `✘` / `⚠` / `ℹ` | `FAIL` / `!` / `i` |
| Stage done / current / pending | — | `✔` / `▶` / `○` | `ok` / `>` / `o` |
| Direction down / up (MQTT) | — | `↓` / `↑` | `v` / `^` |
| Selection cursor | — | `▸` | `>` |
| Progress fill / track | — | `█` + eighth blocks `▏▎▍▌▋▊▉` / `·` | `#` / `.` |
| Still to be printed | — | `░` | `:` |
| Ends of a scale | — | `▕` / `▏` | `[` / `]` |
| Sparkline | — | `▁▂▃▄▅▆▇█` | `_.-=^` |
| Target marker on a gauge | — | `┃` (bold text) | `\|` |
| Warning stripes | — | `▚` | `/` |

The states and marks (`✔ ✘ ⚠ ℹ ● ◐ ○ ◌ ▸ → ↑ ↓`) are those of print mode (20-cli §3.4): one tool, one vocabulary. The
mockups in this document still show `✓`, `✗` and `▲` in their place.

Nerd code points are from the Material Design range and are **UNVERIFIED** against a specific Nerd Fonts release; the
`nerd` table is data in one file and must be checked visually before it ships (the owner's
`nerd-fonts-installer-scala` repo is the obvious test bed). Width rule: every glyph of the
`unicode` tier takes one cell, and in the `ascii` tier so does everything that pictures are made of (`Glyphs.drawing`);
only words like `ok` and `FAIL` are longer. Every width goes through `CharWidth.of` [R01 section 7], and unit tests
assert the rule. `⏸` is double-width or emoji-presented in some fonts, hence `◐` for a pause.

Border vocabulary:

| Border | Glyphora | Meaning |
|---|---|---|
| Rounded thin `╭─╮` | `panel(title)(…).rounded` | normal panel; title left, state/hint right (`titleBottom`, `header`) |
| Rounded thin in `border.focus` | focused panel | keyboard focus |
| Thick `┏━┓` | `.thick` | interlocks, confirmations, failure |
| Double `╔═╗` | `.doubleBorder` | finished hero, connection-lost modal |
| Dashed `┌╌┐` | CUSTOM `Borders.dashed` (a `container` chrome) | stale panel; in `ascii` tier `+ - +` with dim style |

### 1.5 Typography

- Hero percent and state words (`READY`, `DONE!`, `FAILED`) use CUSTOM `BlockText`: one font of digits and the letters of
  those words, five rows high at `Wide` and three rows (half blocks) at `Compact`, coloured along a ramp. Glyphora's
  `bigText` has one fixed font and no size control [R01 gap 21]. ASCII has no half blocks: there the small size is plain
  bold text, letter-spaced for words.
- Numbers: `String.format(Locale.ROOT, …)`, never the `f""` interpolator [R01 section 7]. Temperatures one decimal on
  detail screens, integers in compact layouts. Durations as `1h 12m`, under one hour `42m`, under one minute `50s`.
  Clock 24 h by default.
- Long file names use `marquee(content)` only when focused; otherwise middle-ellipsis (`benchy_PL…gcode.3mf`) computed
  with `CharWidth.substringByWidth`.

---

## 2. Screen map and navigation

### 2.1 Map

```text
                         ┌──────────── Picker / discovery (g p, or no profile) ────────────┐
                         ▼                                                                  │
 splash ─► connect ─► ┌─────────────────────────── Shell ────────────────────────────────┐ │
                      │ top bar: printer · tabs 1..0 · wifi · link state · clock          │ │
                      │ alert strip: highest-severity HMS / banner (monitor-only, stale)  │ │
                      │ ┌──────────────────────── content ───────────────────────────────┐│ │
                      │ │ 1 Dashboard   2 Job        3 Temps     4 Filament   5 Files     ││ │
                      │ │ 6 Camera      7 Control    8 Events    9 MQTT       0 Settings ─┼┼─┘
                      │ └───────────────────────────────────────────────────────────────┘│
                      │ key bar: active bindings · firmware · dev-mode state              │
                      └──────────────────────────────────────────────────────────────────┘
 overlays (screen stack): help ?  ·  command palette ctrl+p  ·  command line :  ·  confirm  ·  preflight  ·
                          slot editor  ·  temperature entry  ·  upload picker  ·  connection lost
 dashboard hero variants: skeleton · idle · preparing · running · paused · finished · failed
```

Top-level screens are **not** on the screen stack: a `Signal[ScreenId]` selects the content (cheap, keeps each screen's
state alive). Overlays use Glyphora's stack: `pushScreen(Screen(view, keys, dismissal = Dismissal.EscapeOrClickOutside,
label))` for modals, `Screen.full` only for the picker [G `Screen.scala:9-216`]. Modal screens trap focus and restore it
on pop [R01 section 8].

### 2.2 Navigation model

- **Direct**: `1`..`9`, `0` jump to a screen. **Mnemonic**: `g` then a letter (`g d` dashboard, `g j` job, `g t` temps,
  `g a` AMS/filament, `g f` files, `g c` camera, `g x` control, `g e` events, `g m` MQTT, `g s` settings, `g p` picker).
  Sequences are native: `binding("g d", …)` parses space-separated steps [G `KeySequence.scala:56-67`], and the
  which-key popup lists continuations after `g` (`whichKey = true` by default [G `TuiApp.scala:265`]).
- **Relative**: `,` previous screen, `.` next screen. `esc` closes the top overlay, else returns to the dashboard, never
  quits. `q` quits (the print is unaffected; a toast says so if a job is running, then exit after 600 ms or on a second `q`).
- **Within a screen**: `tab` / `shift+tab` cycle panels (framework focus order), `j k` / arrows move in lists,
  `h l` change value or column, `g g` / `G` top / bottom, `/` filter, `n` / `N` next / previous match, `space` mark or
  toggle, `enter` primary action, `y` yank.
- **Drill-down**: on the dashboard `enter` on a focused panel opens its screen (Nozzle -> Temps, AMS -> Filament,
  Camera -> Camera, Events -> Events).
- **Command palette** `ctrl+p`: Glyphora's built-in palette is a fuzzy filter over the *declared, active* bindings
  [G `CommandPalette.scala:15-45`]. It cannot hold free-form commands, so every action is declared as a binding (rarely
  used global actions get a two-step sequence under `;`, e.g. `; c` "cool down"), which also puts them in `?` help.
  `space` is never a leader: it is the mark/toggle key, and Glyphora rejects a key that is both a binding and the
  prefix of a sequence (section 6.8).
- **Command line** `:` (CUSTOM `chrome/CommandLine.scala`): an ex-style prompt on the key-bar row that runs the same
  picocli command tree as the CLI **inside the running session** (no second MQTT connection): `:temp set --nozzle 220`,
  `:pause`, `:files ls /cache`. Completion and history come from the injected `CommandRunner` (section 6.2) so
  `tui` does not depend on `cli`. Output of read commands opens in a scrollable output modal; mutating commands go
  through the same guard and confirm modals as keys.
- **Help** `?`: `helpOverlay(activeBindings, title)` [G `Chrome.scala` `def helpOverlay`] in a centred modal, grouped by
  screen; `/` filters.
- **Mouse** (optional, off by default because capture disables the terminal's own text selection [R01 section 8]):
  `ui.mouse = off | buttons`, `--mouse`, and Glyphora's `GLYPHORA_MOUSE` override. When on: click a tab, click a panel to
  focus, double-click to drill down, click buttons/toggles, drag sliders and the split divider, wheel in lists and logs.
  `dataTable` has no wheel behaviour upstream [R01 gap 12]; the file table adds `.onMouseEvent` paging.

Overlay mockups:

```text
╭─ Keys ───────────────────────────────────────────────────── Dashboard ─╮
│ Global                                                       Dashboard │
│   1-9 0      switch screen                     p        pause / resume │
│   g d j t f  go to dash/job/temps/files  X        stop (typed confirm) │
│   g p        printer picker               v        cycle speed profile │
│   :          command line (CLI verbs)            L        light toggle │
│   ctrl+p     command palette              ctrl+r   refresh (full push) │
│   ?          this help               enter    focus panel → its screen │
│   tab / shift+tab  next / prev panel                                   │
│   esc        back / close                                        Lists │
│   q          quit                      j k  g g  G   move, top, bottom │
│   ctrl+l     redraw                   /  n  N       filter, next, prev │
│   T          cycle theme               y             yank to clipboard │
│   M          cycle motion full/reduced/off          space         mark │
│                                                                        │
│ press any key sequence to see what it does · / to search     esc close │
╰────────────────────────────────────────────────────────────────────────╯
```

```text
╭─ Command palette ─────────────────────────────────── ctrl+p ─╮
│ ▏pau█                                                        │
│                                                              │
│ ▸ p        pause print                              Job      │
│   X        stop print…                              Job      │
│   :        pause              (CLI verb)            Command  │
│   ; c      cool down (heaters off)                  Global   │
│                                                              │
│ 5 matches · fuzzy on description        enter run  esc close │
╰──────────────────────────────────────────────────────────────╯
```

```text
 :temp set --nozzle 220█                                                                            
 ╰ temp set (--nozzle | --bed) <°C>   tab complete · ↑ history · enter run · esc cancel             
```

```text
╭─ ✓ ──────────────────────────────╮
│ Speed → Sport (124 %)            │
│ print.print_speed ack 71 ms      │
╰──────────────────────── ▁▂▃▄▅▆ ─╯
```

---

## 3. Screens

Each screen lists: purpose, mockups (120x36 then 80x24), the data source of every element, and the Glyphora building
blocks. Row budget at 120x36: 1 top bar + 1 alert strip + 33 content + 1 key bar. At 80x24: 1 top bar + 22 content +
1 key bar; while an alert is active, the alert strip takes one row, and the job panel gives up an empty one for it.

Shared chrome (all screens):

| Element | Shows | Source | Build |
|---|---|---|---|
| Top bar | profile name, tabs, Wi-Fi bars + dBm, link state word, clock | profile; `print.wifi_signal` (`"-48dBm"`, strip suffix [R03 4.9]); `LinkState`; local clock | CUSTOM `chrome/TopBar.scala` (a `row` of `line`s; Glyphora `topBar` has no per-tab styling hooks we need) |
| Alert strip | highest-severity active HMS, or banner: monitor-only (Developer Mode off), stale, SD abnormal, update available | `print.hms[]` decoded to `HMS_xxxx_xxxx_xxxx_xxxx`, severity `code >> 16` [R03 4.6]; `fun` bit 29 / `flag3 & 0x10` [R03 4.13]; `home_flag` bits 8-9 [R03 4.12] | CUSTOM `chrome/AlertStrip.scala`; text via bundled `hms_en.json` |
| Key bar | active bindings of the top screen merged over app bindings; right: model, firmware (`get_version` module `ota` `sw_ver` [R03 5]), dev-mode mark | `activeBindings` | `statusBar(activeBindings)` [G `Chrome.scala`], right part CUSTOM |

Help (`?`, golden `help-*`) lies over any screen (below 60 columns with one column of keys; what is longer than the
screen scrolls): every key that works there, and below
"Sent from here" the last five entries of the command log, newest first, each with its time, how the printer took it and
the CLI line that does the same. The panel of the Control screen will show the same log with the MQTT details.

### 3.1 Dashboard (`1`, `g d`)

Purpose: the one screen left open all day. Hero print progress, time, stage, temperatures with history, motion, AMS,
alerts, camera thumbnail, recent events.

```text
 ◆ Workshop │▐1 Dash▌ 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ▲ HMS 0300_0100_0001_0007 · <message text from bundled hms_en.json>                 [8] details  [w] wiki  [c] dismiss 
╭─ Job ──────────────────────────────────────────────────────────────── RUNNING ─╮╭─ Camera ─────────────────────── 6 ─╮
│ benchy_PLA_0.2mm.gcode.3mf                     plate 1 · local · Standard 100% ││ ▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄ │
│                                                                                ││ ░░░░░░░░░░░░▒▒▓▓██▓▓▒▒░░░░░░░░░░░░ │
│  ██████  ██████   ██  ██    Layer    142 / 225            ░░░░░░░░░░░░░░░░     ││ ░░░░░░░░░░░░░░▒▓██▓▒░░░░░░░░░░░░░░ │
│  ██           ██     ██     Left     1h 12m               ░░░░░░░░░░░░░░░░     ││ ░░░░░░░░░░░░░░░░▐▌░░░░░░░░░░░░░░░░ │
│  ██████   █████     ██      Done at  15:44                ━━━━━━━━━▼           ││ ░░░░░░░░░░░▄▄▄▄▄██▄▄▄▄░░░░░░░░░░░░ │
│  ██  ██       ██   ██       Elapsed  2h 03m               ████████████████     ││ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
│  ██████  ██████   ██  ██    Stage    ● printing           ████████████████     ││ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
│                                                          ▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔    ││ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │
│                                                                                ││ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │
│ ██████████████████████████████████████████████▓▒░····························· ││ ● live · 0.8 fps           2 s ago │
│ ✓ heat   ✓ level   ▶ print   ○ cool         layers ▕█████████████▌       ▏ 63% ││                                    │
╰────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────╯
╭─ Nozzle ──────────────────────────────╮╭─ Bed ─────────────────────────────────╮╭─ Motion ───────────────────────────╮
│ 218.4 °C          → 220 °C  ▲ heating ││  60.0 °C          → 60 °C   ● holding ││ Speed  [1] ▐2▌ [3] [4]  Standard   │
│                                       ││                                       ││        magnitude 100 %             │
│ ▕█████████████████████████ ┃        ▏ ││ ▕██████████████████████████┃        ▏ ││ Part fan  ◴  70 % ▕███████   ▏     │
│ 0             target ┃ 220        300 ││ 0                   target ┃ 60    80 ││ Heatbreak ◷ 100 % ▕██████████▏     │
│                                       ││                                       ││ Light  ● on      SD ✓   nozzle 0.4 │
│ ▁▁▂▃▄▅▆▇█████████████████████████ 10m ││ ▁▁▁▂▂▃▃▄▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅ 10m ││ Homed  X ✓ Y ✓ Z ✓   Wi-Fi -48 dBm │
│ min 24.1   max 221.0           Δ -1.6 ││ min 23.8   max 60.4             Δ 0.0 ││                                    │
╰───────────────────────────────────────╯╰───────────────────────────────────────╯╰────────────────────────────────────╯
╭─ Filament · AMS Lite ──────────────────────────────────────────────── tray A1 ─╮╭─ Events ─────────────────────── 8 ─╮
│  ╭─ A1 ──────╮  ╭─ A2 ──────╮  ╭─ A3 ──────╮  ╭─ A4 ──────╮    ╭─ EXT ─────╮   ││ 14:31 ● layer 142 / 225            │
│  │ ████████ │  │ ▓▓▓▓▓▓▓▓ │  │ ▒▒▒▒▒▒▒▒ │  │ ╌╌╌╌╌╌╌╌ │    │ ░░░░░░░░ │        ││ 14:20 ◆ filament A2 → A1           │
│  │ ████████ │  │ ▓▓▓▓▓▓▓▓ │  │ ▒▒▒▒▒▒▒▒ │  │ ╌╌╌╌╌╌╌╌ │    │ ░░░░░░░░ │        ││ 14:02 ▲ HMS cleared 0300_8004      │
│  │ PLA      │  │ PLA      │  │ PETG     │  │ empty    │    │ TPU      │        ││ 13:58 ● speed → Standard           │
│  │ #F5A623  │  │ #1E88E5  │  │ #2E2E2E  │  │          │    │ #FFFFFF  │        ││ 12:29 ▶ print started              │
│  │ ▕███▌▏72 │  │ ▕██  ▏40 │  │ ▕███▊▏95 │  │          │    │ no RFID  │        ││ 12:27 ● auto bed leveling          │
│  ╰──────────╯  ╰──────────╯  ╰──────────╯  ╰──────────╯    ╰──────────╯        ││ 12:26 ↑ upload done 2.1 MB         │
│       ▲ feeding                                            auto-refill ✓       ││ 12:25 ● connected (full push)      │
│                                                                                ││                 8 events · [8] all │
╰────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────╯
 ? help  : cmd  ^P palette  p pause  X stop  v speed  L light  ^R refresh  q quit      A1 mini · fw 01.08.01.00 · dev ✓ 
```

```text
 ◆ Workshop │▐1 Dash▌ 2 3 4 5 6 7 8 9 0                     │ ▂▄▆█ ● LIVE 14:32 
╭─ Job ────────────────────────────────────────────────────────────── RUNNING ─╮
│ benchy_PLA_0.2mm.gcode.3mf                             ▶ printing · Standard │
│                                                                              │
│  63 %  █████████████████████████████████████████▓▒░························· │
│                                                                              │
│ Layer 142/225 ▕█████████▌     ▏                     1h 12m left · done 15:44 │
│ ✓ heat  ✓ level  ▶ print  ○ cool                              elapsed 2h 03m │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Nozzle ────────────────╮╭─ Bed ───────────────────╮╭─ Motion ───────────────╮
│ 218.4°C         → 220 ▲ ││ 60.0°C           → 60 ● ││ Speed  ▐2▌ Standard    │
│ ▕███████████████┃     ▏ ││ ▕████████████████┃    ▏ ││ Fan ◴ 70%  HB ◷ 100%   │
│ ▁▁▂▃▄▅▆▇███████████████ ││ ▁▁▁▂▂▃▃▄▅▅▅▅▅▅▅▅▅▅▅▅▅▅▅ ││ Light ●    SD ✓ -48dBm │
│ 0                   300 ││ 0                    80 ││ Homed X✓ Y✓ Z✓         │
╰─────────────────────────╯╰─────────────────────────╯╰────────────────────────╯
╭─ Filament · AMS Lite ────────────────────────╮╭─ Events ───────────────── 8 ─╮
│  A1▲      A2       A3       A4       EXT     ││ 14:31 ● layer 142/225        │
│  ████     ▓▓▓▓     ▒▒▒▒     ╌╌╌╌     ░░░░    ││ 14:20 ◆ filament A2→A1       │
│  PLA      PLA      PETG     empty    TPU     ││ 14:02 ▲ HMS cleared          │
│  72%      40%      95%               ?       ││ 13:58 ● speed Standard       │
│  #F5A623  #1E88E5  #2E2E2E           #FFFFFF ││ 12:29 ▶ print started        │
╰──────────────────────────────────────────────╯╰──────────────────────────────╯
 ? help  : cmd  p pause  X stop  v speed  L light  q quit                       
```

**As built for v0.1** (golden frames `tui/test/resources/golden/dashboard-*.txt`; the camera is backlog, so its column is
free): at `Wide` the left part holds Job (13 rows), Nozzle and Bed side by side, and Filament (10 rows); the right part
(38 columns) holds Motion beside Job and Events below it, so that one seam runs through the screen. What a taller
terminal adds, the job with its build view and the temperatures share. The tabs of screens that do not exist yet are
faint. The layer bar is left out: with the percent, the hero bar, the layer count and the build view it said the same a
fifth time. The sparkline has the scale of the gauge above it, a bright crest and a darker body. A sentence such as the
text of an error wraps, in the job panel and in the events; the events show it to the end. A name that is too long
loses its middle. A state without a job that is not idle, such as `INIT`, is shown by its own name and never as READY.
Without Developer Mode the idle panel does not suggest `bambu print`. A question, the help and the word about a lost
connection fit the smallest screen: the text gives way to the line that says how to answer.

| Element | Source field(s) | Notes |
|---|---|---|
| Job name | `subtask_name`, fallback `gcode_file` [R03 4.1] | never overwritten after FINISH/FAILED [R02 7.4] |
| State word (title right) | `gcode_state` | unknown values shown verbatim |
| Big percent + hero bar | `mc_percent`; forced to 0 during `PREPARE`/`SLICING` [R03 4.1] | tweened (A04), shimmer (A05) |
| Layer n / N, layer bar | `layer_num`, `total_layer_num` | |
| Left / Done at | `mc_remaining_time` (minutes); finish = now + remaining, recomputed each minute | "≈" prefix; drift shown on the Job screen |
| Elapsed | now − `gcode_start_time` (unix seconds, string) | if absent: since the UI observed `* -> RUNNING` |
| Stage | `stg_cur` mapped through the 80-code table, gated on `gcode_state` (the A1 mock reports `stg_cur 0` while IDLE) [R03 4.2] | unknown code: `stage <n>` |
| Stage breadcrumbs (`heat / level / print / cool`) | derived buckets of `stg_cur` (2, 7, 54 = heat; 1, 47, 48 = level; 0 = print; 50 = cool); once a job has levelled, heating up again stays in `level` (`Derive.step`) | |
| Build view | `layer_num / total_layer_num`; optional plate thumbnail (`Metadata/plate_N.png` from the cached 3MF or `/data/Metadata` on the SD [R04 1.3 #5, UNVERIFIED on A1 mini]) | CUSTOM `BuildView`, A06 |
| Speed in title | `spd_lvl` name + `spd_mag` % (show the reported number, never a hard-coded table [R03 4.5]) | |
| Nozzle / Bed value, target, gauge with target marker | `nozzle_temper`, `nozzle_target_temper`, `bed_temper`, `bed_target_temper`; prefer `device.*` when present [R03 4.3] | gauge range 0..300 and 0..80 (A1 mini limits [R03 8.2]) |
| Heating / holding / cooling word | derived: target > 0 and actual < target − 2 = heating; within ±2 = holding; target = 0 and actual > 45 = cooling | drives A07 |
| Sparkline (10 min) | UI-side ring buffer sampled at 1 Hz from the snapshot | `Sparkline.ofReadings` draws gaps for stale samples [G `Sparkline.scala`] |
| Part fan / heatbreak | `cooling_fan_speed`, `heatbreak_fan_speed`: string 0..15 -> percent rounded up to 10 [R03 4.4] | `big_fan1/2` hidden on A1 mini |
| Light | `lights_report[node=chamber_light].mode` | |
| SD | `home_flag` bits 8-9 | none / normal / abnormal / read-only |
| Nozzle size | `nozzle_diameter`, `nozzle_type` | |
| Homed | `home_flag` bits 0-2 | |
| AMS slots | `ams.ams[0].tray[0..3]`: `tray_type`, `tray_color`, `remain`, `tray_sub_brands`; `ams.tray_now` (active; 254 external, 255 none); `vt_tray` / `vir_slot` for EXT [R03 4.7, 4.8] | unit kind from `get_version` module `ams_f1/0`; no AMS = only the EXT card, centred |
| Auto-refill | `home_flag` bit 10 | |
| Camera thumbnail | TLS :6000 JPEG stream [R04 2.1] | one connection per process; thumbnail policy in section 3.6 |
| Events | UI event log (section 3.8) | last 8 |

Build: `responsive { size => … }` [G `ElementFactories.scala:1019`] choosing a layout class (section 6.7);
`grid(...).areas(...)` for the wide layout; panels `.rounded`; `memo(deps*)` [G `ElementFactories.scala:220`] around the
AMS strip and events list so clock-driven repaints of the hero do not rebuild them.

### 3.2 Job detail and controls (`2`, `g j`)

Purpose: everything about the running job, and the job-level controls.

```text
 ◆ Workshop │ 1 Dash▐2 Job▌ 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Job ──────────────────────────────────────────────────────── RUNNING ─╮╭─ Controls ─────────────────────────────────╮
│ benchy_PLA_0.2mm                                                  63 % ││   ╭──────────╮  ╭──────────╮  ╭──────────╮ │
│ ████████████████████████████████████████████▓▒░······················· ││   │ p  Pause │  │ r Resume │  │ X  Stop  │ │
│                                                                        ││   ╰──────────╯  ╰──────────╯  ╰──────────╯ │
│ ░░░░░░░░░░░░░░░░░░░░   File      /cache/benchy_PLA_0.2mm.gcode.3mf     ││     ready      when paused   typed confirm │
│ ░░░░░░░▄▄▄▄░░░░░░░░░   Plate     1 of 1    type  local                 ││                                            │
│ ░░░░░░▐████▌░░░░░░░░   Started   12:29     elapsed 2h 03m              ││ Speed profile                      v cycle │
│ ░░▄▄▄▄█████████▄▄░░░   Remaining 1h 12m    done at 15:44               ││   ○ 1 Silent      50 %                     │
│ ░░▀█████████████▀░░░   Layer     142 / 225 (63 %)                      ││   ● 2 Standard   100 %   ◀ active          │
│ ░░░░▀▀▀▀▀▀▀▀▀▀▀░░░░░   G-code    line 184 203                          ││   ○ 3 Sport      124 %                     │
│ ░░░░░░░░░░░░░░░░░░░░   Estimate  3h 14m · 23.4 g (slice_info)          ││   ○ 4 Ludicrous  166 %                     │
│                                                                        │╰────────────────────────────────────────────╯
│ plate_1.png via 3MF cache       i fetch metadata  o open file on Files │╭─ Print options ────────────────────────────╮
╰────────────────────────────────────────────────────────────────────────╯│ [x] Timelapse (ipcam.timelapse)            │
╭─ Stages ───────────────────────────────────────────────────────────────╮│ [x] Auto-recover step loss                 │
│ ✓ heatbed preheating ─ ✓ auto bed leveling ─ ✓ heating hotend          ││ [ ] Filament tangle detect                 │
│ ─ ✓ cleaning nozzle tip ─ ▶ printing ─ ○ (finish)                      ││ [x] Prompt sound                           │
│                                                                        ││ [x] AMS auto-refill                        │
│ stg_cur 0 · sub-stage 0                   current since 12:41 (1h 51m) ││                                            │
│                                                                        ││ space toggle        one command per change │
╰────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────────────╯
╭─ Objects ────────────────────────────────────────────── 3 · 1 skipped ─╮╭─ Progress curve ───────────────────────────╮
│   ID   Object                               State                      ││ 100┤                            ╭┄┄┄ proj. │
│ ▸ 206  hull.stl                             printing                   ││    │                        ╭┄┄┄╯          │
│   311  chimney.stl                          printing                   ││  63┤┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄●┄┄╯              │
│   312  nameplate.stl                        ✗ skipped                  ││    │               ╭─────╯                 │
│                                                                        ││    │        ╭──────╯                       │
│                                                                        ││    │  ╭─────╯                              │
│                                                                        ││   0┼──╯─────┬─────────┬─────────┬──────    │
│                                                                        ││    12:29   13:30     14:32     15:44       │
│ space mark   K skip marked (confirm)            label_object_enabled ✓ ││                                            │
│                                                                        ││ rate 0.52 %/min           ETA drift +4 min │
╰────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────────────╯
 ? help  : cmd  ^P palette  p pause/resume  X stop  v speed  K skip  i info  esc back                             dev ✓ 
```

```text
 ◆ Workshop │ 1▐2 Job▌ 3 4 5 6 7 8 9 0                      │ ▂▄▆█ ● LIVE 14:32 
╭─ Job ────────────────────────────────────────────────────────────────────────╮
│ benchy_PLA_0.2mm.gcode.3mf                                           RUNNING │
│  63 %  █████████████████████████████████████████▓▒░························· │
│ Layer 142/225 · line 184 203                        1h 12m left · done 15:44 │
│ ✓ preheat ✓ level ✓ hotend ▶ printing                          started 12:29 │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Controls ─────────────────────────────╮╭─ Objects ────────────────────── 3 ─╮
│ [ p Pause ] [ r Resume ] [ X Stop ]    ││   ID   Object            State     │
│                                        ││ ▸ 206  hull.stl          printing  │
│ Speed  ○1 Silent  ●2 Standard          ││   311  chimney.stl       printing  │
│        ○3 Sport   ○4 Ludicrous         ││   312  nameplate.stl     ✗ skipped │
│                                        ││                                    │
│ [x] Timelapse   [x] Auto-recover       ││                                    │
│ [ ] Tangle det. [x] Sound              ││ space mark  K skip marked          │
╰────────────────────────────────────────╯╰────────────────────────────────────╯
╭─ Stages ─────────────────────────────────────────────────────────────────────╮
│ ✓ heatbed preheating ─ ✓ auto bed leveling ─ ✓ heating hotend ─ ▶ printing   │
│                                                                              │
│                                                                              │
│ stg_cur 0                                                current since 12:41 │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  p pause/resume  X stop  v speed  K skip  esc back                      
```

Stop confirmation (a sketch: title, consequence and word are those of core's `ConfirmRequest`, as in the CLI; core returns `ConfirmStyle.TypedWord("stop")`; `Dismissal.Escape`; focus starts in the input,
`enter` is inert until the text equals the word core supplied):

```text
┏━ Stop print? ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓
┃                                                          ┃
┃                benchy_PLA_0.2mm.gcode.3mf                ┃
┃       63 %  ·  layer 142 / 225  ·  2h 03m elapsed        ┃
┃                                                          ┃
┃   Stopping cannot be undone. The job cannot be resumed   ┃
┃   and the part on the bed will be incomplete.            ┃
┃                                                          ┃
┃   Type  stop  to confirm:  ▏stop█                        ┃
┃                                                          ┃
┃    [ Enter  Stop print ]      [ Esc  Keep printing ]     ┃
┃                                                          ┃
┃   sends print.stop (QoS 1) · CLI: bambu stop -y          ┃
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
```

**As built for v0.1** (golden frames `tui/test/resources/golden/job-*.txt`): the panel of the dashboard with more facts
in it; the speeds as a stair with the current one raised (`v`, `V`); the stages from top to bottom, each with the time
it took; the time per layer as columns; and the options that the printer reports, read only. It looks like this:

```text
 ◆ demo │  1  2 Job  3  5  8                                │ ▂▄▆█ ● LIVE 12:10
╭─ Job ──────────────────────────────────────────────────────────── ▶ RUNNING ─╮
│ benchy                                      plate 1 · local · Standard 100 % │
│                                                                              │
│ █ █ ▀ █   Layer 11 / 225                          1h 48m left · done ≈ 13:58 │
│ ▀▀█ ▄▀    ██▋······························································· │
│   ▀ ▀ ▀   ● printing                                              elapsed 5m │
│                                                                              │
│ ✔ heat   ✔ level   ▶ print   ○ cool                                          │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Stages ───────────────────────────────────────╮╭─ Speed ───── v up  V down ─╮
│ … 2 earlier                                    ││  1  Silent    ───          │
│ ✔ auto bed leveling                         1m ││  2  Standard  ━━━━━━       │
│ ✔ heating hotend                        1m 10s ││  3  Sport     ─────────    │
│ ✔ cleaning nozzle tip                      12s ││  4  Ludicrous ──────────── │
│ ✔ changing filament                     1m 11s │╰────────────────────────────╯
│ ▶ printing                         since 12:05 │╭─ Options ────── read only ─╮
╰────────────────────────────────────────────────╯│ Timelapse            off ○ │
╭─ Layers ────────────── time per layer, 9 seen ─╮│ Recording            off ○ │
│ 30s                ███████████████████████████ ││ Step loss recovery    on ● │
│ 0s      ···········███████████████████████████ ││ Filament auto-refill  on ● │
│ last 30s · average 30s · slowest 30s           ││ Sounds               off ○ │
╰────────────────────────────────────────────────╯╰────────────────────────────╯
 p pause  X stop  v speed  L light  ^R refresh  ? help  q quit            dev ✔
```

What differs from the full design, and why:

- **Stages** (`widgets/StageTrack.scala`): those that were seen, not the planned ones. Core does not read `stg`, and
  what the printer lists there for an A1 mini is not known. `state/ProgressHistory.scala` collects them from the reports;
  what came before the TUI was started is marked as not seen. The spinner (A14) turns only while the job is prepared.
- **Layers** instead of the progress curve: how long each layer took says more about a print than a line that always goes
  up, and it needs no prediction of our own. Pauses are not part of it; when several layers come in one report they share
  the time.
- No buttons: the key bar has the same keys, and the mouse is off by default. No estimate, thumbnail, objects or
  skipping (`i`, `o`, `K`): they need the 3MF of the job and are backlog. Options cannot be changed here (backlog); only
  what the printer reports is listed, `xcam` keys under their own names.

| Element | Source / command | Notes |
|---|---|---|
| File, plate, type | `gcode_file`, `plate_idx`, `print_type` | |
| G-code line | `mc_print_line_number` | |
| Estimate, weight, thumbnail, objects | 3MF `Metadata/slice_info.config` (`prediction` s, `weight` g, `<object identify_id name skipped>`), `Metadata/plate_N.png` [R04 4.2-4.3] | available when the job was started from this tool (3MF cached) or after `i` downloads it; otherwise `—` |
| Stage track | `stg` (planned stage list) + `stg_cur` | wraps; current stage has a spinner (A14) |
| Objects / skip | `s_obj` (skipped ids); command `print.skip_objects {obj_list}` [R03 6.3] | only when `label_object_enabled`; `K` asks y/N naming the objects; irreversible for this job |
| Pause | `print.pause` (core `Pause`, tier safe) | one key, `p`, sent at once; toast "paused · p resumes". No confirmation and no double press: pausing must be the fastest action on the screen |
| Resume | `print.resume` (core `Resume`, tier caution) | `p` while `PAUSE`; sent at once unless an HMS or `print_error` is active, then core returns a y/N request whose text shows the error first ("fix the cause, then resume") [R03 8.2] |
| Stop | `print.stop` (QoS 1) | modal above |
| Speed profile | `print.print_speed param "1".."4"` [R03 6.2]; state `spd_lvl`, `spd_mag` | safe tier, one key (`v` cycles, `V` back), only while a job is active; percentages in the mockup are the commonly quoted ones, the UI prints `spd_mag` |
| Print options | `ipcam.timelapse` via `camera.ipcam_timelapse`; `print_option` keys `auto_recovery`, `filament_tangle_detect`, `sound_enable`, `auto_switch_filament` (one key per message) [R03 6.10, 6.12]; state from `home_flag` bits 4, 10, 17, 19 and `ipcam` | only keys the printer reports are listed |
| Progress curve | UI-side samples of (`time`, `mc_percent`); projection = line through the last 10 min; "ETA drift" = current finish − finish predicted at job start | CUSTOM `TimeChart` on `chart(...)` |

### 3.3 Temperature graphs (`3`, `g t`)

```text
 ◆ Workshop │ 1 Dash 2 Job▐3 Temps▌ 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Temperature history ───────────────────────────────────────────────────────────────── 2 h · 1 sample/s · ring 7200 ─╮
│ 300┤                                                                                                                 │
│     │                                                                                                                │
│ 250┤                                                                                                                 │
│     │┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄ nozzle target 220  │
│ 200┤          ╭───────╮╭──────────────────────────────────────────────────────────────────────── nozzle 218.4        │
│     │        ╭─╯       ╰╯                                                                                            │
│ 150┤      ╭─╯                                                                                                        │
│     │    ╭─╯                                                                                                         │
│ 100┤   ╭─╯                                                                                                           │
│     │┄┄┄╭╯┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄ bed target 60      │
│  50┤  ╭╯ ╭━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━ bed 60.0           │
│     │╭━╯━╯                                                                                                           │
│   0┼┴─────────┬───────────────────┬───────────────────┬───────────────────┬───────────────────┬─────────             │
│     12:25     12:45               13:15               13:45               14:15           now 14:32                  │
│                                                                                                                      │
│ ── nozzle   ━━ bed   ┄┄ targets   ▲ heating bands shaded           window ◀ 2h ▶   [ ] 10m  [ ] 30m  [x] 2h  [ ] all │
│                                                                                                                      │
│                                                                                                                      │
│                                                                                                                      │
│                                                                                                                      │
╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯
╭─ Nozzle ───────────────────────── n ─╮╭─ Bed ──────────────────────────── b ─╮╭─ Presets ────────────────────────────╮
│ 218.4 °C               target 220 °C ││ 60.0 °C                 target 60 °C ││   1  PLA      220 / 60               │
│                                      ││                                      ││   2  PETG     250 / 70               │
│ ▕█████████████████████████┃        ▏ ││ ▕██████████████████████████┃       ▏ ││   3  TPU      230 / 35               │
│ 0                            max 300 ││ 0                             max 80 ││   4  Custom…  (settings)             │
│                                      ││                                      ││                                      │
│ Set  ▏220  ▕ °C   0-300              ││ Set  ▏60   ▕ °C   0-80               ││   0  Cool down (both off)            │
│ enter apply   0 off           +/- 5° ││ enter apply   0 off           +/- 5° ││                                      │
│                                      ││                                      ││ ! Changing targets while RUNNING     │
│ rate +0.0 °C/s  stable ±2 for 1h 50m ││ rate +0.0 °C/s  stable ±1 for 1h 55m ││   needs --force style confirm.       │
╰──────────────────────────────────────╯╰──────────────────────────────────────╯╰──────────────────────────────────────╯
 ? help  : cmd  ^P palette  n nozzle  b bed  P preset  c cool down  [ ] window  e export CSV  esc back            dev ✓ 
```

```text
 ◆ Workshop │ 1 2▐3 Temps▌ 4 5 6 7 8 9 0                    │ ▂▄▆█ ● LIVE 14:32 
╭─ Temperature history ────────────────────────────────────────────────── 2 h ─╮
│ 300┤                                                                         │
│     │┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄ tgt 220    │
│ 200┤      ╭────╮╭──────────────────────────────────────────── 218.4          │
│     │    ╭─╯    ╰╯                                                           │
│ 100┤  ╭─╯                                                                    │
│     │┄╭╯┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄ tgt 60     │
│     │╭╯╭━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━ 60.0         │
│   0┼┴─────────┬───────────────┬───────────────┬──────────────                │
│     12:25     13:00           13:45           14:32                          │
│ ── nozzle  ━━ bed  ┄┄ targets                                 [ ] 10m [x] 2h │
│                                                                              │
│                                                                              │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Nozzle ─────────────────────── n ─╮╭─ Bed ────────────────────────────── b ─╮
│ 218.4 °C                   → 220 ▲ ││ 60.0 °C                       → 60 ●   │
│ ▕███████████████████████┃        ▏ ││ ▕██████████████████████████┃       ▏   │
│ Set ▏220  ▕ °C  0-300              ││ Set ▏60   ▕ °C  0-80                   │
│ enter apply  0 off  +/- 5°         ││ enter apply  0 off  +/- 5°             │
│ P presets: PLA  PETG  TPU          ││ c cool down (both off)                 │
╰────────────────────────────────────╯╰────────────────────────────────────────╯
 ? help  n nozzle  b bed  P preset  c cool  [ ] window  esc back                
```

**As built for v0.1** (golden frames `tui/test/resources/golden/temps-*.txt`), and where a target is typed:

```text
 ◆ demo │  1  2  3 Temps  5  8                              │ ▂▄▆█ ● LIVE 12:10
╭─ Temperature history ─────────────────────────────────── [  10m  30m  2h  ] ─╮
│ 300 · · · · · · · · · · · · · · · · · · · · · · · · · · · · · ·              │
│                                                                              │
│                                                                              │
│                   ╌╌╌╌╌╌⢰⠒⠒⠒⠒⠒⠒⠒⠒⠋⠓⠒⠒⠒⠒⠋⠓⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒⠒ nozzle 220.1 │
│ 200 · · · · · · · · · ·⢸⠉ · · · · · · · · · · · · · · · · · · ·              │
│                       ⢰⠚                                                     │
│                      ⢠⠼                                                      │
│ 100 · · · · · · · · ⢠⠼· · · · · · · · · · · · · · · · · · · · ·              │
│                    ⢀⣸                                                        │
│     ╌╌╌╌⢀⣠⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤⠤ bed 59.9     │
│     ⠠⠴⠒⠚⠉⣀⣀⣀⣀⣀⣀⣀⣀⣀⣸⠉                                                         │
│   0 · · · · · · · · · · · · · · · · · · · · · · · · · · · · · ·              │
│     12:00                      12:05                        now              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Nozzle ───────────────── ● holding ─╮╭─ Bed ──────────────────── ● holding ─╮
│ 220.1 °C                    → 220 °C ││ 59.9 °C                      → 60 °C │
│ ▕████████████████████████┃         ▏ ││ ▕█████████████████████████┃        ▏ │
│ 0                        ↑ 220   300 ││ 0                         ↑ 60    80 │
│ rate 0.0 °C/s                        ││ rate 0.0 °C/s                        │
│ min 26.2   max 220.2             10m ││ min 30.5   max 60.4              10m │
╰──────────────────────────────────────╯╰──────────────────────────────────────╯
 n nozzle  b bed  P preset  c cool  p pause  X stop  v speed  L light  q quit
```

```text
 ◆ demo │  1  2  3 Temps  5  8                              │ ▂▄▆█ ● IDLE 12:00
╭─ Temperature history ─────────────────────────────────── [  10m  30m  2h  ] ─╮
│ 300 · · · · · · · · · · · · · · · · · · · · · · · · · · · · · ·              │
│                                                                              │
│                                                                              │
│                                                                              │
│ 200 · · · · · · · · · · · · · · · · · · · · · · · · · · · · · ·              │
│                                                                              │
│              ╭─ Set nozzle ───────────────────────────────────╮              │
│ 100 · · · · ·│ New target  250█ °C                now 26.2 °C │              │
│              │                                                │              │
│              │ ▕███▉                                ┃       ▏ │ nozzle 26.2  │
│              │ 0                                    ↑ 250 300 │ bed 25.5     │
│   0 · · · · ·│ + and - change it by 5                         │              │
│     11:50    │                                                │              │
╰──────────────│ enter set   esc cancel                         │──────────────╯
╭─ Nozzle ─────╰────────────────────────────────────────────────╯────── ○ off ─╮
│ 26.2 °C                        → off ││ 25.5 °C                        → off │
│ ▕███                               ▏ ││ ▕██████████▉                       ▏ │
│ 0                                300 ││ 0                                 80 │
│ rate 0.0 °C/s                        ││ rate 0.0 °C/s                        │
│ min 26.2   max 26.2              10m ││ min 25.5   max 25.5              10m │
╰──────────────────────────────────────╯╰──────────────────────────────────────╯
 enter set  esc cancel                         A1 mini · fw 01.08.01.00 · dev ✔
```

What differs from the full design, and why:

- The target is typed in a sheet over the screen (`chrome/HeatEntry.scala`), not in the panel: digits always navigate on
  a screen (section 6.8), and there they are free. `enter` hands the number to the guard. What core refuses stays on the
  sheet with the reason, so that it can be corrected. A printer that takes no commands does not get as far as the sheet.
- Windows of 10 min, 30 min and 2 h, which is what the ring holds; no "all", and no CSV export (backlog).
- No "stable for": the lines show it. The rate is that of the last 30 s.
- A preset (`P`, then its number, or the arrows and `enter`) sends the bed first and the nozzle once the printer has
  taken that. A no to the question about the first ends it. `c` works the same way during a job.
- A scale of 0 to 300 °C for both lines, drawn by `widgets/TimeChart.scala` with braille dots, and with one symbol per
  cell in ASCII. The value stands at the end of its line, so there is no legend.

| Element | Source / command | Notes |
|---|---|---|
| History chart | UI ring buffer: 1 sample/s, 7200 samples (2 h) of nozzle, bed and both targets; older data is downsampled to 1 sample/10 s for the "all" window (job lifetime, capped at 24 h) | `chart(datasets, xBounds, yBounds, options)` with `GraphType.Line`, braille resolution [G `Chart.scala`]; time axis labels and rolling window are CUSTOM (`widgets/TimeChart.scala`; Glyphora gap 8, UPSTREAM) |
| Window `[` `]` | UI state | 10 min / 30 min / 2 h |
| Set nozzle / bed | capability-ordered: `print.set_nozzle_temp {extruder_index 0, target_temp}` / `print.set_bed_temp {temp}` when `fun` bit 39 says so, else `gcode_line "M104 S…\n"` / `"M140 S…\n"`; success = `*_target_temper` changes in a later delta [R03 6.4, UNVERIFIED which path current firmware honours] | input `numberInput` clamped 0..300 / 0..80 (the hard limits; core also asks y/N above the soft maximum 280 / 70 and whenever a job is active) |
| Presets `P` | config `presets` (10-arch §14.3; defaults `pla` 220/60, `petg` 250/70, `tpu` 230/35), the same table `bambu temp preheat` uses | a list overlay; two commands, bed first |
| Cool down `c` | core `Cooldown` (`M104 S0\nM140 S0\n`) | safe when idle; while a job is active the TUI sends the two set-temperature commands instead, which ask y/N |
| Rate, stable-for | derived from the ring buffer | |
| Export `e` | writes CSV of the ring buffer to `$XDG_DATA_HOME/…/temps-<ts>.csv` | off the render thread |

No chamber series: the A1 mini has no chamber sensor (the A1 mock reports a constant 5) [R03 4.3].

### 3.4 Filament / AMS (`4`, `g a`)

```text
 ◆ Workshop │ 1 Dash 2 Job 3 Temps▐4 Filament▌ 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ AMS Lite · unit 0 ────────────────────────────────────────────── 3 of 4 loaded ─╮╭─ Actions ────────────────────────╮
│  ┏━ A1 ━━━━━━━━━━━┓  ╭─ A2 ───────────╮  ╭─ A3 ───────────╮  ╭─ A4 ───────────╮  ││ enter  Load selected slot        │
│  ┃ ██████████████ ┃  │ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │  │ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │  │ ╌╌╌╌╌╌╌╌╌╌╌╌╌╌ │  ││ u      Unload                    │
│  ┃ ██████████████ ┃  │ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │  │ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │  │ ╌╌╌╌╌╌╌╌╌╌╌╌╌╌ │  ││ e      Edit slot (type, colour)  │
│  ┃ ██████████████ ┃  │ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │  │ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │  │ ╌╌╌╌╌╌╌╌╌╌╌╌╌╌ │  ││ R      Re-read RFID              │
│  ┃ PLA            ┃  │ PLA            │  │ PETG           │  │ empty          │  ││ c      Continue / retry          │
│  ┃ Bambu Basic    ┃  │ Generic PLA    │  │ Bambu Basic    │  │                │  ││ a      Abort filament change     │
│  ┃ #F5A623FF      ┃  │ #1E88E5FF      │  │ #2E2E2EFF      │  │                │  ││                                  │
│  ┃ ▕███████▏ 72 % ┃  │ ▕████   ▏ 40 % │  │ ▕██████▊▏ 95 % │  │                │  ││ ! load/unload are idle-only      │
│  ┃ 190-240 °C     ┃  │ 190-240 °C     │  │ 230-260 °C     │  │                │  ││   (locked while RUNNING)         │
│  ┃ GFA00          ┃  │ GFL99          │  │ GFG00          │  │                │  ││                                  │
│  ┃ RFID ✓         ┃  │ no RFID        │  │ RFID ✓         │  │                │  │╰──────────────────────────────────╯
│  ┃ K 0.020        ┃  │ K 0.020        │  │ K 0.035        │  │                │  │╭─ AMS options ────────────────────╮
│  ┗━━━━━━━━━━━━━━━━┛  ╰────────────────╯  ╰────────────────╯  ╰────────────────╯  ││ [x] Auto-refill (backup spool)   │
│                                                                                  ││ [x] Read RFID on insert          │
│  ▲ A1 feeding the toolhead (tray_now 0)                  filament at toolhead ✓  ││ [x] Read RFID on power-on        │
│                                                                                  ││ [x] Calibrate remaining          │
│  h/l select slot · e edit · enter load                        tray_exist_bits 7  ││                                  │
╰──────────────────────────────────────────────────────────────────────────────────╯│ space toggle                     │
╭─ Filament change ────────────────────────────────────────────────── in progress ─╮│                                  │
│   heat nozzle ━━ cut ━━ pull back ━━ push new ━━ purge ━━ check                  │╰──────────────────────────────────╯
│        ✓          ✓        ✓            ▶          ○         ○                   │╭─ Unit ───────────────────────────╮
│   A2 → A1 · step 4 of 6 · pushing new filament                ams_status 0x0105  ││ Module    ams_f1/0               │
│                                                                                  ││ Hardware  AMS_F102               │
╰──────────────────────────────────────────────────────────────────────────────────╯│ Firmware  00.00.07.89            │
╭─ External spool ─────────────────────────────────────────────────── vt_tray 254 ─╮│ Kind      AMS Lite (4 slots)     │
│  ░░░░░░  TPU 95A · Generic TPU (GFU99) · #FFFFFFFF                   200-250 °C  ││ Humidity  n/a (no sensor)        │
│  ░░░░░░  no RFID · remaining unknown · K 0.020              E edit   enter load  ││ Temp      n/a                    │
│                                                                                  ││ RFID      idle                   │
│                                                                                  ││ Backup    A1 ⇄ A2 (same PLA)     │
│                                                                                  ││                                  │
│                                                                                  ││ from get_version + print.ams     │
╰──────────────────────────────────────────────────────────────────────────────────╯╰──────────────────────────────────╯
 ? help  : cmd  ^P palette  h/l slot  enter load  u unload  e edit  R rfid  c continue  esc back                  dev ✓ 
```

```text
 ◆ Workshop │ 1 2 3▐4 Filament▌ 5 6 7 8 9 0                 │ ▂▄▆█ ● LIVE 14:32 
╭─ Filament ─────────────────────────────────────────────────── 3 of 4 loaded ─╮
│    Slot  Colour       Type   Brand              Left   Nozzle     RFID       │
│ ▸▲ A1    ████ #F5A623 PLA    Bambu PLA Basic    72 %   190-240    ✓          │
│    A2    ▓▓▓▓ #1E88E5 PLA    Generic PLA        40 %   190-240    —          │
│    A3    ▒▒▒▒ #2E2E2E PETG   Bambu PETG Basic   95 %   230-260    ✓          │
│    A4    ╌╌╌╌         empty                                                  │
│    EXT   ░░░░ #FFFFFF TPU    Generic TPU         ?     200-250    —          │
│                                                                              │
│ ▲ = feeding toolhead · filament at toolhead ✓              AMS Lite ams_f1/0 │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Filament change ────────────────────────────────────────────── in progress ─╮
│ heat ━ cut ━ pull back ━ push new ━ purge ━ check                            │
│  ✓     ✓       ✓          ▶         ○       ○                                │
│ A2 → A1 · step 4/6 · pushing new filament                             0x0105 │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ AMS options ────────────────────────────────────────────────────────────────╮
│ [x] Auto-refill  [x] RFID on insert  [x] RFID on power-on       space toggle │
│ [x] Calibrate remaining                                                      │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  j/k slot  enter load  u unload  e edit  R rfid  c continue             
```

| Element | Source / command | Notes |
|---|---|---|
| Slot card: colour, type, brand, remaining, nozzle range, profile id, RFID, K | tray `tray_color`, `tray_type`, `tray_sub_brands`, `remain` (-1 unknown), `nozzle_temp_min/max`, `tray_info_idx`, `tray_uuid` (all zeros = no RFID), `k` [R03 4.7] | active slot has a thick border in `accent` and the feed animation (A13) |
| Empty slot | tray with only `{"id"}` in a full message, or bit clear in `tray_exist_bits` | |
| Unit facts | `get_version` module `ams_f1/0` (`hw_ver` like `AMS_F102`, `sw_ver`); humidity and temperature only when the unit reports real values (`humidity_raw`), AMS Lite has no sensor [R03 4.7] | on newer firmware the unit can be an AMS 2 Pro / HT: detect, do not assume |
| Filament at toolhead | `hw_switch_state` non-zero | |
| Filament change stepper | `ams_status` high byte 0x01, low byte = step (0x02 heat, 0x03 cut, 0x04 pull back, 0x05/0x06 push, 0x07 purge, 0x08/0x0B check) [R03 4.7] | A14 |
| Load | `print.ams_change_filament {ams_id, slot_id, target, curr_temp, tar_temp}` [R03 6.8] | idle-only; `tar_temp` from the slot's `nozzle_temp_max` clamp |
| Unload | same with `slot_id 255, target 255` | idle-only |
| External spool load/unload | `target` 254 vs 255 conflicts between sources [R03 6.8, open question 8] | **disabled until verified on hardware**; the card says "use the printer screen" |
| Continue / retry / abort | `print.ams_control param done / resume / abort` | shown only while a filament operation waits (e.g. `print_error` `0x07FF8007`) |
| Edit slot | `print.ams_filament_setting {…}` then `extrusion_cali_sel` [R03 6.8] | modal `modals/SlotEditor.scala`: type `select`, brand from bundled `filaments.json` ids, colour `colorPicker` + hex input, temps `numberInput` |
| Re-read RFID | `print.ams_get_rfid` (A1 firmware >= 01.06.00.00) | hidden on older firmware |
| AMS options | `print.ams_user_setting {startup_read_option, tray_read_option, calibrate_remain_flag}`, `print_option auto_switch_filament`; state `home_flag` bits 7, 10 | |

### 3.5 Files browser (`5`, `g f`)

```text
 ◆ Workshop │ 1 Dash 2 Job 3 Temps 4 Filament▐5 Files▌ 6 Cam 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Places ───────────╮╭─ /  ───────────────────────────────────────────────────── 8 items ─╮╭─ Preview ────────── 3MF ─╮
│ ▾ / (SD card)      ││     Name                             Size  Modified                ││ ░░░░░░░░░░░░░░░░░░░░░░░░ │
│   ▸ cache       12 ││   ──────────────────────────────────────────────────────────────── ││ ░░░░░░░▄▄▄▄▄▄▄▄▄░░░░░░░░ │
│   ▸ model        6 ││   ▣ benchy_PLA_0.2mm.gcode.3mf     2.1 MB  today 12:26  ▶ printing ││ ░░░░░░▐█████████▌░░░░░░░ │
│   ▸ timelapse    9 ││ ▸ ▣ phone_stand_v3.gcode.3mf       4.8 MB  Dec 23 19:02            ││ ░░░░░░▐█████████▌░░░░░░░ │
│   ▸ image       20 ││   ▣ cable_clip_x12.gcode.3mf       0.9 MB  Dec 21 08:44            ││ ░░░▄▄▄███████████▄▄▄░░░░ │
│   ▸ logger       — ││   ▣ Cube + Cube.3mf                0.3 MB  Dec 19 22:10            ││ ░░░▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀░░░░ │
│                    ││   ▢ lid_unsliced.3mf               1.2 MB  Dec 18 17:31 not sliced ││ ░░░░░░░░░░░░░░░░░░░░░░░░ │
│                    ││   ◇ calibration.gcode              0.1 MB  Nov 30 10:05            ││                          │
│                    ││   ▸ cache/                              —  Dec 25 12:26            ││ phone_stand_v3           │
│                    ││   ▸ timelapse/                          —  Dec 24 23:50            ││ Plate 1 of 2 · N1 ✓      │
│                    ││                                                                    ││ Time    1h 48m           │
│                    ││                                                                    ││ Weight  31.2 g           │
│                    ││                                                                    ││ Nozzle  0.4              │
│                    ││                                                                    ││ Layers  180              │
│                    ││                                                                    ││                          │
│                    ││                                                                    ││ Filaments                │
│                    ││                                                                    ││  1 ███ PLA #F5A623 28.9g │
│                    ││                                                                    ││  2 ▓▓▓ PLA #1E88E5  2.3g │
│                    ││                                                                    ││                          │
│                    ││                                                                    ││ Warnings  none           │
│                    ││                                                                    ││                          │
│ SD ✓ normal        ││                                                                    ││ enter  print (preflight) │
│ free space n/a     ││                                                                    ││ i      refresh metadata  │
│ 1 FTPS session     ││                                                                    ││ d      download          │
│ idle               ││   8 items · 9.4 MB · modified ↓       / filter  s sort  space mark ││ D      delete (confirm)  │
│                    ││                                                                    ││                          │
╰────────────────────╯╰────────────────────────────────────────────────────────────────────╯╰──────────────────────────╯
╭─ Transfers ─────────────────────────────────────────────────────────────────────────────── 1 active · one at a time ─╮
│ ↑ bracket_v2.gcode.3mf  ▕██████████████████████████▌            ▏ 67 %  2.1 / 3.2 MB  148 kB/s  eta 7 s     x cancel │
│ ✓ timelapse/video_2026-12-24_21-10-02.mp4 → ~/Downloads   18.4 MB   size verified                         done 14:29 │
│                                                                                                                      │
╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯
 ? help  : cmd  ^P palette  enter open/print  u upload  d download  D delete  i info  / filter  s sort  esc back  dev ✓ 
```

```text
 ◆ Workshop │ 1 2 3 4▐5 Files▌ 6 7 8 9 0                    │ ▂▄▆█ ● LIVE 14:32 
╭─ / (SD card) ────────────────────────────────────────────────────── 8 items ─╮
│   Name                               Size     Modified                       │
│   ▣ benchy_PLA_0.2mm.gcode.3mf      2.1 MB   today 12:26  ▶ printing         │
│ ▸ ▣ phone_stand_v3.gcode.3mf        4.8 MB   Dec 23 19:02                    │
│   ▣ cable_clip_x12.gcode.3mf        0.9 MB   Dec 21 08:44                    │
│   ▣ Cube + Cube.3mf                 0.3 MB   Dec 19 22:10                    │
│   ▢ lid_unsliced.3mf                1.2 MB   Dec 18  not sliced              │
│   ◇ calibration.gcode               0.1 MB   Nov 30 10:05                    │
│   ▸ cache/                             —     Dec 25 12:26                    │
│   ▸ timelapse/                         —     Dec 24 23:50                    │
│                                                                              │
│                                                                              │
│                                                                              │
│ phone_stand_v3 · plate 1/2 · 1h 48m · 31.2 g · N1 ✓              tab preview │
│                                                                              │
│                                                                              │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Transfers ─────────────────────────────────────────────────────── 1 active ─╮
│ ↑ bracket_v2.gcode.3mf ▕█████████████████▌       ▏ 67 %  148 kB/s   x cancel │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  enter print  u upload  d download  D delete  / filter  tab preview     
```

**As built for v0.1** (golden frames `tui/test/resources/golden/files-*.txt`; empty rows are left out here), and where a
file to upload is picked:

```text
 ◆ demo │  1 Dash  2 Job  3 Temps  5 Files  8 Log                                               │ ▂▄▆█ -52 ● IDLE 12:00
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌
╭─ Places ───────────╮╭─ / (SD card) ────────────────────────────────────────── 4 items ─╮╭─ Preview ──────── plate 1 ─╮
│ ▸ /              4 ││     Name                          Size  Modified                 ││ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀ │
│     cache          ││ ▸ ▣ benchy.gcode.3mf            3.3 kB  Dec 30 12:00  1h 52m     ││ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀ │
│     timelapse      ││   ▢ bracket.3mf                  932 B  Dec 27 12:00  not sliced ││ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀ │
│                    ││   › cache/                           —  Oct 03 12:00             ││ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀ │
│                    ││   › timelapse/                       —  Oct 03 12:00             ││ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀ │
│                    ││                                                                  ││ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀ │
│                    ││                                                                  ││ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀ │
│                    ││                                                                  ││                            │
│                    ││                                                                  ││ benchy.gcode.3mf           │
│                    ││                                                                  ││                            │
│                    ││                                                                  ││ Time      1h 52m           │
│                    ││                                                                  ││ Weight    12.60 g          │
│                    ││                                                                  ││ Layers    225              │
│                    ││                                                                  ││ Nozzle    0.4 mm           │
│                    ││                                                                  ││ For       A1 mini ✔        │
│                    ││                                                                  ││                            │
│                    ││                                                                  ││ 1 ██ PLA            4.20 g │
│                    ││                                                                  ││ 2 ██ PLA            4.20 g │
│                    ││                                                                  ││ 3 ██ PLA            4.20 g │
│                    ││                                                                  ││                            │
│ SD card ✔ ready    ││ 4.2 kB in files                             newest first  s sort ││                            │
╰────────────────────╯╰──────────────────────────────────────────────────────────────────╯╰────────────────────────────╯
╭─ Transfers ──────────────────────────────────────────────────────────────────────────────────────────────────────────╮
│ u uploads a file     d downloads the chosen file into the directory of this terminal                                 │
│                                                                                                                      │
│                                                                                                                      │
╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯
 enter open, print  u upload  d download  D delete  i look inside  s sort  p pause  X stop  v speed  L light  q quit
```

```text
 ╭─ Upload a file ──────────────────────────────────────────────────────────╮
 │ /home/me/models                                                          │
 │                                                                          │
 │   part.gcode.3mf                                  400.0 kB  today 11:40  │
 │ ▸ bracket.3mf                                      48.0 kB  today 11:20  │
 │   old/                                                                   │
 │                                                                          │
 │ ⚠ replaces the one on the card                                           │
 │ enter upload   P upload and print   backspace up   esc cancel            │
 ╰──────────────────────────────────────────────────────────────────────────╯
```

What differs from the full design, and why:

- One connection for files at a time (`state/FileDesk.scala`): it is opened for an errand and closed after it, and what
  comes meanwhile waits. A listing goes before the transfers that wait. A directory that was open once is shown from
  memory until its new listing is there; `ctrl+r`, opening the screen and a new connection ask for one.
- `i` fetches the whole file, looks into it and forgets it; what was seen (`plate`, time, filaments, picture) is kept for
  the last six files and holds as long as size and date in the listing do. It does not outlive an upload over the
  file from here, because a listing has no seconds. Nothing is fetched without being asked for: no
  automatic preview, no cache on this computer (backlog).
- A picker of our own instead of Glyphora's `filePicker`, so that the disk is read off the thread that draws. It starts
  in the directory that the TUI was started in, shows only what a printer can use (3MF, G-code), the newest first, and says when
  a file on the card would be replaced. Downloads go to that directory and replace nothing (`clip (2).mp4`).
- `x` ends the transfer that runs. What arrived of an upload is removed from the card; if that fails, a toast names the
  file. `q` during a transfer asks first.
- `s` goes through three orders (newest, name, largest). Directories come last. No filter `/`, no marks, so one file at a
  time is deleted (backlog); no count of the free space, which the printer does not tell.
- Uploads during a job ask y/N; what core refuses, such as the file that is being printed, is told in a toast.

Print preflight sheet (opens on `enter` on a sliced 3MF, or after an upload; a three-step wizard collapsed to one sheet
when the terminal is at least 80x24):

```text
┏━ Print preflight ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━ 3 of 3 · review ━┓
┃                                                                              ┃
┃  ░░░░░░░░░░░░░░░░░░   phone_stand_v3.gcode.3mf                               ┃
┃  ░░░░▄▄▄▄▄▄▄▄░░░░░░   /phone_stand_v3.gcode.3mf · 4.8 MB · on SD card        ┃
┃  ░░░▐████████▌░░░░░                                                          ┃
┃  ░▄▄██████████▄▄░░░   Plate   ◀ 1 of 2 ▶     Time  1h 48m    Weight  31.2 g  ┃
┃  ░▀▀▀▀▀▀▀▀▀▀▀▀▀▀░░░   Layers  180            Done ≈ 16:22 if started now     ┃
┃                                                                              ┃
┃  Filament mapping                                     slot in AMS Lite       ┃
┃    1  ████ PLA  #F5A623  28.9 g  →  ◀ A1 ▶  ████ PLA #F5A623  72 %  ✓ match  ┃
┃    2  ▓▓▓▓ PLA  #1E88E5   2.3 g  →  ◀ A2 ▶  ▓▓▓▓ PLA #1E88E5  40 %  ✓ match  ┃
┃                                                                              ┃
┃  Options                                                                     ┃
┃    [x] Bed leveling     [ ] Flow calibration     [ ] Vibration calibration   ┃
┃    [x] Use AMS          [ ] Timelapse            Bed type  ◀ auto ▶          ┃
┃                                                                              ┃
┃  Checks                                                                      ┃
┃    ✓ printer idle (IDLE)      ✓ SD card normal      ✓ sliced for A1 mini     ┃
┃    ✓ nozzle 0.4 matches       ✓ Developer Mode on   ✓ enough filament (est.) ┃
┃    [ ] I checked: the build plate is clear                      ← required   ┃
┃                                                                              ┃
┃    [ Enter  Start print ]   [ Esc  Cancel ]           y copy as CLI command  ┃
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
```

**As built for v0.1** (golden frames `tui/test/resources/golden/preflight-*.txt`), at 120x36, where the picture and the
facts stand beside the choices, and at 80x24:

```text
╭─ Print ──────────────────────────────────────────────────────────────────────────────────────────────────────╮
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀  ▸ Filament 1  ██ PLA  4.20 g   ‹ choose a spool ›                              │
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀    Filament 2  ██ PLA  4.20 g   ‹ slot 2 ██ PLA 64 % ›                        ✔ │
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀    Filament 3  ██ PLA  4.20 g   ‹ choose a spool ›                              │
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀                                                                                 │
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀    [x] bed levelling                                                            │
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀    [ ] flow calibration                                                         │
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀    [ ] vibration calibration                                                    │
│ ▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀    [ ] timelapse                                                                │
│                                 Bed type                     ‹ auto ›                                        │
│                                                                                                              │
│ benchy.gcode.3mf                Not checked: the content at the start: only its size and date are compared   │
│ on the card                     again                                                                        │
│                                                                                                              │
│ Time     1h 52m                 [ ] The build plate is empty                                                 │
│ Weight   12.60 g                                                                                             │
│ Layers   225                                                                                                 │
│ Nozzle   0.4 mm ✔                                                                                            │
│ For      A1 mini ✔                                                                                           │
│                                                                                                              │
│ ⚠ choose a spool for filament 1 (PLA)                                                                        │
│ ↑ ↓ line   ← → change   esc cancel                                                                           │
╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────╯
```

```text
╭─ Print ────────────────────────────────────────────────────────────────────╮
│ benchy.gcode.3mf                                                           │
│ on the card                                                                │
│ 1h 52m · 12.60 g · 225 layers · 0.4 mm ✔ · A1 mini ✔                       │
│   Filament 1  ██ PLA  4.20 g   ‹ slot 1 ██ PLA 82 % ›                    ✔ │
│   Filament 2  ██ PLA  4.20 g   ‹ slot 2 ██ PLA 64 % ›                    ✔ │
│   Filament 3  ██ PLA  4.20 g   ‹ slot 1 ██ PLA 82 % ›     another colour ✔ │
│   [x] bed levelling                                                        │
│   [ ] flow calibration                                                     │
│   [ ] vibration calibration                                                │
│   [ ] timelapse                                                            │
│   Bed type                     ‹ auto ›                                    │
│   Not checked: the content at the start: only its size and date are        │
│   compared again                                                           │
│   [x] The build plate is empty                                             │
│ ▸ [x] The filament sources were guessed: filament 1 from slot 1 (PLA),     │
│       filament 2 from slot 2 (PLA), filament 3 from slot 1 (PLA)           │
│                                                                            │
│ ✔ ready: enter starts the print                                            │
│ ↑ ↓ line   space tick   enter start   esc cancel                           │
╰────────────────────────────────────────────────────────────────────────────╯
```

What differs from the full design, and why:

- The rules are those of `bambu print`, out of `core` (`PrintFile`, `FilamentMapping`, the guard): what a slot holds must
  suit, the file and the spools are looked at again before every attempt to start, and what changes meanwhile unticks
  everything and says why. Overrides such as `--force` exist only on the command line.
- One line per thing, and all of them are worked the same way: `up` `down` to the line, `left` `right` for another
  choice, `space` for a box, `enter` to start. While something is missing, `enter` goes to it and starts nothing. Lines
  scroll where there is not enough room; how it stands and the keys always stay.
- No list of checks that have passed: what fits has its `✔` where it is told, and what stops the print is said in one
  sentence at the bottom. "Not checked" is what nobody can be sure of.
- The boxes are "The build plate is empty", always, and the points that `core` returns for this print. Another question
  needs another tick, so a tick never answers something that was not read.
- No switch "use AMS": it follows from the places that were chosen. No estimate whether the filament lasts (backlog); the
  percentage left is shown.
- `P` in the upload picker prepares the print of a file of this computer. It is uploaded after the start was confirmed,
  and `esc` ends the upload and starts nothing.
- A printer that is busy, or without a card, is told before a file is fetched. After the start the dashboard opens at
  once and shows how the printer prepares. If nobody can tell whether the start has arrived, the sheet closes, too, so
  that it does not invite to a second one.
- The keys `y` and the thick frame are left out: `?` shows the command line that does the same, and nothing here is
  dangerous before the last key.

| Element | Source / command | Notes |
|---|---|---|
| Places | FTPS `LIST /`; every directory optional (`550` = not present) [R04 1.4] | counts appear after the directory was listed once |
| File table | FTPS `LIST <dir>` parsed (Unix format); `NLST` gives bare names on A1 [R04 1.2] | CUSTOM `RemoteFileTable`, a `Widget` that scrolls with the chosen row; Glyphora's `filePicker`/`directoryTree` are local-only [R01 gap 11] |
| "printing" tag | name equals `subtask_name` / `gcode_file` | delete and overwrite are blocked for it [R03 8.2] |
| "not sliced" tag | after metadata fetch: no `Metadata/plate_N.gcode` | cannot print [R04 4.1] |
| Preview | whole-file download to the cache dir keyed `<size>-<name>` (FTP has no verified `REST`), then ZIP + `slice_info.config` + `plate_N.png` via `ImageLoader.decodePng` (AWT-free) [R04 4.3-4.4] | explicit (`i`), shows the size first; automatic only below `ui.files.auto-preview-max` (default 4 MiB) and never while RUNNING |
| Upload `u` | local picker (`modals/UploadPicker.scala`) -> FTPS `DELE` (ignore 550), `STOR`, `SIZE` verify, `426` tolerated when sizes match [R04 1.3] | blocked while RUNNING unless confirmed; one transfer at a time (queue) |
| Download `d`, delete `D` | `RETR` with size check; `DELE` with y/N naming the file | timelapse: stability check (size unchanged across two listings) before download [R04 5.1] |
| Transfers | UI transfer list fed by `TransferProgress` events | `multiProgress(tasks, columns)` with `Description, Bar, Percentage, Bytes, Rate, Eta` [G `ElementFactories.scala` `def multiProgress`] |
| SD state | `home_flag` bits 8-9; free space is not available over LAN [R04 5.1] | shown as "n/a", not guessed |
| Preflight: plate picker | ZIP entries `^Metadata/plate_(\d+)\.gcode$` (never assume plate 1) | |
| Preflight: filament mapping | `slice_info` `<filament id type color used_g>` vs AMS trays; proposes the best match by type then colour distance; result = `ams_mapping` (index = filament id − 1, value = tray, −1 unused) [R03 6.5] | external-spool-only prints send `use_ams false`; a mismatch in type and an empty slot are blockers, as in `bambu print` (20-cli §8.4.1) |
| Preflight: options | `bed_leveling` (+ `auto_bed_leveling`), `flow_cali` (+ `extrude_cali_flag`), `vibration_cali`, `timelapse`, `use_ams`, `bed_type` | defaults: leveling on, others off, `bed_type auto` |
| Preflight: checks | `gcode_state` idle; SD normal; `printer_model_id == N1`; nozzle diameter match; Developer Mode; filament estimate vs `remain` | computed by core's guard (section 6.2); any failing check disables Start |
| Preflight: plate-clear checkbox | none (the printer has no sensor) | required tick; this is how the `ConfirmStyle.Checklist` that core returns for `StartProject` is drawn |
| Start | `print.project_file` with `url file:///sdcard/<path>`, `param Metadata/plate_N.gcode` [R03 6.5] | after publish the sheet shows `gcode_file_prepare_percent`, then navigates to the dashboard on `RUNNING`; rejection `err_code 84033543` maps to the Developer Mode help |

### 3.6 Camera (`6`, `g c`)

```text
 ◆ Workshop │ 1 Dash 2 Job 3 Temps 4 Filament 5 Files▐6 Cam▌ 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Camera ────────────────────────────────────────────────────────────── chamber · live ─╮╭─ Stream ───────────────────╮
│ ▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄ ││ Source   TLS :6000 JPEG    │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Size     1280 × 720        │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Renderer kitty graphics    │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Fit      contain           │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▒▒▓▓██████▓▓▒▒░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Rate     0.8 fps           │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▒▓██▓▒░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Age      2 s  ●            │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Frames   1 482             │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Dropped  0                 │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▄██▄░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ Reconn.  0                 │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││                            │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │╰────────────────────────────╯
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │╭─ Controls ─────────────────╮
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ s  snapshot → file         │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ m  renderer: auto ▸        │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││    kitty / iterm2 /        │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││    half-block / braille    │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ z  fit: contain/stretch    │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ f  full screen             │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ space  pause stream        │
│ ░░░░░░░░░░░░░░░░░░░░░░▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄░░░░░░░░░░░░░░░░░░░░░░░░░░ ││ t  timelapse   [x]         │
│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ ││ R  recording   [ ]         │
│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ ││                            │
│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ ││                            │
│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │╰────────────────────────────╯
│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │╭─ Job ──────────────────────╮
│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ ││ benchy_PLA_0.2mm           │
│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ ││ 63 %  ▕██████▍   ▏         │
│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ ││ layer 142 / 225            │
│ ██████████████████████████████████████████████████████████████████████████████████████ ││ 1h 12m left                │
│ ██████████████████████████████████████████████████████████████████████████████████████ ││ nozzle 218 · bed 60        │
│ ● LIVE  1280×720 · kitty graphics · contain            frame 2 s ago · 0.8 fps · 86 kB ││                            │
╰────────────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────╯
 ? help  : cmd  ^P palette  s snapshot  m renderer  z fit  f full screen  space pause  t timelapse  esc back      dev ✓ 
```

```text
 ◆ Workshop │ 1 2 3 4 5▐6 Cam▌ 7 8 9 0                      │ ▂▄▆█ ● LIVE 14:32 
╭─ Camera ──────────────────────────────────────────────────── chamber · live ─╮
│ ▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▒▓██████▓▒░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▐▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░▄██▄░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ░░░░░░░░░░░░░░░░░░░░░░░░▐██████████████████████▌░░░░░░░░░░░░░░░░░░░░░░░░░░░░ │
│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │
│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │
│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │
│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │
│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │
│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │
│ ● LIVE half-block 76×38 px                 2 s ago · 0.8 fps · 63 % L142/225 │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  s snapshot  m renderer  z fit  f full  space pause  esc back           
```

| Element | Source | Notes |
|---|---|---|
| Frame | TLS :6000, 80-byte auth, 16-byte header + JPEG frames, about 0.5-1 fps [R04 2.1] | size read from the decoded image, never hard-coded |
| Age, rate, bytes, dropped, reconnects | UI counters from `CameraFrame(receivedAt, bytes)` | "live" means a frame in the last 5 s; otherwise `◐ stalled` then reconnect after 30 s [R04 2.1] |
| Timelapse / recording toggles | `camera.ipcam_timelapse`, `camera.ipcam_record_set`; state `ipcam.timelapse`, `ipcam.ipcam_record` [R03 6.12] | whether these pass without Developer Mode is UNVERIFIED: treated like any other command (guard + ack) |
| Snapshot `s` | writes the last JPEG bytes untouched to `$XDG_PICTURES_DIR` or the cwd | toast with the path, `y` yanks it |

Rendering pipeline (file `widgets/CameraPane.scala`):

1. Frames arrive on the camera reader thread as `Array[Byte]` (latest wins, never queued).
2. Decode + downscale off the render thread with `TaskScope.latest("cam")(work)(onDone)` (latest-wins)
   [G `TaskScope.scala:52`]: `ImageLoader.fromBytes(bytes): Either[String, RgbaImage]` (ImageIO; at `v0.20.0` the JPEG
   path lives in `ImageLoader`, `ImageIoLoader` only exists from 0.21 [G `ImageLoader.scala:47`]), then a box-filter
   resize to the pane's pixel budget (kitty/iTerm2: at most 640 px wide; half-block: `cols x 2*rows`).
3. The render thread stores the `RgbaImage` in a `Signal` and draws by mode:

| Mode (`m` cycles; config `ui.camera.renderer`, values `auto pixel blocks braille external off`) | Glyphora | Quality | When |
|---|---|---|---|
| `pixel` (default) | `pixelImage(image, PixelImageOptions(fit = Contain \| Stretch, cellAspect = 2.0))`: kitty graphics when probed, iTerm2 OSC 1337 when detected, half-block otherwise and always under tmux/screen [R01 section 11] | real pixels | kitty, Ghostty, WezTerm, iTerm2 |
| `blocks` | `image(Image(pixels: Vector[Vector[Color.Rgb]]))` — always half-block `▀` [G `Image.scala:14`] | `cols x 2*rows` px, truecolor | any truecolor terminal; also the comparison baseline |
| `braille` | CUSTOM `widgets/BrailleImage.scala`: luma threshold + Floyd-Steinberg onto U+2800 dots, one fg colour per cell | 2x4 dots per cell, monochrome "sketch" | 256/16-colour terminals; stylistic option for the thumbnail |
| `sixel` | **not available**: `ImageProtocol` has only `Kitty` and `ITerm2` [R01 section 11] and the DSL has no raw passthrough for a custom encoder | — | UPSTREAM item (`ImageProtocol.Sixel` + quantiser). Until then foot / xterm / Windows Terminal users get `blocks` |

Constraints and fallbacks:

- `pixelImage` is not a video widget; each new frame is a new encode + resend and the payload cache keeps 16 pictures
  [R01 section 11]. Flicker and CPU at about 1 fps are **UNVERIFIED** — this is build-order step 9's first task. If it
  flickers: fall back to `blocks` automatically and file the upstream "replace image in place (kitty `i=`/`p=`)" item.
- **The native binary has no live camera preview.** ImageIO breaks under native-image without AWT [R01 gap 5], so
  decoding is behind the `uikit.JpegDecoder` seam and `deps.jpeg` is `None` in the native build (`Some` in the JVM
  build, module `desktop`). With `None` the pane shows "no camera preview in this build · `s` saves a JPEG snapshot ·
  run the JVM build (`bambu-jvm`) for the live view" and no camera connection is opened for a thumbnail. The simulator
  is unaffected: its frames carry pixels in `CameraFrame.rgba`, so `--demo` shows a camera in both builds. This is a
  release-shaping fact, not a footnote: OPEN-QUESTIONS D4 asks the owner which artifact is the default. UPSTREAM:
  pure-Scala baseline JPEG decoder (about 600 lines) would remove the limitation.
- Viewer limit: one camera connection per process [R04 2.1]. Policy `ui.camera.thumbnail = "live" | "onscreen" | "off"`
  (default `onscreen`): the stream is open only while the Camera screen or a visible dashboard thumbnail needs it, and
  closes 10 s after neither does. At 80x24 the dashboard has no thumbnail, so no connection is held.
- Between frames the image is static; "liveness" is the pulsing dot and the age counter (A20), not fake motion.

### 3.7 Control panel (`7`, `g x`)

```text
 ◆ Workshop │ 1 Dash 2 Job 3 Temps 4 Filament 5 Files 6 Cam▐7 Control▌ 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Jog ─────────────────────────────────── LOCKED ─╮╭─ Extruder · Home ───── LOCKED ─╮╭─ Heat · Fans · Light ──────────╮
│             XY                         Z         ││ Nozzle 218.4 °C (min 170)      ││ Nozzle 218.4 → 220       n set │
│                                                  ││                                ││ ▕████████████████████ ┃      ▏ │
│          ╭───────╮                 ╭───────╮     ││ ╭────────────╮ ╭────────────╮  ││ Bed     60.0 →  60       b set │
│          │ ▲  k  │                 │ ▲  u  │     ││ │ e  Extrude │ │ E  Retract │  ││ ▕█████████████████████┃      ▏ │
│          │  Y+   │                 │  Z+   │ up  ││ │   10 mm    │ │   10 mm    │  ││                                │
│  ╭───────┼───────┼───────╮         ├───────┤     ││ ╰────────────╯ ╰────────────╯  ││ Part fan    ◴  70 %      f set │
│  │ ◀  h  │ ⌂  H  │  l  ▶ │         │ ⌂  Z  │     ││                                ││ ▕██████████████████▏ ◀ ▶ 10 %  │
│  │  X-   │ home  │  X+   │         │ home  │     ││ Filament at toolhead         ✓ ││ Heatbreak   ◷ 100 %       auto │
│  ╰───────┼───────┼───────╯         ├───────┤     ││ Active tray             A1 PLA ││                                │
│          │  Y-   │                 │  Z-   │ dn  ││                                ││ Light   ● on          L toggle │
│          │ ▼  j  │                 │ ▼  d  │     ││ Home all           H (confirm) ││ Speed   2 Standard     v cycle │
│          ╰───────╯                 ╰───────╯     ││ Calibrate…          C (wizard) ││                                │
│                                                  ││   bed level · vibration ·      ││ 0  Cool down       heaters off │
│  Step   ○ 0.1   ● 1   ○ 10 mm          [ ] cycle ││   motor noise                  ││                                │
│  Homed  X ✓  Y ✓  Z ✓               O motors off ││                                ││ aux / chamber fans: not        │
│                                                  ││ ✗ cold-extrusion guard < 170   ││ fitted on A1 mini (hidden)     │
│  jog: G91 + G1 inside M211 soft-limit wrapper    ││ ✗ never auto-homes             ││                                │
╰──────────────────────────────────────────────────╯╰────────────────────────────────╯╰────────────────────────────────╯
┏━ Interlocks ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓
┃ ▲ LOCKED WHILE PRINTING           gcode_state RUNNING → motion, homing, extrusion, calibration, load/unload disabled ┃
┃   Still allowed: speed, part fan, light, pause, stop.            Unlocks in IDLE / FINISH / FAILED (PAUSE: confirm). ┃
┃                                                                                                                      ┃
┃   ✓ Developer Mode  ✓ state fresh (1 s)  ✗ idle  ✓ nozzle ≥ 170 °C  ✓ homedlimits: nozzle 300 · bed 80 · jog ≤ 10 mm ┃
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
╭─ Command log ────────────────────────────────────────────────────────────────────────────────────────────────────────╮
│ 14:20:11  ▶ bambu fan set 70              print.gcode_line "M106 P1 S179\n"           ✓ success  seq 40017  82 ms    │
│ 14:02:40  ▶ bambu resume                  print.resume                                ✓ success  seq 40016  64 ms    │
│ 13:58:03  ▶ bambu speed standard          print.print_speed param "2"                 ✓ success  seq 40015  71 ms    │
│ 12:31:55  ▶ bambu light on                system.ledctrl chamber_light on             ✓ success  seq 40014  58 ms    │
│                                                                                                                      │
│ y yank CLI line   Y yank JSON payload   enter show full payload on MQTT screen               4 commands this session │
╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯
 ? help  : cmd  ^P palette  tab focus pad  hjkl jog  u/d Z  [ ] step  H home  e/E extrude  n b f set  c cool  esc back  
```

```text
 ◆ Workshop │ 1 2 3 4 5 6▐7 Control▌ 8 9 0                  │ ▂▄▆█ ● LIVE 14:32 
╭─ Jog · Extruder ──────────── LOCKED ─╮╭─ Heat · Fans · Light ────────────────╮
│       ▲ k Y+          ▲ u Z+         ││ Nozzle 218.4 → 220                 n │
│ ◀ h X-  ⌂ H  X+ l ▶    ⌂ Z           ││ ▕█████████████████████████┃        ▏ │
│       ▼ j Y-          ▼ d Z-         ││ Bed     60.0 →  60                 b │
│                                      ││ ▕██████████████████████████┃       ▏ │
│ Step ○0.1 ●1 ○10 mm   [ ]            ││ Part fan ◴ 70 %                    f │
│ Homed X✓ Y✓ Z✓                       ││ Light ● on                         L │
│ e Extrude 10  E Retract 10           ││ Speed 2 Standard                   v │
│ (nozzle ≥ 170 °C)                    ││ Cool down                          0 │
╰──────────────────────────────────────╯╰──────────────────────────────────────╯
┏━ Interlocks ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓
┃ ▲ LOCKED WHILE PRINTING — motion/extrusion/calibration disabled      RUNNING ┃
┃   allowed: speed, part fan, light, pause, stop                               ┃
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
╭─ Command log ────────────────────────────────────────────────────────────────╮
│ 14:20 ▶ bambu fan set 70             M106 P1 S179        ✓ 82 ms             │
│ 14:02 ▶ bambu resume                 print.resume        ✓ 64 ms             │
│ 13:58 ▶ bambu speed standard         print_speed "2"     ✓ 71 ms             │
│                                                                              │
│                                                                              │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  hjkl jog  u/d Z  H home  e/E extrude  n b f set  c cool                
```

| Control | Command | Interlocks (evaluated by core `CommandGuard`, rendered here) |
|---|---|---|
| Jog X/Y/Z by 0.1 / 1 / 10 mm | `gcode_line` with the full wrapper `M211 S\nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 X… F3000\nM1002 pop_ref_mode\nM211 R\n` [R03 6.4] | state IDLE/FINISH/FAILED only (**locked in PAUSE, no override**); the axis is homed (a Z jog also needs X and Y); Developer Mode; step <= 10 mm; one jog in flight and core's travel budget (20 mm/s X/Y, 5 mm/s Z); signs as in 20-cli §8.5.5: Z+ lifts the nozzle; tested on hardware with a 1 mm move |
| Home all `H` | `G28\n` (core `Home(Set(X, Y, Z))`) | idle only; y/N "is the bed clear?" (homing probes the bed with the nozzle); never automatic |
| Extrude / retract 10 mm | `M83 \nG0 E10.0 F900\n` (negative retracts) | nozzle >= 170 C; idle. While paused the buttons are locked; the paused-state filament operations live on the Filament screen, where core asks first |
| Nozzle / bed target | as section 3.3 | clamp 300 / 80 |
| Part fan | `M106 P1 S<0-255>`, percent rounded to 10, `ceil(255*pct/100)` [R03 6.4] | allowed in every state; core asks y/N while a job is active |
| Light | `system.ledctrl` `chamber_light` on/off with the four timing fields [R03 6.7] | works even in monitor-only mode |
| Speed | `print.print_speed` | job active only |
| Cool down `c` | `M104 S0\nM140 S0\n` | as on Temps |
| Calibrate wizard `C` | `print.calibration option` bitmask (bit 1 bed level, 2 vibration, 3 motor noise) [R03 6.9] | idle-only, confirm tier (heats, moves, minutes long) |
| Motors off `O` | `M84\n` | UNVERIFIED on A1 [R03 6.4]: hidden behind `ui.experimental`, idle-only |

Design rules for this screen:

- The **Interlocks** panel is always visible and states *why* controls are locked, which conditions pass, and the hard
  limits. Locked controls render dimmed with the lock reason as a tooltip row; pressing a locked key flashes the
  Interlocks panel (A30) instead of doing nothing silently.
- The printer does not report toolhead position over MQTT, so the jog pad shows homed flags and the last commands, not
  coordinates.
- **The jog pad is the one control that moves metal from a single key, so it is fenced four ways.**
  (1) Focus: `h j k l u d` are element-level keys of the jog pad (`.onKey`, section 6.8) and do nothing until the pad
  has been focused with `tab` or a click; the focused pad has a bright border and the key bar says `hjkl jog`.
  (2) State: the pad is drawn locked (dimmed, lock glyph, reason in the Interlocks panel) in `PREPARE`, `SLICING`,
  `RUNNING` **and `PAUSE`**; the nozzle may be sitting on the part. There is no setting and no override for this.
  (3) Homing: an axis whose `home_flag` bit is clear is locked with "not homed · `H` homes"; after `Motors off` the
  flags are treated as unknown until the next home.
  (4) Rate: one jog in flight; a key press while the previous jog has neither been acknowledged nor timed out is
  dropped with a tick on the pad (no queue). Terminal key repeat therefore produces at most one move per
  acknowledgement. Core's `JogGate` enforces the same limit and the travel budget for every caller, so the UI guard is
  a courtesy, not the safety.
  The default step is **1 mm**; `[` `]` change it to 0.1 or 10, 10 mm is shown in the warn colour, and the step
  returns to 1 mm whenever the screen is left. While a jog is in flight the pad shows `moving…` with the commanded
  distance; nothing is ever queued, so there is no hidden backlog of motion to show. (If the terminal speaks the kitty
  keyboard protocol, key-release events exist, but the design does not rely on them.)
- The **Command log** shows, per action: time, the equivalent CLI line, the MQTT class.command and key parameters,
  the ack (`result`, round-trip ms, `sequence_id`), or "sent, unconfirmed" after the timeout [R05 B3.2]. `y` yanks the
  CLI line, `Y` the JSON, `enter` jumps to the message on the MQTT screen. The CLI line comes from `state/CliEcho.scala`
  and is contract-tested: every echoed line must parse with the real picocli tree (`bambu fan set 70`, `bambu resume`,
  `bambu stop -y`, …).
- Monitor-only mode (signature required): every control except Light is disabled and the alert strip carries the four
  setup steps [R03 7.4].

### 3.8 HMS and event log (`8`, `g e`)

```text
 ◆ Workshop │ 1 Dash 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control▐8 Events▌ 9 MQTT 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Active HMS ──────────────────────────────────────────────────────────────────────────────────── 1 warning · 1 info ─╮
│   Sev      Code                    Module     Message                                                                │
│ ▸ ▲ common  HMS_0300_0100_0001_0007     mc         <text from bundled hms_en.json, A1MINI entry preferred>           │
│   ● info    HMS_0C00_0300_0003_000B     xcam       inspecting first layer (routine, not an error)                    │
│                                                                                                                      │
│                                                                                                                      │
│   print_error 0 (none)                 enter details   w wiki link (OSC 8)   c clear / dismiss   p resume   i ignore │
╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯
╭─ Event log ──────────────────────────────────────── session + history.jsonl ─╮╭─ Details ────────────────────────────╮
│   Time      Kind      Event                                                  ││ State change                         │
│   14:31:07  layer     layer 142 / 225                                        ││                                      │
│   14:20:44  filament  change A2 → A1 complete (6 steps, 58 s)                ││ RUNNING → PAUSE                      │
│   14:19:46  filament  change started · ams_status 0x0102                     ││ at 14:02:11 · layer 97               │
│   14:02:40  command   print.resume ✓                                         ││                                      │
│   14:02:12  hms       ▲ raised HMS_0300_0100_0001_0007                       ││ stg_cur   6                          │
│ ▸ 14:02:11  state     RUNNING → PAUSE  (stg_cur 6 · paused: filament runout) ││ meaning   paused: filament           │
│   13:58:03  command   print.print_speed "2" ✓                                ││           runout                     │
│   12:41:15  stage     printing (stg_cur 0)                                   ││ print_error 0                        │
│   12:38:02  stage     cleaning nozzle tip (14)                               ││                                      │
│   12:34:40  stage     heating hotend (7)                                     ││ Related                              │
│   12:30:11  stage     auto bed leveling (1)                                  ││  ▲ HMS_0300_0100_0001_0007           │
│   12:29:30  stage     heatbed preheating (2)                                 ││    severity common (3)               │
│   12:29:02  state     IDLE → PREPARE → RUNNING                               ││    module   mc (0x03)                │
│   12:28:59  command   print.project_file ✓ plate 1                           ││    attr 0x03000100                   │
│   12:26:41  transfer  ↑ benchy_PLA_0.2mm.gcode.3mf 2.1 MB verified           ││    code 0x00010007                   │
│   12:25:03  conn      connected · full push · fw 01.08.01.00                 ││                                      │
│   12:25:02  conn      TLS ok · pinned SPKI ✓ · CN = serial ✓                 ││ Resolved 14:02:40 by                 │
│                                                                              ││ print.resume (28 s)                  │
│                                                                              ││                                      │
│   18 of 212 · filter: all   / filter   f kinds   G newest   e export JSONL   ││ y yank                  enter → MQTT │
│                                                                              ││                                      │
│                                                                              ││                                      │
╰──────────────────────────────────────────────────────────────────────────────╯╰──────────────────────────────────────╯
 ? help  : cmd  ^P palette  j/k move  enter details  w wiki  c clear  / filter  e export  tab pane  esc back      dev ✓ 
```

```text
 ◆ Workshop │ 1 2 3 4 5 6 7▐8 Events▌ 9 0                   │ ▂▄▆█ ● LIVE 14:32 
╭─ Active HMS ───────────────────────────────────────────────────── 1 ▲ · 1 ● ─╮
│ ▸ ▲ common HMS_0300_0100_0001_0007  mc    <bundled message text>             │
│   ● info   HMS_0C00_0300_0003_000B  xcam  inspecting first layer             │
│ print_error 0                                 enter details  w wiki  c clear │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Event log ──────────────────────────────────────────────────────────── 212 ─╮
│   14:31:07 layer     layer 142 / 225                                         │
│   14:20:44 filament  change A2 → A1 complete                                 │
│   14:02:40 command   print.resume ✓                                          │
│   14:02:12 hms       ▲ raised HMS_0300_0100_0001_0007                        │
│ ▸ 14:02:11 state     RUNNING → PAUSE (paused: filament runout)               │
│   13:58:03 command   print.print_speed "2" ✓                                 │
│   12:41:15 stage     printing (0)                                            │
│   12:34:40 stage     heating hotend (7)                                      │
│   12:30:11 stage     auto bed leveling (1)                                   │
│   12:29:02 state     IDLE → PREPARE → RUNNING                                │
│   12:26:41 transfer  ↑ benchy_PLA_0.2mm.gcode.3mf verified                   │
│   12:25:03 conn      connected · full push                                   │
│                                                                              │
│   12 of 212 · filter: all                                 / filter  G newest │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  j/k move  enter details  w wiki  c clear  / filter  esc back           
```

| Element | Source | Notes |
|---|---|---|
| Active HMS rows | `print.hms[] {attr, code}` -> code string, module `(attr >> 24) & 0xFF` (0x03 mc, 0x05 mainboard, 0x07 ams, 0x08 toolhead, 0x0C xcam), severity `code >> 16` (1 fatal, 2 serious, 3 common, 4 info) [R03 4.6] | text from the bundled, build-time-generated `hms_en.json` (A1MINI entry, then generic); missing text shows the code only |
| `print_error` | int -> 8 hex digits split 4-4; text from the bundled `device_error` table | `0x07FF8007` / `0x07FE8007` offer Continue/Retry; `0x0300400C` is the "cancelled" marker |
| Wiki link | `link(label, url)` (OSC 8) to `https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/<code>` [R03 4.6] | opening it is the user's terminal's job; the tool itself stays offline |
| Clear / resume / ignore | `print.clean_print_error`, `print.resume`, `print.ignore` variants [R03 6.1, MEDIUM] | resume is core `Resume`. Clear and ignore are **backlog**: core has no `Command` case for them yet (10-arch §5.5) and they get one only after the wire commands are verified on hardware; the keys are hidden until then |
| Event log | UI-side derived events (section 6.3 `UiLogEntry`), plus `mc_print.push_info` lines when the firmware sends them [R03 3] | ring of 2000 in memory; persisted to the core's `history.jsonl` if the architecture doc provides it |
| Filter | `/` text, `1`-`7` kinds: state, stage, layer, filament, hms, command, transfer/conn | `searchBar` + `lazyList` |
| Export `e` | JSONL, redacted | |

**As built for v0.1** (golden frames `tui/test/resources/golden/log-*.txt`; empty rows are left out here): the screen is
called Log and has one list, newest first, of what the printer reported, what was sent (as the CLI line that does the same) and
what the tool says of itself (`deps.log`, info and worse). At 120x36, and at 80x24 after a print has failed:

```text
╭─ Log ───────────────────────────── f  all  problems  printer  sent  tool  ─╮╭─ Active ───────────────────────────────╮
│ ▸ 12:30:47 ⚠ printer The temperature of the heated bed exceeds the limit…  ││ ⚠ HMS_0300_0100_0003_0008              │
│   12:30:46 ● session demo: online                                          ││   The temperature of the heated bed    │
│   12:30:45 ✔ sent    bambu speed ludicrous                                 ││   exceeds the limit and automatically… │
│   12:30:42 ✔ sent    bambu speed sport                                     │╰────────────────────────────────────────╯
│   12:30:32 ● printer layer 52 / 225                                        │╭─ Entry ──────────────────────────── ⚠ ─╮
│   12:30:00 ● printer connected                                             ││ When  Thu 12:30:47                     │
│                                                                            ││ From  printer                          │
│                                                                            ││ Code  HMS_0300_0100_0003_0008          │
│                                                                            ││                                        │
│                                                                            ││ The temperature of the heated bed      │
│                                                                            ││ exceeds the limit and automatically    │
│                                                                            ││ adjusts to the limit temperature.      │
│                                                                            ││                                        │
│                                                                            ││                                        │
│                                                                            ││                                        │
│ 1 of 6                                                        newest first ││                                        │
╰────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────────╯
```

```text
 ◆ demo │  1  2  3  5  8 Log                              │ ▂▄▆█ ✘ FAILED 12:13
 ✘ The nozzle is covered with filament, or the build plate is installed…
╭─ Log ─────────────────────────────── f  all  problems  printer  sent  tool  ─╮
│ ▸ 12:08:00 ✘ printer The nozzle is covered with filament, or the…  0300_8014 │
│   12:08:00 ⚠ printer The nozzle is covered with…     HMS_0300_1A00_0002_0001 │
│   12:08:00 ● printer connected                                               │
│                                                                              │
│                                                                              │
│ 1 of 3                                                          newest first │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Entry ───────────────────────────────── Thu 12:08:00 · printer · 0300_8014 ─╮
│ The nozzle is covered with filament, or the build plate is installed         │
│ incorrectly. Please cancel this print and clean the nozzle or adjust the     │
│ build plate according to the actual status. You can also select "Resume" to  │
│ resume the print job.                                                        │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 enter read  f filter  / find  e export  p pause  X stop  v speed  q quit
```

- The rule of the entry card: the longest text of the bundled error table fits into it at 80x24, so nothing an error says
  needs another key. `enter` opens a reader that scrolls, for the smallest layout (which has the list only) and stack traces.
- The printer often reports one failure twice, in a longer and a shorter text that begin alike. Rows that would read the
  same because their texts are cut end with their codes.
- The alert strip has one line. When it must cut the text of a problem, it ends with `8 full text`: opening the screen
  chooses the entry of the problem that the strip tells of; without one, the newest.
- `f` goes through all, problems (warnings, errors, commands that were not done), printer, sent and tool. `/` looks for a
  text in what can be seen of an entry and in its error code, while it is typed; `enter` keeps it, `esc` shows all again.
- The newest entry stays chosen while others come, until the arrows choose one; then that one stays.
- `e` writes the entries that are listed, oldest first, to `bambu-log-<date>-<time>.jsonl` in the working directory
  (`core.log.LogExport`: `at`, `from`, `kind`, `text`, `code`). It replaces no file, and access codes, serials and addresses
  are taken out whatever `logging.redact-identifiers` says, because such a file is made to be shown to others.
- "Active" is there from 120x36 on; on smaller screens the alert strip names the worst problem and how many more there are.
- The log of the tool uses the clock of the computer. A simulated printer lives in a time of its own, so that with
  `--demo` a line of the tool gets the time of the printer at which it was picked up, at most a second later.
- Backlog: `history.jsonl`, wiki links, clearing and ignoring errors, stage and filament events, `y`.

### 3.9 Raw MQTT inspector (`9`, `g m`)

```text
 ◆ Workshop │ 1 Dash 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events▐9 MQTT▌ 0 Set    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Messages ─────────────────────── / filter: all ─╮╭─ Payload ─────────────────────────── 7 keys changed · d diff on ─╮
│   Time          ·  Message           Bytes Δ     ││ {                                                                │
│   14:32:07.412  ↓  print.push_status   214 4     ││   "print": {                                                     │
│   14:32:06.398  ↓  print.push_status   188 3     ││     "command": "push_status",                                    │
│ ▸ 14:32:05.401  ↓  print.push_status   342 7     ││     "msg": 1,                                                    │
│   14:32:04.377  ↓  print.push_status   151 2     ││     "sequence_id": "2817",                                       │
│   14:32:03.380  ↓  print.push_status   166 3     ││ ▌   "mc_percent": 63,                        ← was 62            │
│   14:20:11.090  ↓  print.gcode_line     96 ack   ││ ▌   "mc_remaining_time": 72,                 ← was 73            │
│   14:20:11.008  ↑  print.gcode_line     88 40017 ││ ▌   "layer_num": 142,                        ← was 141           │
│   14:02:40.552  ↓  print.resume         97 ack   ││ ▌   "nozzle_temper": 218.4375,               ← was 219.0         │
│   14:02:40.488  ↑  print.resume         71 40016 ││ ▌   "cooling_fan_speed": "11",               ← was "10"          │
│   12:25:03.940  ↓  print.push_status  9412 FULL  ││ ▌   "mc_print_line_number": "184203",                            │
│   12:25:03.611  ↓  info.get_version   1208 —     ││ ▌   "wifi_signal": "-48dBm"                  ← was "-47dBm"      │
│   12:25:03.220  ↑  pushing.pushall      86 40002 ││   }                                                              │
│   12:25:03.201  ↑  info.get_version     62 40001 ││ }                                                                │
│                                                  ││                                                                  │
│                                                  ││                                                                  │
│                                                  ││ device/<SERIAL>/report · QoS 0 · delta (msg 1)   always redacted │
│                                                  ││                                                                  │
│                                                  │╰──────────────────────────────────────────────────────────────────╯
│                                                  │╭─ Session ────────────────────────────────────────────────────────╮
│                                                  ││ Session   connected 2h 07m · keepalive 30 s    id bambu-tui-•••• │
│                                                  ││ Traffic   ↓ 7 398 msgs · 1.0 /s · 1.4 MB      ↑ 14 msgs · 1.1 kB │
│                                                  ││ State     full push 12:25:03 · 412 keys     signing not required │
│                                                  ││ Pending   0 requests · last ack 82 msnext seq 40018 (base 40000) │
│                                                  ││                                                                  │
│                                                  ││ pushall: debounced ≥ 5 s, never automatic    P request full push │
│                                                  ││                                                                  │
│                                                  ││                                                                  │
│                                                  ││                                                                  │
│                                                  ││                                                                  │
│   ring 2 000 · 7 412 seen            ● capturing ││                                                                  │
╰──────────────────────────────────────────────────╯╰──────────────────────────────────────────────────────────────────╯
 ? help  : cmd  ^P palette  j/k move  space pause  d diff  m merged  / filter  y yank  w record  P pushall  esc back    
```

```text
 ◆ Workshop │ 1 2 3 4 5 6 7 8▐9 MQTT▌ 0                     │ ▂▄▆█ ● LIVE 14:32 
╭─ Messages ───────────────────────────────────────────────────── ● capturing ─╮
│   Time      Dir Message           Bytes Δ                                    │
│   14:32:07  ↓  print.push_status   214  4                                    │
│ ▸ 14:32:05  ↓  print.push_status   342  7                                    │
│   14:32:04  ↓  print.push_status   151  2                                    │
│   14:20:11  ↓  print.gcode_line     96  ack                                  │
│   14:20:11  ↑  print.gcode_line     88  40017                                │
│   12:25:03  ↓  print.push_status  9412  FULL                                 │
│   12:25:03  ↑  pushing.pushall      86  40002                                │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Payload ─────────────────────────────────────────────────── 7 keys changed ─╮
│ "print": { "msg": 1, "sequence_id": "2817",                                  │
│ ▌ "mc_percent": 63,                  ← was 62                                │
│ ▌ "mc_remaining_time": 72,           ← was 73                                │
│ ▌ "layer_num": 142,                  ← was 141                               │
│ ▌ "nozzle_temper": 218.4375,         ← was 219.0                             │
│ ▌ "cooling_fan_speed": "11",         ← was "10"                              │
│ ▌ "wifi_signal": "-48dBm" }          ← was "-47dBm"                          │
│                                                                              │
│ device/<SERIAL>/report · delta · redacted                        ↓ 1.0 msg/s │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  j/k move  space pause  d diff  m merged  y yank  w record  P pushall   
```

| Element | Source | Notes |
|---|---|---|
| Message list | every inbound report and outbound request (the session's raw tap, 10-arch §11; not a hub event), ring of 2000 | direction, `class.command`, bytes, number of changed keys or `FULL` (`print.msg == 0`) or the acked `sequence_id` |
| Payload | pretty JSON of the selected message; changed keys marked with a gutter bar and "was" value | CUSTOM `widgets/JsonView.scala` (ujson tree -> styled lines, collapsible); Glyphora `inspect(value)` is the fallback |
| Merged state `m` | the full merged document with a path filter | read-only projection handed over by core, never the mutable tree [R05 A6] |
| Session facts | connect time, keepalive, counts, rates, last full push, pending requests, next `sequence_id`, signing flag | |
| Pause capture `space` | UI flag (drops into a "paused, N skipped" counter) | never pauses the connection itself |
| Record `w` | JSONL to `$XDG_STATE_HOME/…/capture-<ts>.jsonl` via the core recorder (same format as `bambu mqtt dump --record`, redacted by default) | this is how fixtures for the simulator are made |
| Full push `ctrl+r` | `pushing.pushall`, rate-limited in core, never on a timer [R03 3] | the global refresh key; the key-bar hint shows a cooldown ring |
| Redaction | serial, IP, access code, `sn` fields masked before anything reaches the UI layer | enforced in core; the TUI adds a test that greps frames for the fixture serial |

There is deliberately no "publish arbitrary JSON" box in v1: malformed payloads can drop the connection [R03 8.1], and
raw publish belongs to the CLI's `debug raw-publish --unsafe`. The command line (`:`) can still run it.

### 3.10 Settings and profiles (`0`, `g s`)

```text
 ◆ Workshop │ 1 Dash 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT▐0 Set▌    │ ▂▄▆█ -48 ● LIVE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Settings ───────────╮╭─ Profiles ─────────────────────────────────────────────────────────────────────────────── 3 ─╮
│ ▸ Profiles           ││    Name        Model     Host             Serial             Trust        Status             │
│   Appearance         ││  ▸ ● workshop  A1 mini   <PRINTER_IP>     030••••••••••••    pin sha256   connected -48 dBm  │
│   Motion             ││    ○ garage    A1 mini   <PRINTER_IP>     030••••••••••••    CA + CN      offline, Dec 20    │
│   Keys               ││    ○ demo      simulator —                —                  —            built-in           │
│   Safety             ││                                                                                              │
│   Notifications      ││  Access code  ••••••••  (r reveal 5 s) · secret-tool    TLS 1.2 · SPKI pin ✓ · CN = serial ✓ │
│   Camera             ││                                                                                              │
│   Diagnostics        ││  a add (wizard)   e edit   D delete   enter switch   t re-trust (TOFU)   d doctor            │
│   About              ││                                                                                              │
│                      │╰──────────────────────────────────────────────────────────────────────────────────────────────╯
│                      │╭─ Appearance ─────────────────────────────────────────────────────────── saved to state.json ─╮
│                      ││ Theme        ◀ molten ▶        molten · frost · phosphor · custom theme file                 │
│                      ││ Colour       auto (truecolor)    auto · truecolor · 256 · 16 · mono                          │
│                      ││ Glyphs       ◀ unicode ▶       nerd · unicode · ascii                                        │
│                      ││ Borders      ◀ rounded ▶       rounded · plain · heavy · ascii                               │
│                      ││ Density      ◀ comfortable ▶   comfortable · compact                                         │
│                      ││ Clock        24 h                24 h · 12 h                                                 │
│                      ││                                                                                              │
│                      ││ Preview   ▕████████████▓▒░······▏  ● ok  ▲ warn  ✗ error  ◆ accent   218.4 °C → 220          │
│                      ││                                                                                              │
│                      │╰──────────────────────────────────────────────────────────────────────────────────────────────╯
│                      │╭─ Motion · Notifications ─────────────────────────────────────────────────────────────────────╮
│                      ││ Motion       ◀ full ▶          full · reduced · off   (SSH → reduced, unfocused → paused)    │
│                      ││ Frame cap    20 fps              5 · 10 · 20 · 30                                            │
│                      ││ Celebration  [x] on print finished    Splash  [x] on start    Bell  [ ] on finish / failure  │
│                      ││ Desktop notification  [x] when terminal unfocused (OSC 9 / 777)                              │
│                      ││ Measured     view 1.8 ms · paint 0.9 ms · 6.2 fps avg · idle 0 wakeups/s        F9 frame HUD │
│                      ││                                                                                              │
│                      ││                                                                                              │
│                      ││                                                                                              │
│                      ││                                                                                              │
╰──────────────────────╯╰──────────────────────────────────────────────────────────────────────────────────────────────╯
 ? help  : cmd  ^P palette  j/k section  tab pane  h/l change  enter apply  a add profile  d doctor  esc back     dev ✓ 
```

```text
 ◆ Workshop │ 1 2 3 4 5 6 7 8 9▐0 Set▌                      │ ▂▄▆█ ● LIVE 14:32 
╭─ Profiles ─────────────────────────────────────────────────────────────── 3 ─╮
│  ▸ ● workshop  A1 mini  <PRINTER_IP>  pin   connected -48 dBm                │
│    ○ garage    A1 mini  <PRINTER_IP>  CA    offline                          │
│    ○ demo      simulator                                                     │
│  Access code •••••••• (r reveal)                     a add  e edit  D delete │
│                                                                              │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Appearance · Motion ────────────────────────────────────────────────────────╮
│ Theme   ◀ molten ▶                                  Colour  auto (truecolor) │
│ Glyphs  ◀ unicode ▶                                      Borders ◀ rounded ▶ │
│ Motion  ◀ full ▶                                            Frame cap 20 fps │
│ [x] Celebration  [x] Splash  [ ] Bell  [x] Desktop notification              │
│                                                                              │
│ Preview ▕████████▓▒░····▏ ● ok ▲ warn ✗ error  218.4 °C → 220                │
│                                                                              │
│                                                                              │
│                                                                              │
│ sections: Profiles · Appearance · Motion · Keys · Safety · About         j/k │
│                                                                              │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
 ? help  tab pane  h/l change  enter apply  a add  d doctor  esc back           
```

| Section | Contents | Storage |
|---|---|---|
| Profiles | list, status, switch (`enter`), add (wizard: discovery or manual, `templateInput` for IP, `Masked` input for the code), edit, delete, re-trust TLS pin, run doctor | every change runs the CLI's own command through `deps.runner` (`profile add`, `profile remove`, `profile set-code`, `profile trust`, `doctor`), so there is one implementation and one secrets path (10-arch §14.4); the TUI never reads or writes the access code itself |
| Appearance | theme, colour depth override, glyph tier, border style, density, clock format, live preview strip | `deps.prefs: UiStateStore` → the `ui` object of `state.json` (10-arch §14.1). `config.conf` `ui { }` holds the hand-edited defaults; a value changed here wins over it and is shown with its origin |
| Motion | level, frame cap, celebration, splash, bell, desktop notification, measured frame cost | same |
| Keys | read-only table of the effective keymap; "open keymap file" (`suspend { $EDITOR }` [R01 section 2]); rebinding through Glyphora `KeyBindings.rebind(keymap)` [G `KeyBindings.scala:236`] | `keymap` file in the config dir |
| Safety | **read-only** view of the effective limits and their origin (built-in, `config.conf`, profile): soft and hard temperature maxima, jog step cap, extrude cap, state-age limit, confirm policy. "Open config" runs `$EDITOR` (`suspend`) | nothing here can relax a rule: `Limits.merge` only ever lowers a limit, tiers and the typed stop are not configurable, and there is no "allow controls while paused" switch (10-arch §8.2). The one thing a user can add is more asking: `safety.confirm = "always"` |
| Notifications | finish/fail/HMS: toast, bell, desktop (`notifyDesktop(title, body)` [G `TuiApp.scala:209`]), external command hook | config |
| Camera | renderer, thumbnail policy, snapshot directory | `state.json` `ui` |
| Diagnostics | terminal capabilities (colour depth, graphics protocol, sync output, keyboard protocol — copied from Glyphora's `examples/doctor`), frame timing HUD, log path, versions | read-only |

Access code display: masked `••••••••`; `r` reveals for 5 s; never copied to the clipboard by `y`, never in frames used
for golden tests.

### 3.11 Printer picker / discovery (`g p`, or start-up without a usable profile)

```text
 ◆ bambu                                                                                     no printer selected  14:32 
                                                                                                                        
                                      ██████   █████  ███    ███ ██████  ██    ██                                       
                                      ██   ██ ██   ██ ████  ████ ██   ██ ██    ██                                       
                                      ██████  ███████ ██ ████ ██ ██████  ██    ██                                       
                                      ██   ██ ██   ██ ██  ██  ██ ██   ██ ██    ██                                       
                                      ██████  ██   ██ ██      ██ ██████   ██████                                        
                                           a1 mini · local control · no cloud                                           
                                                                                                                        
  ╭─ Discovered on this network ──────────────────────────────────────────────────────────────────────── ⠋ scanning ─╮  
  │    Name            Model     Address          Serial             Mode   Signal       Firmware      Bind    Seen  │  
  │  ▸ Workshop        A1 mini   <PRINTER_IP>     030••••••••••••    lan    ▂▄▆█ -45     01.08.01.00   free    1 s   │  
  │    Garage          A1 mini   <PRINTER_IP>     030••••••••••••    cloud  ▂▄▆  -61     01.08.01.00   occ.    3 s   │  
  │    (P1S — other model, read-only support)     01P••••••••••••    lan    ▂▄   -70     01.07.00.00   free    4 s   │  
  │                                                                                                                  │  
  │                                                                                                                  │  
  │    ⠋ listening on UDP 2021 + 1990 (passive SSDP) · 3 found in 6 s                    source address = Location ✓ │  
  ╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯  
  ╭─ Saved profiles ─────────────────────────────────────────────────────────────────────────────────────────────────╮  
  │    ● workshop      A1 mini   <PRINTER_IP>     pin sha256   last connected today 12:25        ← default           │  
  │    ○ garage        A1 mini   <PRINTER_IP>     CA + CN      last connected Dec 20                                 │  
  │    ○ demo          simulator (offline, deterministic)                                                            │  
  │                                                                                                                  │  
  ╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯  
  ╭─ Manual ─────────────────────────────────────────────────────────────────────────────────────────────────────────╮  
  │  Host ▏<PRINTER_IP>      ▕   Serial ▏030                ▕   Access code ▏••••••••▕   [ Enter  Connect ]          │  
  │                                                                                                                  │  
  │  On the printer: Settings → WLAN → LAN Only Mode on → Developer Mode on → access code; Settings → Device: serial │  
  │                                                                                                                  │  
  ╰──────────────────────────────────────────────────────────────────────────────────────────────────────────────────╯  
                                                                                                                        
                                                                                                                        
                                                                                                                        
                                                                                                                        
                                                                                                                        
 j/k move  enter connect  a save as profile  m manual  r rescan  d demo mode  ? help  q quit                      dev ✓ 
```

```text
 ◆ bambu                                              no printer selected 14:32 
                       ◆ bambu · a1 mini · local control                        
                                                                                
╭─ Discovered ──────────────────────────────────────────────────── ⠋ scanning ─╮
│  ▸ Workshop  A1 mini  <PRINTER_IP>  lan    ▂▄▆█ -45  01.08.01.00             │
│    Garage    A1 mini  <PRINTER_IP>  cloud  ▂▄▆  -61  01.08.01.00             │
│                                                                              │
│  ⠋ passive SSDP · UDP 2021 + 1990                                    2 found │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Saved profiles ─────────────────────────────────────────────────────────────╮
│  ● workshop  A1 mini  pin   last connected today 12:25   ← default           │
│  ○ garage    A1 mini  CA    last connected Dec 20                            │
│  ○ demo      simulator (offline)                                             │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Manual ─────────────────────────────────────────────────────────────────────╮
│  Host ▏<PRINTER_IP>  ▕ Serial ▏030           ▕ Code ▏••••••••▕               │
│  LAN Only Mode + Developer Mode must be on (printer screen)                  │
╰──────────────────────────────────────────────────────────────────────────────╯
                                                                                
                                                                                
                                                                                
                                                                                
                                                                                
 j/k move  enter connect  a save  m manual  r rescan  d demo  q quit            
```

| Element | Source | Notes |
|---|---|---|
| Discovered rows | passive SSDP-like NOTIFY on UDP 2021 (+1990): `USN` serial, `Location` IP, `DevModel` (`N1` = A1 mini), `DevName`, `DevSignal`, `DevConnect` lan/cloud, `DevBind`, `DevVersion` [R04 3.2] | listener runs only while this screen is open; de-duplicated by serial; rows fade in (A27); non-A1-mini models are listed but marked |
| "source address = Location" mark | datagram source vs `Location` | mismatch = warning row, never auto-connect [R04 3.3] |
| Saved profiles | `deps.profiles` | `demo` is always present |
| Manual entry | host, serial, access code | serial validated (no `+ # /`, no whitespace) [R02 7.2] |
| Connect | core connect sequence; first connection shows the TLS trust result (CA + `CN == serial`, pin stored; TOFU prompt with fingerprint if the chain does not validate) [R04 6.2] | TOFU prompt is a thick-border modal showing subject, issuer, validity, SHA-256, `CN == serial` |
| Empty state | "no printers heard in 10 s — broadcast does not cross VLANs; firewall must allow UDP 2021; or press m" | |

---

## 4. States: connecting, connection lost, idle, finished, failed

**Start-up splash** (`chrome/Splash.scala`, golden `title-*`). The name is printed row by row from the bed up in 0.9 s,
a gleam passes over it in the last 0.3 s, and the dashboard follows. It shows half way:

```text
                                 ░░░░░░      ░░░░    ░░      ░░  ░░░░░░    ░░    ░░
                                 ░░    ░░  ░░    ░░  ░░░░  ░░░░  ░▼    ░░  ░░    ░░
                                 ██████    ████████  ██  ██  ██  █░░░░░    ░░    ░░
                                 ██    ██  ██    ██  ██      ██  ██    ██  ██    ██
                                 ██████    ██    ██  ██      ██  ██████    ████████
                               ▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔

                                         A1 mini  ·  local control, no cloud

                                            ⠸ connecting to the printer…
```

It holds nobody up: the connection is made meanwhile; any key ends it and still does what it does; a question, an
outage or an alert ends it at once. Glyphora's own `SplashScreen` cannot do either: it swallows the key and never ends
early. There is none with `--no-splash`, `ui.splash = false`, any motion level but `full`, or less than 60x16. Its time
starts after the first frame, because a cold JVM can take longer over that than the whole splash lasts.

**Connection lost** — the last known values stay on screen without colours, under a double-border modal that says why,
for how long, and when the next attempt is (1 s doubling to 30 s [R03 8.1]). CONNACK 5 (wrong access code) and an
untrusted certificate end the attempts: the modal then says `NO CONNECTION`, what to do, and that it is not tried again
by itself. The mockups below show the full design. Built so far (golden `connection-lost-*`): no `retry now`, which
needs a call that `PrinterSession` does not have; no `switch printer` and `doctor` (they come with the picker and the
`;` keys); no check marks per step and no dashed frames.

```text
 ◆ Workshop │▐1 Dash▌ 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set   │ ▂ --- ◌ LOST 47s 14:32 
 ◌ offline since 14:31:20 · controls disabled · data shown is the last known state                        [r] retry now 
┌╌ Job ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ STALE ╌┐┌╌ Camera ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐
╎ benchy_PLA_0.2mm.gcode.3mf                                         STALE 00:47 ╎╎                                    ╎
╎                                                                                ╎╎             no signal              ╎
╎  63 %  ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒··························· ╎╎        last frame 00:49 ago        ╎
╎                                                                                ╎╎                                    ╎
╎ Layer 142 / 225 · last known                         ETA unknown while offline ╎╎                                    ╎
╎                                                                                ╎╎                                    ╎
└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘
                           ╔════════════════════════════════════════════════════════════════╗                           
                           ║                                                                ║                           
                           ║                       ◌  CONNECTION LOST                       ║                           
                           ║                                                                ║                           
                           ║             Workshop · A1 mini · <PRINTER_IP>:8883             ║                           
                           ║                                                                ║                           
                           ║  last report 00:47 ago  ·  showing last known values (STALE)   ║                           
                           ║                                                                ║                           
                           ║      reconnecting in 6 s   ▕████████▌       ▏   attempt 4      ║                           
                           ║               backoff 1 → 2 → 4 → 8 → 16 → 30 s                ║                           
                           ║                                                                ║                           
                           ║    ✓ network interface up            ✗ TCP 8883 unreachable    ║                           
                           ║    ○ TLS / CN = serial               ○ MQTT CONNACK            ║                           
                           ║                                                                ║                           
                           ║    Common causes: printer asleep or powered off · Wi-Fi drop · ║                           
                           ║    too many LAN clients (close Bambu Studio / Home Assistant). ║                           
                           ║                                                                ║                           
                           ║   [ r  Retry now ]   [ g p  Switch printer ]   [ d  Doctor ]   ║                           
                           ║                                                                ║                           
                           ╚════════════════════════════════════════════════════════════════╝                           
┌╌ Nozzle ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐┌╌ Bed ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐┌╌ Motion ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐
╎ 218.4 °C ?                      stale ╎╎ 60.0 °C ?                       stale ╎╎ values frozen                      ╎
╎                                       ╎╎                                       ╎╎                                    ╎
╎                                       ╎╎                                       ╎╎                                    ╎
└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘
 r retry now  g p switch printer  d doctor  9 MQTT log  ? help  q quit                              reconnect attempt 4 
```

```text
 ◆ Workshop │▐1 Dash▌ 2 3 4 5 6 7 8 9 0                     │ ▂    ◌ LOST 14:32 
┌╌ Job ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐
╎ benchy_PLA_0.2mm.gcode.3mf                                       STALE 00:47 ╎
╎  63 %  ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒···························· ╎
└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘
          ╔══════════════════════════════════════════════════════════╗          
          ║                                                          ║          
          ║                    ◌ CONNECTION LOST                     ║          
          ║         last report 00:47 ago · values are STALE         ║          
          ║                                                          ║          
          ║      reconnecting in 6 s  ▕██████▌     ▏  attempt 4      ║          
          ║                                                          ║          
          ║   ✓ interface up        ✗ TCP 8883 unreachable           ║          
          ║   ○ TLS / CN = serial   ○ MQTT CONNACK                   ║          
          ║                                                          ║          
          ║        [ r Retry ]  [ g p Switch ]  [ d Doctor ]         ║          
          ║                                                          ║          
          ╚══════════════════════════════════════════════════════════╝          
┌╌ Nozzle ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐┌╌ Bed ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐┌╌ Motion ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┐
╎ 218.4 °C ?        stale ╎╎ 60.0 °C ?         stale ╎╎ frozen                 ╎
╎                         ╎╎                         ╎╎                        ╎
╎                         ╎╎                         ╎╎                        ╎
└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘└╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌┘
 r retry now  g p switch printer  d doctor  9 MQTT log  q quit                  
```

**Idle** — the hero becomes a calm `READY` with the last job and the three most likely next actions. If heaters are on
while idle, the alert strip warns and offers `0` cool down [R03 8.2].

```text
 ◆ Workshop │▐1 Dash▌ 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ● IDLE 14:32 
 ╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌╌ 
╭─ Job ─────────────────────────────────────────────────────────────────── IDLE ─╮╭─ Camera ─────────────────────── 6 ─╮
│                                                                                ││ ▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄ │
│                    ██████  ███████  █████  ██████  ██    ██                    ││ ░░░░░░░░░░░░▒▒▓▓██▓▓▒▒░░░░░░░░░░░░ │
│                    ██   ██ ██      ██   ██ ██   ██  ██  ██                     ││ ░░░░░░░░░░░░░░▒▓██▓▒░░░░░░░░░░░░░░ │
│                    ██████  █████   ███████ ██   ██   ████                      ││ ░░░░░░░░░░░░░░░░▐▌░░░░░░░░░░░░░░░░ │
│                    ██   ██ ██      ██   ██ ██   ██    ██                       ││ ░░░░░░░░░░░▄▄▄▄▄██▄▄▄▄░░░░░░░░░░░░ │
│                    ██   ██ ███████ ██   ██ ██████     ██                       ││ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
│                                                                                ││ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
│ Workshop is idle · nozzle 27 °C · bed 24 °C · plate status unknown (no sensor) ││ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │
│                                                                                ││ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │
│  [ 5 Print a file ]   [ u Upload & print ]   [ 7 Controls ]   [ 4 Filament ]   ││ ● live · 0.8 fps           1 s ago │
│                                                                                ││                                    │
╰────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────╯
╭─ Last job ─────────────────────────────────────────────────────────────────────╮╭─ Motion ───────────────────────────╮
│ Last job   benchy_PLA_0.2mm.gcode.3mf                                          ││ Speed  — (no job)                  │
│ Result     ✓ finished Dec 25 15:44 · 3h 15m · 225 layers                       ││ Part fan  ·   0 %                  │
│ Filament   23.4 g PLA (A1)                                                     ││ Heatbreak ·   0 %                  │
│                                                                                ││ Light  ○ off      SD ✓  nozzle 0.4 │
│ enter  print again (preflight)                          t timelapse  h history ││ Homed  X ✓ Y ✓ Z ✓   Wi-Fi -48 dBm │
╰────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────╯
╭─ Nozzle ──────────────────────────────╮╭─ Bed ─────────────────────────────────╮╭─ Events ─────────────────────── 8 ─╮
│  27.3 °C                        → off ││  24.1 °C                        → off ││ 15:44 ✓ print finished             │
│                                       ││                                       ││ 15:44 ● cooling                    │
│ ▕███                                ▏ ││ ▕███████████                        ▏ ││ 14:31 ● layer 142 / 225            │
│ 0                                 300 ││ 0                                  80 ││ 12:29 ▶ print started              │
│                                       ││                                       ││                                    │
│ ▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁ 10m ││ ▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁ 10m ││                                    │
│ ambient                 heaters off ✓ ││ ambient               safe to touch ✓ ││                                    │
╰───────────────────────────────────────╯╰───────────────────────────────────────╯╰────────────────────────────────────╯
                                                                                                                        
                                                                                                                        
                                                                                                                        
                                                                                                                        
 ? help  : cmd  ^P palette  5 files  u upload  enter print again  L light  ^R refresh  q quit                     dev ✓ 
```

```text
 ◆ Workshop │▐1 Dash▌ 2 3 4 5 6 7 8 9 0                     │ ▂▄▆█ ● IDLE 14:32 
╭─ Job ───────────────────────────────────────────────────────────────── IDLE ─╮
│                                                                              │
│                                  R E A D Y                                   │
│                 Workshop is idle · nozzle 27 °C · bed 24 °C                  │
│                                                                              │
│          [ 5 Print a file ]   [ u Upload & print ]   [ 7 Controls ]          │
│                                                                              │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Last job ───────────────────────────────────────────────────────────────────╮
│ Last   benchy_PLA_0.2mm.gcode.3mf                                            │
│        ✓ finished Dec 25 15:44 · 3h 15m · 23.4 g PLA                         │
│ enter print again                                     t timelapse  h history │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Nozzle ────────────────╮╭─ Bed ───────────────────╮╭─ Motion ───────────────╮
│ 27.3°C              off ││ 24.1°C              off ││ Fans off · Light ○     │
│ ▕██                   ▏ ││ ▕██████               ▏ ││ SD ✓           -48 dBm │
│ ▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁ ││ ▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁ ││ Homed X✓ Y✓ Z✓         │
╰─────────────────────────╯╰─────────────────────────╯╰────────────────────────╯
                                                                                
                                                                                
                                                                                
                                                                                
 ? help  5 files  u upload  enter print again  L light  q quit                  
```

**Finished** — the memorable one. Transition `RUNNING -> FINISH`: confetti burst and a gradient `DONE!` (A21), bell and
desktop notification if enabled, then the screen settles into a still summary with one live element: the bed cooling
toward a release temperature (default 45 C, `ui.release-temp`), which is real, useful data (`bed_temper`). The summary is
frozen from the last job snapshot (name and stats are not overwritten after FINISH [R02 7.4]). `esc` or the next job
dismisses it to Idle; it does not time out on its own.

```text
 ◆ Workshop │▐1 Dash▌ 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set    │ ▂▄▆█ -48 ✓ DONE 14:32 
 ✓ print finished 15:44 · bed 52 °C, wait for < 45 °C before removing the part       [enter] print again  [t] timelapse 
╔═ Job ═══════════════════════════════════════════════════════════════ FINISH ✓ ═╗╭─ Camera ─────────────────────── 6 ─╮
║   ·  ✦      ▪   ·       ✧    ·   ▫      ✦    ·     ▪     ✧   ·    ✦      ·   ▫ ║│ ▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄ │
║     ▫    ·     ✧    ▪       ·      ✦   ·    ▫       ·   ✧      ▪    ·    ✦   · ║│ ░░░░░░░░░░░░▒▒▓▓██▓▓▒▒░░░░░░░░░░░░ │
║                     ██████   ██████  ███    ██ ███████ ██                      ║│ ░░░░░░░░░░░░░░▒▓██▓▒░░░░░░░░░░░░░░ │
║                     ██   ██ ██    ██ ████   ██ ██      ██                      ║│ ░░░░░░░░░░░░░░░░▐▌░░░░░░░░░░░░░░░░ │
║                     ██   ██ ██    ██ ██ ██  ██ █████   ██                      ║│ ░░░░░░░░░░░▄▄▄▄▄██▄▄▄▄░░░░░░░░░░░░ │
║                     ██   ██ ██    ██ ██  ██ ██ ██                              ║│ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
║                     ██████   ██████  ██   ████ ███████ ██                      ║│ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
║                           benchy_PLA_0.2mm.gcode.3mf                           ║│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │
║            finished 15:44  ·  3h 15m  ·  225 layers  ·  23.4 g PLA             ║│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │
║     ▫    ·     ✧    ▪       ·      ✦   ·    ▫       ·   ✧      ▪    ·    ✦   · ║│ final frame 15:44           s save │
║   ·  ✦      ▪   ·       ✧    ·   ▫      ✦    ·     ▪     ✧   ·    ✦      ·   ▫ ║│                                    │
╚════════════════════════════════════════════════════════════════════════════════╝╰────────────────────────────────────╯
╭─ Cooling down ─────────────────────────────────────────────────────────────────╮╭─ Job temperature ──────────────────╮
│ Bed  52.4 °C  ↓ cooling                           release below 45 °C  ≈ 4 min ││ ▁▂▃▄▅▆▇██████████████████████▇▅▃▂  │
│ ▕█████████████████████████████████████████████████┃                          ▏ ││ nozzle over the whole job          │
│ 0                                       45 ┃ release                        80 ││                                    │
│                                                                                ││ ▁▃▅▇██████████████████████████▇▆▅  │
│ Nozzle 142 °C ↓   part fan ◴ 100 %         parts release more easily when cool ││ bed over the whole job             │
╰────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────╯
╭─ Summary ──────────────────────────────────────────────────────────────────────╮╭─ Events ─────────────────────── 8 ─╮
│ Duration   3h 15m  (est. 3h 14m, +1 min)                                       ││ 15:44 ✓ print finished             │
│ Layers     225 · 0.20 mm                                                       ││ 15:44 ● cooling (stg 50)           │
│ Filament   23.4 g · 7.86 m · A1 PLA #F5A623                                    ││ 15:43 ● layer 225 / 225            │
│ Speed      Standard (1 change)                                                 ││ 14:02 ▲ runout, resumed 28 s       │
│ Pauses     1 · 28 s (filament runout)                                          ││ 12:29 ▶ print started              │
│ HMS        1 warning, resolved                                                 ││                                    │
│                                                                                ││                                    │
│ enter  print again                                       t  download timelapse ││                                    │
│ s  save final snapshot                             esc  back to idle dashboard ││                                    │
│                                                                                ││                                    │
│                                                                                ││                                    │
╰────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────╯
 ? help  : cmd  ^P palette  enter print again  t timelapse  s snapshot  esc dismiss  q quit                       dev ✓ 
```

```text
 ◆ Workshop │▐1 Dash▌ 2 3 4 5 6 7 8 9 0                     │ ▂▄▆█ ✓ DONE 14:32 
╔═ Job ═════════════════════════════════════════════════════════════ FINISH ✓ ═╗
║   ·  ✦      ▪   ·       ✧    ·   ▫      ✦    ·     ▪     ✧   ·    ✦      ·   ║
║                                ✦  D O N E  ✦                                 ║
║                          benchy_PLA_0.2mm.gcode.3mf                          ║
║              finished 15:44 · 3h 15m · 225 layers · 23.4 g PLA               ║
║     ▫    ·     ✧    ▪       ·      ✦   ·    ▫       ·   ✧      ▪    ·    ✦   ║
╚══════════════════════════════════════════════════════════════════════════════╝
╭─ Cooling down ───────────────────────────────────────────────────────────────╮
│ Bed 52.4 °C ↓ cooling                                release < 45 °C ≈ 4 min │
│ ▕███████████████████████████████████████████████┃                          ▏ │
│ Nozzle 142 °C ↓ · part fan ◴ 100 %                                           │
╰──────────────────────────────────────────────────────────────────────────────╯
╭─ Summary ────────────────────────────────────────────────────────────────────╮
│ Duration 3h 15m (est. 3h 14m)                       Filament 23.4 g · 7.86 m │
│ Pauses 1 · 28 s (runout)                             HMS 1 warning, resolved │
│                                                                              │
│ enter print again   t timelapse                     s snapshot   esc dismiss │
╰──────────────────────────────────────────────────────────────────────────────╯
                                                                                
                                                                                
                                                                                
                                                                                
 ? help  enter print again  t timelapse  s snapshot  esc dismiss                
```

**Failed** — transition to `FAILED`: one glitch hit and a red flash (A22), hazard stripes that march for ten seconds and
then stop, the decoded `print_error` and active HMS in a thick panel, and a short "what now" list. No celebration
elements, no looping motion.

```text
 ◆ Workshop │▐1 Dash▌ 2 Job 3 Temps 4 Filament 5 Files 6 Cam 7 Control 8 Events 9 MQTT 0 Set  │ ▂▄▆█ -48 ✗ FAILED 14:32 
 ✗ print failed at layer 97 · print_error 0300_400C · 1 active HMS                     [8] details  [w] wiki  [c] clear 
┏━ Job ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━ FAILED ✗ ━┓╭─ Camera ─────────────────────── 6 ─╮
┃ ▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚ ┃│ ▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄▄ │
┃                                                                                ┃│ ░░░░░░░░░░░░▒▒▓▓██▓▓▒▒░░░░░░░░░░░░ │
┃                   ███████  █████  ██ ██      ███████ ██████                    ┃│ ░░░░░░░░░░░░░░▒▓██▓▒░░░░░░░░░░░░░░ │
┃                   ██      ██   ██ ██ ██      ██      ██   ██                   ┃│ ░░░░░░░░░░░░░░░░▐▌░░░░░░░░░░░░░░░░ │
┃                   █████   ███████ ██ ██      █████   ██   ██                   ┃│ ░░░░░░░░░░░▄▄▄▄▄██▄▄▄▄░░░░░░░░░░░░ │
┃                   ██      ██   ██ ██ ██      ██      ██   ██                   ┃│ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
┃                   ██      ██   ██ ██ ███████ ███████ ██████                    ┃│ ░░░░░░░░░░▐███████████▌░░░░░░░░░░░ │
┃                                                                                ┃│ ▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒ │
┃                           benchy_PLA_0.2mm.gcode.3mf                           ┃│ ▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓ │
┃                 stopped at layer 97 / 225 (43 %) after 1h 33m                  ┃│ last frame 14:02            s save │
┃ ▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚ ┃│                                    │
┃                                                                                ┃│                                    │
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛╰────────────────────────────────────╯
┏━ What happened ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓╭─ Failure point ────────────────────╮
┃ print_error  0300_400C                      decoded from 50348044 (0x0300400C) ┃│ ▁▂▃▄▅▆▇███████████▇▅▃▁             │
┃              <text from bundled device_error table> — e.g. print was cancelled ┃│ nozzle · failed 14:02              │
┃                                                                                ┃│                                    │
┃ ▲ serious   HMS_0300_0100_0001_0007   mc              w open wiki (OSC 8 link) ┃│ layer bar ▕█████████▌            ▏ │
┃              <text from bundled hms_en.json>                                   ┃│ 43 % · 97 / 225                    │
┃                                                                                ┃│                                    │
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛╰────────────────────────────────────╯
╭─ What now ─────────────────────────────────────────────────────────────────────╮╭─ Events ─────────────────────── 8 ─╮
│ 1  Check the printer: is filament tangled, the nozzle clogged, the part loose? ││ 14:02 ✗ FAILED at layer 97         │
│ 2  Remove the failed part and clear the build plate.                           ││ 14:02 ▲ HMS raised (serious)       │
│ 3  c  clear the error on the printer (print.clean_print_error)                 ││ 14:01 ● layer 97 / 225             │
│ 4  enter print again (preflight)  ·  8 full event log  ·  s save last frame    ││ 12:41 ● printing                   │
│                                                                                ││ 12:29 ▶ print started              │
│ Heaters: nozzle 0 (off) · bed 0 (off)                      bed 58 °C ↓ cooling ││                                    │
│                                                                                ││                                    │
│ ! Do not resume/retry until the cause is fixed.     esc back to idle dashboard ││                                    │
│                                                                                ││                                    │
╰────────────────────────────────────────────────────────────────────────────────╯╰────────────────────────────────────╯
 ? help  : cmd  ^P palette  c clear error  w wiki  8 events  enter print again  s snapshot  esc dismiss           dev ✓ 
```

```text
 ◆ Workshop │▐1 Dash▌ 2 3 4 5 6 7 8 9 0                     │ ▂▄▆█ ✗ FAIL 14:32 
┏━ Job ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━ FAILED ✗ ━┓
┃ ▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚ ┃
┃                              ✗  F A I L E D  ✗                               ┃
┃                          benchy_PLA_0.2mm.gcode.3mf                          ┃
┃                stopped at layer 97 / 225 (43 %) after 1h 33m                 ┃
┃ ▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚▚ ┃
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
┏━ What happened ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓
┃ print_error 0300_400C                                           (0x0300400C) ┃
┃   <text from bundled device_error table>                                     ┃
┃ ▲ serious HMS_0300_0100_0001_0007 mc                                  w wiki ┃
┃   <text from bundled hms_en.json>                                            ┃
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
╭─ What now ───────────────────────────────────────────────────────────────────╮
│ Fix the cause, clear the plate, then:                                        │
│ c clear error   enter print again                      8 events   s snapshot │
│ Heaters off · bed 58 °C ↓                                        esc dismiss │
╰──────────────────────────────────────────────────────────────────────────────╯
                                                                                
                                                                                
                                                                                
                                                                                
 ? help  c clear error  w wiki  8 events  enter print again  esc dismiss        
```

Other hero variants (no separate mockup): **skeleton** (before the first full push: `skeleton()` blocks in the hero and
gauges, "waiting for full push…" with a spinner); **preparing** (`PREPARE`/`SLICING`: percent forced to 0, an
`indeterminateBar()` plus `gcode_file_prepare_percent`); **paused** (hero bar breathes, state word `PAUSED` in `warn`,
the stage text says why — `stg_cur` 6 runout, 16 user, 17 front cover, 35 clog… — and `p` resume is offered beside it);
**monitor-only** (alert strip banner, controls dimmed).

---

## 5. Animation spec

Animations are referenced elsewhere in this doc as A01..A30.

### 5.1 How animation runs on Glyphora (verified at `v0.20.0`)

- **No `tickRate` is configured.** Reading `AnimationClock.elapsedEvery(interval)` inside `view` is a tracked read that
  also registers frame demand; the app arms one ticker at the shortest interval anything on the current frame asked for
  and disarms it when a frame asks for nothing. If `config.tickRate` *is* set the demand is ignored and the runner ticks
  at that fixed rate forever [G `AnimationClock.scala:71-84` and its header comment]. Toasts, effects and pending key
  sequences keep the ambient ticker alive on their own, so they need no tick rate either
  [G `TuiApp.scala:318-320, 407-408, 1204-1205`]. Measured by
  `TickSpikeSpec` (ROADMAP M0-07) on the headless backend and once in a real pseudo-terminal: one draw per 80 ms while a
  spinner is up, a toast leaves on time, and no draw at all when nothing moves (numbers in 10-arch §0).
- **Tick granularity (this fixes every duration below).** Effects, toasts and `animateTo` tweens are not in the
  element tree; while one is alive the ambient ticker runs at `AnimationClock.DefaultInterval` = **80 ms**
  [G `AnimationClock.scala:56`, `AmbientTicker.scala` `retarget`]. A custom widget may ask for a shorter interval with
  `elapsedEvery`, and only then does the frame rate rise. So an effect or tween lasting less than 160 ms is drawn in
  one or two frames and reads as a flicker, not a motion. Rules: every effect and tween duration is a **multiple of
  80 ms and at least 160 ms**; the catalogue lists the frame count; anything that would need less is a state change
  with no animation. Widget intervals (the `Interval` column) are the only place shorter periods appear, and they are
  capped by `ui.frame-cap`.
- **Value tweens**: `signal.animateTo(target, duration, easing)` on `Signal[Double]`/`Signal[Int]`, stepped by the
  runtime and requesting redraws itself [G `SignalMotion.scala:35`, `TuiApp.scala:765`].
- **Frame effects**: `runEffect(key, effect, scope = "element-key")` post-processes the rect of the element with that
  `.key(...)`; keyed effects restart instead of stacking [G `TuiApp.scala:322-336`]. Effects available:
  `fadeIn fadeOut coalesce dissolve sweepIn slideIn slideInFromRight typewriter pulse hslShift paint glitch evolve`,
  combinators `sequence parallel delay repeat reversed pingPong filtered patterned` [G `Effect.scala:79-300`].
  Custom effects implement `trait Effect { def process(elapsed, buffer, area): Unit; def duration: Duration }`
  [G `Effect.scala:16-22`].
- **Custom animated widgets** implement `trait Widget { def render(area: Rect, buffer: Buffer): Unit }`
  [G `core/Widget.scala`] and take the elapsed time as a constructor argument (the `…At(elapsed)` convention), so they
  are pure and testable without freezing the global clock.
- **Timers that are not animation** (the 1 s sampler, debounces, the period between idle sweeps, toast-independent
  timeouts) come from `deps.ticker` (`uikit.Ticker`), never from `Async.every`/`Async.after` directly, so tests replace
  them with `ManualTicker` (section 6.9). `AnimationClock` drives only what is drawn.

All of our clock reads go through one gate:

```scala
// motion/Motion.scala; it belongs to UiState, so that every view can reach it
enum MotionKind { case Essential, Ambient }
final class Motion(start: MotionLevel, frameCap: Int = 20):
  val level: Signal[MotionLevel]
  val focused: Signal[Boolean]
  /** Animation time for a caller that wants a frame every `interval`; zero, and no demand for frames, when motion is
    * off, the terminal is unfocused, or motion of this kind is not allowed. */
  def clock(interval: FiniteDuration, kind: MotionKind = Ambient)(using ReactiveScope): FiniteDuration
  def spinner(still: String, kind: MotionKind = Ambient)(using ReactiveScope): String  // `still` while it may not turn
  def breath(period: FiniteDuration)(using ReactiveScope): Double                       // 0 to 1 and back
  /** A number on its way to where it belongs. */
  final class Glide(start: Double):
    def now(using ReactiveScope): Double
    def to(target: Double, time: FiniteDuration, easing: Easing): Unit                  // at once without motion
    def jump(target: Double): Unit
    def flash(time: FiniteDuration): Unit                                               // up, and back to 0
```

`UiState` holds one `Glide` each for the part of the job that is done, both temperatures, the heartbeat and the splash;
only `Update` moves them. `MotionKind.Essential` = motion that carries state with no static equivalent nearby (connection
spinner, transfer progress); everything else is `Ambient`. **Bursts** (backlog, `motion/Burst.scala`): a time-boxed
animation is a `Signal[Option[Long]]` start stamp; the widget reads the clock only while `now - start < duration`, so a
periodic flourish (the idle sweep, A24) is triggered by `deps.ticker.after(period)` and costs frames only during its
1.2 s.

**As built for v0.1** (`MotionSpec`, `AnimatedWidgetsSpec`, golden `moving-*`): the splash and the six animations, where
the catalogue says more than this list, are:

- A04: only the bar moves. Percent, layer and build view show the reported value at once: a number on its way would be
  one that the printer never said. A new job starts from 0.
- A07: the fill is mixed with `shimmer` by up to 60 %, strongest where the temperature is now; while cooling with
  `cool`. An even 18 % was hardly to be seen. None below 256 colours.
- A08: the first value that is known is there at once.
- A14: the spinner stands before the stage while the printer prepares or changes filament. It does not turn while the
  job just prints: that goes on for hours, and would cost 12 frames a second all the time.
- A17: the dot lights up with a report; the spinner stands for it while there is an attempt to connect.
- A19: placeholders for the job, the heaters and the spools until the first full report, not after a failure.

### 5.2 Catalogue

Duration = effect or tween length, always a multiple of the 80 ms ambient tick and never below 160 ms (5.1).
Interval = the frame interval a custom widget requests while the animation is active (`full` level; the frame cap
applies on top); "effect" / "tween" in that column means the 80 ms ambient tick.
Cost = cells that change per frame at 120x36 (Glyphora diffs frames, so terminal output is proportional to this; the
view itself is re-evaluated per frame, see 5.4).

| ID | Name | Trigger | Duration | Easing | Interval | Implementation | Cost |
|---|---|---|---|---|---|---|---|
| A01 | Splash "first layer" | app start | 1.2 s, any key ends it | linear | 50 ms | `chrome/Splash.scala`, section 4: `Wordmark(progress)` is printed row by row | full frame, once |
| A02 | Screen switch | `Navigate` | 160 ms (2 frames) | `QuadOut` | effect-driven | `runEffect("nav", Effect.slideIn(dir, 160.millis), scope = "content")`; direction = sign of the tab index delta; content column has `.key("content")` | content area, 2 frames |
| A03 | Modal in | `pushScreen` of a modal | 160 ms (2 frames) | `QuadOut` | effect-driven | `runEffect("modal", Effect.fadeIn(160.millis), scope = "modal")` | modal rect |
| A04 | Progress fill tween | `mc_percent` change | 640 ms (8 frames) | `CubicOut` | tween | `motion.tween(shownPercent, pct / 100.0, 640.millis, Easing.CubicOut)`; hero bar and big digits read `shownPercent` (digits round down so they never show a value the printer did not report yet) | hero bar row, 8 frames |
| A05 | Hero shimmer | while `RUNNING` and the hero is visible | 2.4 s period, continuous | linear | 50 ms | CUSTOM `HeroBar` widget: a 6-cell highlight band (`shimmer` colour mixed 60/30/10 %) travels across the *filled* part only; eighth-block edge for sub-cell fill | about 8 cells per frame |
| A06 | Layer-by-layer build view | while `RUNNING`; "commit" on `layer_num` change | nozzle pass 3 s ping-pong; commit 400 ms | pass linear, commit `QuadOut` | 100 ms | CUSTOM `BuildView`: rows = ceil(layer fraction x height) solid, the active row is a bright `━` line with the nozzle glyph `▼` travelling over it, rows above are ghost `░`; on commit the active row flashes `accent2` then turns solid. With a plate thumbnail: the thumbnail is revealed bottom-up to the same fraction (lit below, ghosted above) | 1 row + 1 cell per frame; commit 1 row |
| A07 | Heat glow | heater state `heating` (target > 0, actual < target − 2); slow variant for `cooling` | 1.6 s period (cooling 3 s), until the state changes | sine | 125 ms | `TempGauge` mixes the fill colour between `ramp.at(t)` and that colour lightened 18 % (`Color.mix`); the state arrow `▲` alternates bold. Holding = steady, no clock read | gauge row (about 35 cells) |
| A08 | Number tween | each report that changes a temperature | 400 ms | `QuadOut` | tween | `motion.tween(shownNozzle, v, …)`; displayed with one decimal | 5 cells |
| A09 | Target marker slide | target change | 320 ms (4 frames) | `BackOut` | tween | tween of the marker's ratio in `TempGauge` | 2 cells |
| A10 | Fan spin | fan percent > 0 and panel visible | continuous | linear | `lerp(400 ms at 10 %, 60 ms at 100 %)`, clamped to the frame cap | CUSTOM `FanGlyph`: frame = `(elapsed / interval) % 4` over `◴◷◶◵`; speed is the information | 1 cell per fan |
| A11 | Sparkline scroll | 1 Hz sampler pushes a sample | — (data-driven) | — | none | ring buffer shift; a 33-cell, 10-minute sparkline moves one cell every 18 s | sparkline row, rarely |
| A12 | ETA nudge | finish time changes by >= 2 min | 240 ms (3 frames) | `QuadOut` | effect | `runEffect("eta", Effect.fadeIn(240.millis), scope = "eta")` | 6 cells |
| A13 | AMS feed | tray is `tray_now` and state `RUNNING` or a filament change is active | continuous | linear | 250 ms | `SpoolCard`: three chevrons `▲` under the active card march upward (dim/normal/bold rotation) | 3 cells |
| A14 | Filament-change stepper | `ams_status` main state 0x01 | until idle | — | 80 ms (spinner) | CUSTOM `Stepper`: done steps `✓`, current `spinner().preset(SpinnerPreset.Dots)`, a step completing gets `Effect.paint(ok, 160 ms)` scoped to it | 1-3 cells |
| A15 | HMS strip raise | new HMS with severity <= 3 | in 240 ms; attention pulse 2 x 320 ms; fatal/serious: `Effect.pulse(2.seconds)` until acknowledged (`c`) | `QuadOut` | effect | `Effect.sequence(Effect.slideIn(Top, 240.millis), Effect.repeat(Effect.paint(sevColor, …), 2))` scoped to `"alert"`; over-long text becomes `marquee(text).speed(8)` | 1 row |
| A16 | Toast | `notify(msg, level, duration)` | built-in life 3 s | — | ambient | Glyphora toast stack behind `chrome/Toasts.scala`: a text that is wider than the screen takes up to three rows, and what is told while a question is open waits until it is gone, because toasts lie over everything; a custom slide-in needs a stable key on the toast overlay — UNVERIFIED | toast rect |
| A17 | Link heartbeat | every inbound report | 160 ms decay | `QuadOut` | burst | top-bar dot brightens on each report and decays; it literally shows the data cadence. While reconnecting: `spinner()` + countdown bar (Essential) | 1 cell |
| A18 | Connection lost dim | `LinkState` leaves `Online` for > 3 s | 400 ms, then static | `QuadOut` | effect | `runEffect("stale", Effect.hslShift(/* saturation −60 %, lightness −15 % */ …), scope = "content")`, panels switch to dashed borders (static); on recovery `Effect.coalesce(320.millis)` | content area, once |
| A19 | Skeleton | before the first full push | until data | — | ambient 80 ms | `skeleton()` in hero and gauges | placeholder cells |
| A20 | Camera live pulse | stream open | 1.2 s period | sine | 250 ms | `●` alternates normal/bold; a new frame flashes it for 160 ms; age counter updates at 1 Hz | 1-4 cells |
| A21 | Print finished celebration | `RUNNING -> FINISH` (not on connect to an already-finished job) | 3.5 s, once | gravity + `QuadOut` fade | 50 ms | CUSTOM `ConfettiEffect extends Effect`: about 80 particles (`· ✦ ✧ ▪ ▫` in `accent`, `accent2`, `cool`, `ok`, `info`) with seeded pseudo-random velocity, drawn only over empty cells of the hero (`CellFilter`), then `animatedText("DONE!").effect(TextEffect.Gradient(progress))` settling to static. Also `notifyDesktop`, optional bell, `taskbarState` | hero panel, 70 frames |
| A22 | Print failed | `-> FAILED` | glitch 480 ms; red flash 320 ms; hazard march 10 s then static | — | effect, then 500 ms | `Effect.parallel(Effect.glitch(0.6, 480.millis), Effect.paint(error, …))` scoped to the hero; `HazardStripes` widget shifts `▚` one cell per 500 ms for 10 s (burst) | hero panel briefly; 2 rows for 10 s |
| A23 | Paused breathing | `gcode_state == PAUSE` | 2 s period | sine | 250 ms | hero bar fill alternates `progress` ramp and its 25 % darker copy | hero bar row |
| A24 | Idle sweep | every 8 s while idle and focused | 1.2 s | linear | 100 ms during the burst only | `Burst` + gradient band across `READY` | 5 rows, 12 frames per 8 s |
| A25 | Key press feedback | jog / button activation | 160 ms (2 frames) | — | effect | `runEffect("btn", Effect.paint(accent, …), scope = key)`; uses `.pressedStyle` when the mouse is on | button rect |
| A26 | Transfer progress | `TransferProgress` events | tween 240 ms | `QuadOut` | Essential, 100 ms | `multiProgress` row; ratio tweened | 1 row |
| A27 | Discovery | picker open | continuous while listening | — | 80 ms | `spinner().preset(SpinnerPreset.Dots)` in the title; a new row gets `Effect.fadeIn(240.millis)` scoped to its key | 1 cell + a row once |
| A28 | Speed change | `spd_lvl` change | 240 ms (3 frames) | spring | tween | selector highlight slides with `Spring(frequency, damping, dt)`; title chevrons `▶▶▶` count = level | 12 cells |
| A29 | Taskbar mirror | job progress / state | — | — | none | `taskbarProgress(shownPercentOpt)` and `taskbarState(…)` (OSC 9;4) [G `TuiApp.scala:194-199`] — not an in-frame animation, but the terminal tab/taskbar shows print progress | 0 cells |
| A30 | Ack tick / lock flash | command ack; press of a locked control | 320 ms / 240 ms | — | effect | ack: key-bar hint flashes `ok` (or `error` + `Effect.glitch(0.2, 160.millis)`); lock: `Effect.paint(warn, …)` on the Interlocks panel | hint cells / panel |

### 5.3 Reduced motion

Setting `ui.motion = "full" | "reduced" | "off"` (10-arch §14.3; Settings, `M` cycles, `--motion`, env `BAMBU_MOTION`); Glyphora has no
global reduced-motion switch (checked: no such symbol at `v0.20.0`; UPSTREAM candidate).

| Level | Behaviour |
|---|---|
| `full` | everything above, capped at `ui.frame-cap` (default 20 fps) |
| `reduced` | no frame effects (A02, A03, A12, A15 pulse, A18 fade, A21 confetti, A22 glitch, A25, A30), no shimmer, glow, breathing, sweeps or feed chevrons; tweens run at half duration; fans and spinners step at >= 250 ms; celebration is a static `DONE!` with the summary |
| `off` | no clock reads at all: tweens jump to the target, spinners are their first frame, fans show a static glyph plus the percent; the UI repaints only on data and input |

Automatic adjustments: `SSH_CONNECTION` or `SSH_TTY` set -> default `reduced` (not built yet, OPEN-QUESTIONS D10); terminal unfocused
(`onTerminalFocus(false)` [R01 section 2]) -> all motion frozen until focus returns (data still updates); colour depth
below 256 -> shimmer, glow and gradients disabled (they band badly); ASCII glyphs -> `| / - \` instead of the braille spinner.

### 5.4 Frame budget

Targets. `FrameBudgetSpec` checks the number of frames, and that the median frame takes at most 10 ms, with the Flight
Recorder event `io.worxbend.tui.FrameDrawn` [G `JfrEvents.scala`]; the `f9` HUD, a backlog item, would use
`RunnerConfig.withOnFrameTiming` [G `Runner.scala:139`]. Measured at 120x36 without a terminal (`HeadlessBackend`), on two
shared cores: heating up with motion full 14 frames per second, median 2 ms, slowest 8 ms; motion off or unfocused one
frame per second. The share of a core in a real terminal has not been measured.

| Situation | Frames | Target cost |
|---|---|---|
| Idle printer, focused, motion full | 12 frames per 8 s (A24) + 1 per minute (clock) + 1 per report | < 0.5 % of one core |
| Idle printer, unfocused or motion off | 1 per changed report (idle printers go quiet [R03 3]) + 1 per minute; on Dashboard and Temps 1 per 10 s for the sampler: a sample that says the same as the one before is left out for so long | about 0 |
| Printing, dashboard, motion full | 20 fps (A05 dominates) | view + paint <= 4 ms per frame at 120x36, i.e. <= 8 % of one core; aim for <= 3 % |
| Printing, motion reduced | about 1 fps (reports) + 4 fps fans | < 1 % |
| Printing, unfocused | 1 fps (reports) | < 0.5 % |
| Any hidden screen | 0 — not in the element tree, so it reads no clock and no signal | 0 |

Rules that keep it there:

1. One gate (`Motion.clock`) for every clock read: cap, level, focus.
2. A clock tick re-evaluates `view`; keep that cheap with `memo(deps*)(subtree)` around every panel that does not
   animate (AMS strip, events, tables, charts), so only animated leaves rebuild.
3. Animated widgets are leaves that draw into their own rect; never animate layout (no size tweens of panels).
4. Charts and the camera are data-driven only. The 2 h chart re-renders once per second at most (sampler), at rest every 10 s, the camera
   once per frame received.
5. Slow things request slow intervals (`elapsedEvery(250.millis)`, `1.second`); the ticker runs at the shortest interval
   on screen, so one 50 ms shimmer makes everything on that frame tick at 50 ms — therefore the shimmer exists only on
   the dashboard and job hero.
6. A regression test asserts frame counts in **real time** (there is no way to advance Glyphora's ambient ticker by
   hand): with the simulator idle and motion off, only the sampler may cause a draw over 3 wall-clock seconds; printing
   with motion full must stay <= cap x seconds + slack. It is tagged `slow`, excluded from the default test run and
   executed by CI's nightly job and before a release (section 6.9).

---

## 6. Technical design

### 6.1 Module, entry point, run configuration

```scala
// tui/src/io/worxbend/bambu/tui/BambuTui.scala
// the complete picture; captured output, keymap and themes follow with their roadmap tasks
final class BambuTui(deps: TuiDeps) extends TuiApp:
  override def config: RunnerConfig =
    val base = RunnerConfig.Default                       // no tickRate on purpose (section 5.1)
      .withOnTaskError(err => dispatch(Msg.InternalError(err)))     // surface queued-task failures as a toast + log
      .withCaptureStdio(CaptureStdio.Console(ui.strayOutput))          // stray stdout/stderr never paints over the UI
      .withOnFrameTiming(ui.frameStats.record)
    if deps.settings.mouse then base.withMouseCapture else base
  override def inspector: Boolean = deps.settings.experimental         // f12 inspector only for developers
  override def theme: Theme = Themes.glyphora(ui.palette.peek, ui.glyphTier.peek)
  override def bindings: KeyBindings = Keymap.global(this, ui)
  override def onStart(): Unit = …      // section 6.4
  override def onStop(): Unit = …
  override def onResize(size: Size): Unit = ui.dispatch(Msg.Resized(size))
  override def onTerminalFocus(focused: Boolean): Unit = ui.dispatch(Msg.Watched(focused))
  def view(using ReactiveScope, Theme): Element =           // or Splash.view, section 4
    Shell.view(ui, target.profile, deps.settings.zone, activeBindings)
```

picocli owns `main` (`TuiApp.main` is final and ignores args [R01 0.3]); the `tui` subcommand builds `TuiDeps` and calls
the injected `TuiLauncher.launch(deps)` (implemented by `tui.Launcher`: `BambuTui(deps).run()`); on `Left(error)` it
prints `error.message` to stderr and returns the internal exit code. Launch options the TUI needs from the CLI
(20-cli §8.11.2): `--printer`, `--demo[=SCENARIO]`, `--replay <file.jsonl>`,
`--theme`, `--motion`, `--ascii`, `--mouse`, `--screen <name>`, `--no-splash`, `--record <cast>` (asciicast through
`RunnerConfig.withRecording` [G `Runner.scala:152`]). Non-TTY: `NonInteractivePolicy.Fail` (default) — the CLI's
`status`/`watch` are the non-interactive surfaces.

`Wiring.run` sets `org.jline.terminal.graphemeCluster=false`. Otherwise JLine 4.4.5 asks the terminal for its modes
while it opens it, with reads that return at once (`VMIN=0`), and Glyphora then sometimes got an "end of input" and
closed the dashboard a moment after it had opened (seen in about 1 of 20 starts under load, gone in 80 of 80 with the
property; that a left-over read of the probe is the cause is inferred from JFR and `strace`). Glyphora probes on its
own, so nothing is lost. `smoke-pty.py` checks that the terminal is asked only once.

JVM flag on every launch: `--enable-native-access=ALL-UNNAMED` [R01 0.2]. Logging: nothing may write to the terminal
while the TUI runs; captured stdio goes to a ring shown in Settings -> Diagnostics, the tool's own log is read through
`deps.log` (`LogRingSource`), and core logs go to the state-dir log file [R05 A8].

### 6.2 Core contract (imported, not assumed)

The TUI uses the types of `10-architecture.md` §5 and the seams of its §3.1 **as they are**. There is no adapter file
and no TUI-side copy of a core type. This section only lists what the TUI touches, so a reader does not have to search;
if a name here differs from 10-arch §5, that document is right and this one has a bug. `docs/design/00-contracts.md`
maps the names earlier drafts of this document used to the real ones.

| Need | Type (module) | Used how |
|---|---|---|
| Everything the TUI is given | `uikit.TuiDeps(connector, profiles, initial, settings, launch, runner, jpeg, log, prefs, ticker, clock, io)` | constructor argument of `BambuTui`; built in `app.Wiring` |
| A session | `core.session.PrinterSession` from `SessionLoop.start(deps.connector, target, SessionSettings(SessionMode.LongLived), deps.clock)` (10-arch §7; returns at once, connects on its own virtual thread) | one per TUI run; closed in `onStop` |
| Current state | `session.state: core.model.PrinterState` (wait-free); every field that may be absent is an `Option` | copied into one `Signal[PrinterState]` by the bridge |
| Events | `session.events.subscribe(): Subscription` delivering `core.event.PrinterEvent` values: `StateUpdated`, `LinkChanged`, `GcodeStateChanged`, `StageChanged`, `JobStarted`, `LayerChanged`, `JobPaused`, `JobResumed`, `JobEnded`, `HmsRaised`, `HmsCleared`, `PrintErrorRaised`, `FilamentActivity`, `ControlAuthChanged`, `CommandSent`, `CommandFinished`, `TransferProgress`, `PrinterLog`, `Lagged` | through `tui.RenderBridge` (6.4) |
| Link state | `core.model.LinkState`: `Disconnected`, `Connecting(attempt)`, `Syncing`, `Online`, `Reconnecting(attempt, nextAttemptAt, cause)` | top bar, connection overlays (section 4) |
| Control permission | `state.control: ControlAuth` (`Open`, `SignatureRequired`, `Unknown` only before the first full frame) | monitor-only banner |
| May I send this? | `session.guard.evaluate(command, session.state, GuardOverrides()): Verdict`, pure and cheap, callable on the render thread | dims locked controls, fills the Interlocks panel, decides the modal |
| Verdict | `Allowed(approved)`, `NeedsConfirmation(request: ConfirmRequest, confirm: () => Approved)`, `Refused(violation: GuardViolation)` | 6.3 |
| What to ask | `ConfirmRequest(title, consequence, style)`, `ConfirmStyle.YesNo \| TypedWord(word) \| Checklist(items)` | one modal per style (`chrome/Confirm.scala`); the TUI never invents a style or a word |
| Send | `session.send(approved: Approved): Either[BambuError, CommandOutcome]`, **blocking** | always on `deps.io`; the TUI cannot construct an `Approved`, so it cannot skip the guard |
| Refresh | `session.refresh(): Either[BambuError, Unit]` (core rate-limits `pushall`) | `ctrl+r`, on `deps.io` |
| Files | `session.files: Either[BambuError, FileStore]` (`list`, `size`, `download`, `upload`, `delete`, `makeDirectory`; blocking) | Files screen, on `deps.io`; progress arrives as `TransferProgress` events |
| Camera | `session.camera: CameraSource` → `open(): Either[BambuError, CameraStream]`; `stream.latest: Option[CameraFrame]`, `stream.onFrame(wake)` | latest-wins slot in the bridge (6.4) |
| Camera pixels | `CameraFrame(jpeg, receivedAt, sequence, rgba: Option[RawImage])`; `deps.jpeg: Option[uikit.JpegDecoder]` | `frame.rgba` when present (simulator), else `deps.jpeg` when present (JVM build), else the "no preview in this build" pane (3.6) |
| Discovery | `deps.connector.discovery.listen(window, onAnnouncement)` | picker, on `deps.io` |
| Raw frames for the MQTT screen | the session's raw tap (`SessionSettings.tap`, 10-arch §11), redacted by the screen | bounded ring in `UiState` |
| Profiles | `deps.profiles: Vector[PrinterTarget]` to list and switch. Add, edit, remove, set-code and re-trust are **not** TUI code: the Settings and picker screens call `deps.runner.run(Vector("profile", "add", …))`, so there is one implementation, the CLI's | 3.10, 3.11 |
| Command line `:` and the palette's CLI verbs | `deps.runner: Option[uikit.CommandRunner]` (`run(argv): Result(exitCode, out, err)`, `complete(argv, word)`), implemented in `cli`, wired in `app` | on `deps.io` |
| Timers | `deps.ticker: uikit.Ticker` (`every`, `after`) and `deps.clock: core.port.Clock` | the 1 s sampler, debounce, bursts; tests inject `ManualTicker` and a fixed clock |
| Blocking work | `deps.io: java.util.concurrent.Executor` = core's virtual-thread executor `core.session.Io` (threads `bambu-io-N`) | every call marked blocking above |
| Preferences | `deps.prefs: uikit.UiStateStore` (`load(): UiPrefs`, `save(prefs)`), stored in `state.json` under `ui` by `cli.RememberedUi` over `config.StateStore` | v0.1: the motion level (`M`) and the last screen, saved when the user changes them (`state/PrefsDesk.scala`: one write at a time, on `deps.io`, and once more on the way out if need be). `--screen` wins over the last screen and is not remembered, and neither is `--motion`. With `--demo`, `--replay` or a printer without a profile nothing is remembered. Later: theme, glyphs, camera renderer |
| Tool log | `deps.log: uikit.LogRingSource` | Settings → Diagnostics, Log screen |
| Errors | `core.error.BambuError` (`message`, `hint`, `kind`) | toasts and modals print `session.describe(error)` |

Signals only repaint on `!=` [R01 section 3], which the immutable `PrinterState` tree gives for free.

Two rules that follow from the contract:

1. **No TUI knowledge of tiers.** Which actions ask, with which words, is decided by core and arrives in
   `ConfirmRequest`. The TUI has no table of its own, so it cannot drift from the CLI. (Pause never asks: it is `Safe`
   in core's catalog, 10-arch §7.4.)
2. **No blocking call on the render thread or on Glyphora's `Async` pool.** `Async` has `max(2, availableProcessors)`
   platform worker threads and 256 queued submissions, and admission throws when full [G `runtime/Async.scala:92, 230`];
   a few long-lived blocking reads (camera, discovery, an FTPS transfer, a `send` waiting for its ack) would occupy
   it on a small machine. `Async.scope()` is used only to *scope the delivery* of
   results (latest-wins, cancel on leave); the work itself runs on `deps.io`.

### 6.3 State, messages, update, view

Glyphora is signals + a pure `view`, not Elm. We keep an Elm-shaped discipline on top of it so the UI stays testable:
**views read signals and emit `Msg`s; only `Update` writes signals; only `Update` talks to ports.**

```scala
// state/UiState.scala — all fields are created once, as fields (never inside view)
final class UiState(nothingKnown: PrinterState, now: Instant, val motion: Motion, splash: Boolean = false):
  val screen: Signal[ScreenId]            = Signal(ScreenId.Dashboard)
  val printer: Signal[PrinterState]       = Signal(nothingKnown)            // link and freshness are part of it
  val hero: Signal[HeroMode]              = Signal(HeroMode.Skeleton)       // Skeleton|Idle|Preparing|Running|Paused|Finished|Failed
  val dismissed: Signal[Option[Instant]]  = Signal(None)                    // the ended job that `esc` has put away (its observedSince)
  val endedAt: Signal[Option[Instant]]    = Signal(None)
  val staleness: Signal[Staleness]        = Signal(Staleness.Fresh)         // Fresh | Aging(age) | Stale(age), in steps
  val temps: Signal[TempHistory]          = Signal(TempHistory.Empty)       // 7200 samples, 1 Hz
  val window: Signal[FiniteDuration]      = Signal(TempHistory.Windows.head) // how much of `temps` the Temps screen shows
  val progress: Signal[ProgressHistory]   = Signal(ProgressHistory.Empty)   // stages and layers of the job, as far as they were seen
  val events: Signal[EventLog]            = Signal(EventLog.Empty)          // <= 2000
  val commands: Signal[CommandLog]        = Signal(CommandLog.Empty)        // <= 200 of (at, line, reply): what was sent, as CLI lines; Reply = Done | Refused | Unconfirmed
  val outage: Signal[Option[Outage]]      = Signal(None)                    // since, lasting, retryIn, cause; only while there is no connection
  val refused: Signal[Set[Wish]]          = Signal(Set.empty)               // keys that core would refuse now; faint on the key bar
  val overlay: Signal[Option[Overlay]]    = Signal(None)                    // at most one at a time: Question(action, request, confirm, answer), Help, Heat(heater, value, isFresh, problem), Presets(presets, chosen), ConnectionLost
  val minute: Signal[Instant]             = Signal(UiState.minuteOf(now))   // changes once a minute
  // on the way to what `printer` says (5.1); only for something to look at
  val done, nozzle, bed: motion.Glide                                       // the part of the job, degrees
  val beat: motion.Glide                                                    // up with every report, and back to 0
  val title: motion.Glide                                                   // the splash; at 1 it is gone
```

These are the signals of the dashboard. The others come with what shows them: `raw: RawRing` (MQTT, <= 2000),
`camera: CameraView`, `files: FilesView`, `discovery: Vector[Announcement]`, `jogInFlight` (section 3.7,
rule 4), and the widget states (`ListState`,
`DataTableState[String]`, `TextInputState`, `LogState`, …), one per widget. The layout class is no signal: `responsive`
gives it to the view.

`state/Derive.scala` holds the pure functions from a state to what is shown (`heroMode`, `staleness`, `heater`, `step`).
`state/Alert.scala` picks the one problem for the alert strip: no connection, then errors of the printer by severity,
monitor-only, silence, SD card. `refused` holds what core refuses: `Refused` (other than for a state that is too old)
from `session.guard.evaluate(command, state, GuardOverrides())`, recomputed when the state
changes — this is what dims locked controls and will fill the Interlocks panel; the TUI holds no rule of its own. `signal.map(f)` is used inline for trivial projections [R01 section 3].

```scala
// state/Msg.scala
enum Msg:
  case Printer(event: PrinterEvent)                       // from RenderBridge, core's event type unchanged
  case Raw(frame: RawFrameView)                           // from the session's raw tap (MQTT screen)
  case Camera(frame: DecodedFrame | CameraFault)
  case Transfer(progress: TransferProgress)
  case Discovered(announcement: Announcement)
  case FilesListed(dir: String, result: Either[BambuError, Listing])
  case PreviewLoaded(path: String, result: Either[BambuError, PlateSet])
  case Tick                                               // deps.ticker.every(1.second): sampler, stale buckets, minute
  case Navigate(to: ScreenId); case NavigateBy(step: Int) // `,` and `.` go round the screens that are built
  case Back                                               // Back also puts the report of an ended job away
  case Refresh; case Refreshed(result: Result[Unit])      // a complete report, asked for by the user
  case Help; case Quit                                    // `?`, `q`
  case Intent(wish: Wish)                                 // a key: PauseOrResume, Stop, ToggleLight, ChangeSpeed(step)
  case Reconsider(action: Action, refreshed: Result[Unit]) // the state was too old to judge by; a new report was asked for
  case EnterHeat(heater: HeaterId); case ChoosePreset     // open the sheet for a target, the list of presets
  case Digit(digit: Int); case Nudge(step: Int); case Erase // in the open sheet or list
  case ChangeWindow(step: Int)                            // of the temperature history
  case Accept; case Dismiss                               // yes to the open question / close whatever lies over the screen
  case Ticked(index: Int)                                 // a box of the open checklist
  case SendReturned(action: Action, result: Either[BambuError, CommandOutcome])
  case Resized(size: Size); case Watched(is: Boolean)      // whether the terminal has the focus
  case CycleMotion; case SplashBegins; case SplashSkipped
  case SwitchProfile(name: String); case Demo(control: DemoControl)
  case InternalError(error: Throwable)

enum Wish:                                                // what a key asks for; `in(state)` makes the Actions of it, one after the other
  case PauseOrResume, Stop, ToggleLight, CoolDown; case ChangeSpeed(step: Int)
  case Heat(heater: HeaterId, celsius: Int); case Preheat(preset: TemperaturePreset)

enum Action:                                              // each maps to one core Command (Action.toCommand); no tier. Built: the first line, CoolDown, SetNozzle, SetBed
  case Pause, Resume, Stop; case SetSpeed(level: SpeedLevel); case SetLight(mode: LightMode)
  case CoolDown, HomeAll, MotorsOff                       // ClearError: backlog, needs a core Command
  case SetNozzle(c: Int); case SetBed(c: Int); case SetPartFan(percent: Int)
  case Jog(axis: Axis, mm: Double); case Extrude(mm: Double)
  case LoadSlot(slot: SlotRef); case Unload; case AmsControl(op: AmsOp); case EditSlot(slot: SlotRef, spec: FilamentSpec); case RereadRfid(slot: SlotRef)
  case SkipObjects(ids: Seq[Int]); case SetPrintOption(key: PrintOption, on: Boolean); case SetTimelapse(on: Boolean); case SetRecording(on: Boolean)
  case Calibrate(parts: Set[CalibrationPart]); case StartPrint(plan: PrintPlan)
  case Upload(local: Path, remote: String); case Download(remote: String, local: Path); case Delete(remote: String)
```

`Update` (file `state/Update.scala`, render thread only), the important branches:

| Msg | Effect |
|---|---|
| `Printer(StateUpdated(_, s, changed, full))` | `printer.set(s)`; tween `shownPercent/Nozzle/Bed` (A04, A08); recompute `hero`; heartbeat burst (A17) |
| `Printer(JobEnded(_, job, phase))` | `endedAt`, a toast ("finished", or "ended early": a job that was stopped ends as `Failed` too). Later: `JobSummary`, A21 / A22, `notifyDesktop`, taskbar state. No toast for what the first complete report already says |
| `Printer(HmsRaised(_, e))` / `HmsCleared` | append log entries; toast for severity <= 2, but not for the first report, nor when the alert strip tells the same (a toast would lie over it); A15 on new severity <= 3 (later) |
| `Printer(LinkChanged(at, _, to))` | `Reconnecting` or `Failed` begins an `Outage`, which `Tick` counts: at once the strip says "offline since", the screen loses its colours and the controls are refused; after 3 s the overlay `ConnectionLost` opens, in the place of an open question, or of a print sheet, whose start does not go out any more if it was still waiting. `esc` puts it away until the next loss. `Online` ends all of it, with a toast after a long one (A18 later) |
| `Printer(ControlAuthChanged(_, _, to))` | event log entry; the banner comes from `Alert.of(state, …)` and `refused`, which every new state brings up to date |
| `Printer(CommandFinished(_, cmd, result))` | an event log entry when it failed; the toast comes with `SendReturned`. A30; a `Jog` clears `jogInFlight` |
| `Printer(Lagged(_, n))` | one Log entry "UI fell behind, n events dropped"; state is still current |
| `Raw(frame)` | append to `raw` unless capture is paused |
| `Tick` | push a temperature sample (or a gap without a connection); update `staleness`, `minute` from the clock and from `session.state`, whose age counts messages that changed nothing |
| `Intent(wish)` | `wish.in(printer)` gives the action, or several; the next one follows when the printer has done the one before. The same action again before the printer has answered sends nothing. For a heater the last wish counts: a later one that sets the same heater takes the earlier one out of what still waits to be sent or to follow. The earlier target wanted once more is sent once more. Then `session.guard.evaluate(a.toCommand, session.state, GuardOverrides())` (pure, on this thread): `Allowed(approved)` -> `sendOff(a, approved)`; `NeedsConfirmation(request, confirm)` -> `overlay` = the question, drawn by `Confirm.scala` in the `request.style` (while another question is open: a toast after it, because the new one would take the keys meant for the old one); `Refused(StaleState)` -> a toast that says so, `session.refresh()` and the wait for its report on `deps.io` (one report for all who wait for one), then `Reconsider` judges once more; any other `Refused(violation)` -> toast with `Words.refusal` + A30 lock flash. A `Jog` intent while `jogInFlight` is dropped |
| `Accept` | if the answer is complete (word typed, every box ticked): close the question, `sendOff(a, confirm())`; otherwise nothing |
| `sendOff(a, approved)` | `deps.io.execute(() => { val r = session.send(approved); queue.post(dispatch(SendReturned(a, r))) })`: `send` blocks until the outcome, so it never runs here. The TUI cannot build an `Approved`, so there is no path around the guard |
| `SendReturned(a, result)` | `Left(Denied(StaleState))`: nothing was published and what was agreed to is no longer so -> judge again, which asks again; any other `Left` -> toast `Words.failure`; `Right(Unconfirmed)` -> toast "sent, but the printer has not confirmed it", unless a later wish for the heater has taken its place; any other `Right` -> toast `a.done`. What went out is added to `commands` |
| `Quit` | without a connection or a job, or the second time: `quit()` at once; otherwise the toast "the print goes on without the dashboard" and `quit()` after 600 ms on `deps.ticker` |
| `Navigate(to)` | `screen.set(to)`, A02; start/stop screen-scoped resources (camera stream, discovery listener, file listing) through that screen's `TaskScope` |
| `Watched(is)` | `motion.focused.set(is)` |

Blocking work (`session.send`, `session.refresh`, FTPS list/transfer, camera open, discovery listen, 3MF parsing,
image decode, CSV export, `CommandRunner.run`) always runs on **`deps.io`** (core's virtual-thread executor) and comes
back as a `Msg` through `RenderQueue.post` (10-arch §11). It never runs on the render thread and never on Glyphora's
`Async` worker pool (section 6.2, rule 2). A per-screen `Async.scope()` is still created in the `Navigate` handler and
closed on leave and in `onStop`, but only to drop results that arrive after the screen was left (`latest(key)` for
latest-wins); it carries no blocking work. One helper, `state/Effects.scala` `offload[A](work: => A)(done: A => Msg)(dispatch: Msg => Unit)`,
is the only code that touches `deps.io`.

View structure: `Shell.view` = `column(TopBar, AlertStrip, content(screen.get).key("content").fill, KeyBar)`; each
`screens/*Screen.scala` exposes `def view(ui: UiState)(using ReactiveScope, Theme, Palette, Glyphs, Motion): Element`
and `def keys(ui): KeyBindings`; the shell merges the current screen's keys over the global ones. Reusable pieces are
plain functions returning `Element`, or `widget(CustomWidget(...))` leaves.

### 6.4 How `PrinterEvent`s enter the UI loop

Rule: signals may be written only on the render thread; a per-owner queue holds at most 1024 callbacks and throws
`RejectedExecutionException` on the *calling* thread when full [R01 section 9].

The bridge is **`tui.RenderBridge`, defined in `10-architecture.md` §11** together with `tui.RenderQueue`, through
which every other hop to the render thread goes as well (this document does not define a second one). Core's per-subscriber mailbox already does the coalescing: `StateUpdated` is conflated to the
newest one, discrete events are queued in order in a bounded ring, overflow yields one `Lagged(dropped)`, and
`onAvailable` fires only on the empty → non-empty transition. `RenderBridge` posts at most one callback to the render
loop and, in it, drains up to 256 events and hands the batch to `apply`.

What the TUI adds is `apply` and one more slot:

```scala
// tui/state/Update.scala (render thread)
val applyBatch: Vector[PrinterEvent] => Unit = _.foreach(event => update(Msg.Printer(event)))

// tui/state/CameraSlot.scala: latest-wins hand-off for camera frames, same wake-up discipline as RenderBridge
final class CameraSlot(queue: RenderQueue, deliver: CameraFrame => Unit):
  private val scheduled = java.util.concurrent.atomic.AtomicBoolean(false)
  @volatile private var stream: Option[CameraStream] = None
  def attach(s: CameraStream): Unit =                                   // any thread
    stream = Some(s)
    s.onFrame: () =>
      if scheduled.compareAndSet(false, true) then
        queue.post { scheduled.set(false); stream.flatMap(_.latest).foreach(deliver) }
```

Wiring in `BambuTui.onStart()` (render thread; the loop exists now, never in constructors [R01 section 9]):

```scala
override def onStart(): Unit =
  val queue = RenderQueue.capture(deps.ticker)                          // capture before handing callbacks out
  session   = SessionLoop.start(deps.connector, target, SessionSettings(SessionMode.LongLived), deps.clock)   // returns at once
  bridge    = RenderBridge(session.events.subscribe(), queue, applyBatch); bridge.start()
  sampler   = deps.ticker.every(1.second)(() => queue.post(update(Msg.Tick)))
  deps.closeAtExit(running)                                             // a signal ends the process without onStop
override def onStop(): Unit = running.close()                           // sampler, bridge, a running transfer, session
```

Properties: ordering of discrete events is preserved; state is latest-wins (the printer sends about one report per
second, a `pushall` burst collapses to one repaint); a stalled UI cannot grow memory (bounded mailbox, `Lagged` is
shown in the Log screen); the session loop never blocks and never sees an exception from the UI; with no events there
are no wake-ups.

The 1 s sampler comes from `deps.ticker`, not from `Async.every`, so that tests drive it with `ManualTicker` (6.9).

UPSTREAM candidate: a `RenderThread.mailbox` / `Signal.fedBy` adapter in Glyphora would replace `RenderBridge` and
`CameraSlot` [R01 gap 3].

### 6.5 Component breakdown

```text
tui/src/io/worxbend/bambu/tui/
  BambuTui.scala                 TuiApp: config, theme, bindings, splash, lifecycle, root view
  Launcher.scala                 implements uikit.TuiLauncher (TuiDeps itself is defined in uikit, 10-arch §3.1)
  RenderBridge.scala  RenderQueue.scala   the bridge of 10-arch §11
  state/
    UiState.scala  Msg.scala  Update.scala  Effects.scala  CameraSlot.scala  ScreenId.scala
    Derive.scala                 snapshot -> HeroMode, Staleness, HeaterPhase, JobStep
    TempHistory.scala  EventLog.scala  ProgressHistory.scala  RawRing.scala   bounded immutable rings
    CommandLog.scala             what was sent and how the printer took it
    LogView.scala  LogDesk.scala the three logs as one list; the part of Update that is about it
    Front.scala  Lane.scala      what Update lends to its parts; one errand after the other
    FileDesk.scala  LocalFiles.scala   the part of Update that is about files; those of this computer
    CommandDesk.scala            the part of Update that sends commands
    PrefsDesk.scala              the part of Update that remembers what the user has changed
    CliEcho.scala                Action -> equivalent `bambu …` line (contract-tested against the picocli tree in `app`)
  theme/                         palette, ramps, glyphs and styles are uikit.{Palette,Glyphs,BambuTheme}
    ThemeFile.scala  Borders.scala
  motion/
    Motion.scala  Burst.scala
    effects/ConfettiEffect.scala  effects/HazardStripes.scala
  chrome/
    Shell.scala  TopBar.scala  AlertStrip.scala  KeyBar.scala  Help.scala  CommandLine.scala
    Toasts.scala                 toasts that are readable to the end and never cover a question
    Confirm.scala                one modal per core ConfirmStyle: YesNo, TypedWord(word), Checklist(items)
    Splash.scala  FrameHud.scala
  widgets/                       pure: (data, elapsed) -> Widget or Element; no ports, no signals written
    BlockText.scala  Bars.scala (HeroBar, ThinBar, TempGauge, TempSpark)  BuildView.scala  TimeChart.scala
    Card.scala (the panel)  Paint.scala (lines, bars)  Bits.scala (Wi-Fi bars, speeds, job steps, checks)
    FanGlyph.scala  SpoolCard.scala (with the colour patch)  Stepper.scala
    JogPad.scala  CameraPane.scala  BrailleImage.scala  RemoteFileTable.scala  LogTable.scala  Rail.scala (scroll bar)  TransferRow.scala  JsonView.scala  Swatch.scala
  screens/
    DashboardScreen.scala  JobScreen.scala  TempsScreen.scala  FilamentScreen.scala  FilesScreen.scala
    CameraScreen.scala  ControlScreen.scala  LogScreen.scala  MqttScreen.scala  SettingsScreen.scala  PickerScreen.scala
    hero/SkeletonHero.scala  IdleHero.scala  RunningHero.scala  PausedHero.scala  FinishedHero.scala  FailedHero.scala
    modals/StopConfirm.scala  Preflight.scala (the state behind it: state/PrintSheet.scala)  SlotEditor.scala  TempEntry.scala  UploadPicker.scala  LogReader.scala
    modals/ConnectionLost.scala  TrustPrompt.scala  OutputPane.scala  CalibrateWizard.scala
  keys/Keymap.scala              every binding, global and per screen, in one file
  keys/Scrolling.scala           the keys of an overlay that is longer than the screen
  demo/DemoControls.scala        F5-F8 bindings and the demo badge (the simulator is the `sim` module; the TUI sees
                                 only the PrinterConnector it was given and a `SimControl` handle in LaunchOptions)
tui/test/src/io/worxbend/bambu/tui/   (section 6.9)
```

Custom components and what Glyphora already gives:

| Component | Built from (Glyphora) | Why custom | Upstream? |
|---|---|---|---|
| `HeroBar` | `Widget` drawing eighth blocks; colours from `ColorRamp` | `progressBar`/`gauge` have no moving highlight over the filled part and no per-cell ramp + shimmer | yes: `progressBar(...).shimmer` |
| `BlockText` | `Widget` | `bigText` has one font/size [R01 gap 21] | maybe (font parameter) |
| `BuildView` | `Widget`; optional `RgbaImage` thumbnail | nothing comparable | no (domain-specific) |
| `TempGauge` | `Widget` (fill, target marker, range ticks), or `widget(LineGauge(...))` for the compact one-row form — `LineGauge` has no DSL factory [R01 5.4] | no gauge with a target marker; no heat glow | yes: `lineGauge` factory + marker; "metric card" |
| `TempSpark` | `Sparkline.ofReadings(Seq[Option[Long]], max, absentSymbol)` + `.styleFor` | scale doubles x10, pin `max`, gaps when stale [R01 gap 9] | helper only |
| `TimeChart` | `chart(Seq[Dataset], xBounds, yBounds, ChartOptions(xLabels, yLabels, …))` | time axis labels, rolling window, target lines, auto bounds [R01 gap 8] | yes |
| `FanGlyph`, `WifiBars`, `Swatch`, `SpeedDial`, `Stepper`, `StageTrack` | `line(...)` / tiny `Widget`s | domain glyph logic | no |
| `SpoolCard` | `panel` + `Swatch` + `LineGauge` | layout + feed animation | no |
| `JogPad` | `grid` of `button(label)(action)` in a `focusGroup`, keys via screen bindings | spatial layout, press feedback, lock rendering | no |
| `CameraPane` | `pixelImage` / `image(Image(...))` / `BrailleImage` | mode switch, age/pulse overlay, `frame.rgba` / `deps.jpeg` / "no preview" branches | parts (sixel, in-place replace, JPEG decoder) |
| `BrailleImage` | `Widget` | no braille image mode upstream | maybe |
| `RemoteFileTable` | `dataTable[String](table, state)` + `.onMouseEvent` wheel | remote listing model; wheel missing upstream [R01 gap 12] | wheel: yes |
| `JsonView` | `lazyList` of styled `line`s | diff gutter, collapse, path filter; `inspect` is generic | no |
| `CommandLine` | `input(state)` + `autocomplete(suggestions, state, onAccept)` on the key-bar row | built-in palette only lists bindings [G `CommandPalette.scala`] | yes: palette with free-form providers |
| `Confirm` modals | `Screen(...)` + `input`, `checkbox`, `button(...).variant(ButtonRole.Danger)`; simple y/N uses `Screen.confirm(title, message)(onConfirm, onCancel)` (neither callback pops for you [R01 14.3]) | typed-word and checklist kinds | typed confirm: maybe |
| `ConfettiEffect`, `HazardStripes` | `trait Effect` / `Widget` | no particle effect upstream | confetti: yes (fun demo) |
| `Motion` gate | `AnimationClock.elapsedEvery` | no reduced-motion switch upstream | yes |
| `RenderBridge`, `RenderQueue`, `CameraSlot` | `RenderThread.capture()`, `RenderLoop.execute` | no stream adapter upstream [R01 gap 3] | yes (top of the list) |
| `Borders.dashed` | `container(children*)(place, chrome, measure)` | no dashed `BorderType` | yes |

### 6.6 Theme system

- Data: `Palette` (section 1.3) x `Glyphs` tier x `BorderStyle` x density, all in `UiPrefs`, changed live from Settings
  or with `T` (theme) and persisted through `deps.prefs` (`state.json`).
- Resolution order for the theme name: `--theme` > `BAMBU_THEME` > `state.json` `ui.theme` (set in the TUI) >
  `config.conf` `ui.theme` > `auto` detection (terminal
  light background -> `frost`, else `molten`; depth 16 -> `phosphor`). Background detection is Glyphora's (OSC 11 /
  mode 2031 [R01 section 6]); we read its result through `colorScheme` [R01 section 2].
- Component styles set on the Glyphora theme: `ButtonRole.Primary` (accent bg), `ButtonRole.Danger` (error bg),
  `ListRole.Selected` (`bg.raised` + accent bar), `TableHeaderRole` (muted, bold), `DialogRole`, `InputRole` via
  `theme.withComponent(role, StateStyles(base, focused, hovered, pressed, disabled))` [G `Theme.scala:223`].
- Contrast: a unit test runs Glyphora's contrast helper [R01 section 6] over every (text token, background token) pair
  of every built-in palette and requires >= 4.5:1 for `text`, >= 3:1 for `text.muted` and state colours.
- A `Themes.preview` element (the strip in Settings) is also what the snapshot harness renders per theme for the README.

### 6.7 Responsive breakpoints

Glyphora's width bands: `XSmall` < 60, `Small` 60-79, `Medium` 80-119, `Large` >= 120 [G `Responsive.scala:14-41`]. We
add height and derive one `LayoutClass` in `responsive { size => … }`. `Standard` is backlog: v0.1 draws such a terminal
like `Compact`, whose panels grow. `ResizeSweepSpec` drags every screen and every overlay through the sizes between 200x60
and 30x8: nothing throws, every panel has its whole frame and title, and the way out is always on the screen.

| LayoutClass | Condition | Behaviour |
|---|---|---|
| `Wide` | width >= 120 and height >= 36 | the 120x36 mockups; extra width goes to the hero, charts and tables (`.fill`), extra height to lists and logs |
| `Standard` | width >= 100 and height >= 30 | two columns, no dashboard camera thumbnail (its column is given to Motion + Events), top bar keeps tab names |
| `Compact` | width >= 80 and height >= 23 (80x24 below the status line of tmux) | the 80x24 mockups: top bar shows only the active tab's name, one-row gauges; the alert strip and the missing 24th row cost an empty row of the job panel and the row with the colour codes, AMS as a table, previews behind `tab`. From 34 rows on, the events of the dashboard get the full width and most of the added height |
| `Tiny` | width >= 40 and height >= 10 | essentials: state word, percent bar, layer, time left, nozzle/bed numbers, top alert, as many keys as fit, and the events from 12 rows on; other screens show a single list each. What more height brings: the stages of the job, then its layers; below the log, the chosen entry |
| `TooSmall` | below 40x10 | centred text "terminal too small (40x10 needed); q quits". No other key does anything, and an open question gets none at all: nobody can answer what cannot be seen. It waits until there is room; the text says so, and that `ctrl+c` quits |

The top bar goes by width alone: the numbers of the screens and the name of the open one from 60 columns, all names from
100, the signal in dBm from 120. The key bar drops whole hints from the right, but `? help` and `q quit` last. Text that
does not fit is cut with an ellipsis, in every line of every panel (`Paint.fitted`).

Rules: never scale glyph art, swap it (5-row digits -> 3-row -> plain text); panels have minimum sizes and drop in a
fixed priority order (camera thumbnail, events, motion, AMS detail, sparklines); scrollable sections get explicit
`.length` because a `.fill` child inside `scrollView` cannot scroll [R01 section 4]; conditional elements keep stable
`.key(...)`s so focus and effects survive a resize; `GLYPHORA_DEBUG_LAYOUT=1` for debugging.

### 6.8 Keymap

**Why this section is strict.** Glyphora rejects a key map in which one binding is a prefix of another:
`KeyBindings.checked` throws "key binding collision … is a prefix of" [G `KeyBindings.scala:280-295`], and screen
bindings are merged with the global ones. So `p` and `p p`, `space` and `space c d`, or `g` and `g d` cannot coexist,
and a screen cannot reuse a global key. The rules:

1. A fixed **reserved global set** (table below). No screen binds any key in it, ever.
2. A key that starts a sequence (`g`, `;`) is never bound alone, globally or on a screen.
3. Keys that must depend on focus (the jog pad) are element-level handlers (`element.onKey("h")(…)`
   [G `Grammar.scala:90-108`]), not screen bindings, so they exist only while that element has focus.
4. A text input with focus receives printable keys first; the global set then consists of the non-printable entries
   only.
5. App bindings go on firing while a modal `Screen` is open [G `TuiApp.scala` `routeFresh`]. So an overlay binds its
   own keys and, with no action, the first key of every other reserved one and of every screen (`Keymap.alone`): nothing
   reaches a screen that the user is not looking at. `ctrl+c` still quits.
6. `KeymapSpec` builds the merged map for **every screen × every overlay** and asserts that construction does not
   throw, that no screen binding is in the reserved set and that no overlay lets a global key through. This is the test
   that makes the table below true.

Framework keys (Glyphora `FrameworkKeys.default` [G `Keymap.scala:21-31`]): `tab` / `shift+tab` focus, `ctrl+p`
palette, `ctrl+c` quit, `esc` close modal, `f10` menu bar, `alt+m` window move, `alt+r` window resize, `f12`
inspector, `ctrl+shift+c` copy selection. None of them is rebound by the app. The inspector is a developer tool:
`override def inspector = deps.settings.experimental` switches `f12` off in normal use. Specs follow `KeyEvent.parse`
(`"G"` = shift+g by case; `ctrl+i/m/j/h/[` are rejected) and sequences are space-separated [G `KeySequence.scala`].
User rebinding via a keymap file and `KeyBindings.rebind`; the same collision test runs on the user's file at start-up
and a failing file is ignored with a toast naming the two keys.

Reserved global set (every screen, unless a text input has focus):

| Key | Action | Core command (tier comes from core) |
|---|---|---|
| `1`..`9`, `0` | go to screen 1..10 | — |
| `g` then `d j t a f c x e m s p` | go to dashboard, job, temps, filament, files, camera, control, events, MQTT, settings, picker | — |
| `g g`, `G` | top / bottom of the focused list | — |
| `,` / `.` | previous / next screen | — |
| `esc` | close overlay, else dashboard | — |
| `?` | help overlay | — |
| `:` | command line | by command |
| `ctrl+p` | command palette | by command |
| `q` | quit (the print keeps running) | — |
| `ctrl+r` | refresh (full push; core rate-limits it) | `PushAll`, safe |
| `p` | pause when running; resume when paused | `Pause` (safe: sends at once, toast "paused"; press `p` again to resume) / `Resume` (asks y/N only when an error is active) |
| `X` | stop the print | `Stop`: typed word `stop` |
| `v` / `V` | speed profile next / previous (job active only) | `SetSpeed`, safe |
| `L` | light toggle | `SetLight`, safe |
| `T` | cycle theme | — |
| `M` | cycle motion level | — |
| `y` | yank the focused value (file path, code, CLI line, JSON) via OSC 52 `copyToClipboard` | — |
| `ctrl+l` | force redraw (`requestRedraw()`) | — |
| `f9` | frame HUD | — |
| `;` then `c` | cool down (heaters off) | `Cooldown`; while a job is active the TUI sends `SetNozzleTemp(0)` + `SetBedTemp(0)` instead, which ask |
| `;` then `r` | reconnect now | — |
| `;` then `d` | run `doctor` (output pane) | — |

Pause is one key on purpose: it is the action that must be fastest when something goes wrong, it is reversible, and an
accidental pause costs a blemish at worst. There is no double press anywhere in the keymap.

Lists and tables: `j` `k` / arrows, `ctrl+d` / `ctrl+u` half page, `/` filter, `n` `N` next / previous match,
`space` mark, `enter` open, `s` sort column. These are element-level keys of the focused list (Glyphora's built-in
list handlers plus `.onKey`), not screen bindings. Which of a focused element's key and a screen binding wins in
0.20.0 when both name the same key is UNVERIFIED, so the design avoids the question: a screen that contains a
filterable list of Glyphora does not bind `j k n N s / space` at screen level (`KeymapSpec` asserts it), and the Control screen's
command log is a plain scroll view without filter keys, which is why Control may use `n` for the nozzle entry.

Per screen (none of these is in the reserved set; checked by `KeymapSpec`):

| Screen | Keys |
|---|---|
| Dashboard | `enter` drill into the focused panel; with the alert strip focused: `e` details, `w` wiki, `c` dismiss |
| Job | `K` skip marked objects, `i` fetch 3MF metadata, `o` show file on Files, `space` toggle option |
| Temps | `n` nozzle entry, `b` bed entry, `+` `-` nudge 5 °C inside an entry, `P` preset picker (a digit, or arrows and `enter`; not `j` `k`, which would act on `g j` there), `c` cool down, `[` `]` window; `e` export CSV is backlog |
| Filament | `h` `l` slot, `enter` load, `u` unload, `e` edit slot, `E` edit external, `R` re-read RFID, `c` continue, `a` abort, `space` toggle option |
| Files | `enter` open dir / preflight, `backspace` up, `u` upload, `d` download, `D` delete, `i` metadata, `s` sort, `x` cancel transfer, arrows, `pageup` `pagedown` `home` `end` |
| Camera | `s` snapshot, `m` renderer, `z` fit, `f` full screen, `space` pause, `t` timelapse, `R` recording |
| Control | **jog pad focused** (element keys): `h` `j` `k` `l` jog X/Y, `u` `d` jog Z. Screen keys: `[` `]` step, `H` home all, `e` / `E` extrude / retract, `n` `b` `f` set nozzle / bed / fan, `c` cool down, `C` calibrate, `O` motors off (experimental), `Y` yank JSON |
| Log | `enter` read, `f` filter, `/` find, `e` export, arrows, `pageup` `pagedown` `home` `end`; backlog: `w` wiki, `c` clear error, `i` ignore |
| MQTT | `space` pause capture, `d` diff, `m` merged state, `w` record JSONL |
| Settings | `h` `l` change value, `enter` apply, `a` add profile, `e` edit, `D` delete, `t` re-trust, `d` doctor, `r` reveal code 5 s |
| Picker | `enter` connect, `a` save as profile, `m` manual, `r` rescan, `d` demo |
| Demo mode only | `f5` next scenario, `f6` time warp x1 / x10 / x60, `f7` inject HMS, `f8` drop / restore connection |

Design constraints baked into the tables: no destructive action on a bare lowercase key; `X`, `D`, `K`, `H`, `C`, `O`
are shifted and still ask whatever core says they must; `h j k l` are never global and never screen-level on Control,
so a stray `j` on that screen moves nothing unless the jog pad was deliberately focused; digits always navigate and
are never shadowed; `r` is free for screens because refresh is `ctrl+r`.

### 6.9 Testing

Framework: ScalaTest 3.2.20 `AnyFunSuite`, files `*Spec.scala`, `tui-test` 0.20.0 (`Pilot`, `BufferAssertions`,
`GoldenFrames`, `Tape` [G `test-support/src/main/scala/…/testsupport/`]), **one forked JVM per test class** because the
render-thread registry and `AnimationClock` are process-global [R02 2.6].

**Time in tests: three clocks, three tools.** Nothing in the default test run sleeps or depends on wall-clock time.

| What moves | Production source | In tests |
|---|---|---|
| Printer time (reports, thermal model, job progress) | the simulator's clock | `SimClock.advance(d)`: the scenario emits exactly the frames for `d` |
| App timers (1 s sampler, debounce, idle-sweep period, jog time-out, toast-independent time-outs) | `deps.ticker` (`uikit.Ticker`) + `deps.clock` | `ManualTicker.advance(d)` and a settable `Clock`: both are plain test doubles in `uikit` test sources, fired synchronously through `pilot` |
| What is drawn (spinners, shimmer, effects, tweens) | Glyphora `AnimationClock` | `AnimationClock.freezeAt(elapsed)` [G `AnimationClock.scala:182`] before rendering, `AnimationClock.resume()` in `afterEach`; golden frames are taken with motion `off`, so most specs never touch it. Widgets are tested through their `…At(elapsed)` form with no clock at all |

Things that **cannot** be advanced by hand in Glyphora 0.20.0 and are therefore not asserted in the default run: the
ambient ticker itself (how many frames a real second produces), toast expiry, and effect completion. They are covered
by the `slow` soak below. Tests never wait for a toast to disappear; they assert on the state behind it.

| Layer | What | How |
|---|---|---|
| Pure derivations | `Derive`, `Fmt`, `CliEcho`, ramps, glyph widths, HMS decoding to text, layout class | plain unit tests; glyph test asserts `CharWidth.of == 1` per tier; contrast test (6.6); `CliEcho` lines are parsed by the real picocli tree in `app` tests |
| Keymap | merged bindings | `KeymapSpec`: for every screen x every overlay, building the merged `KeyBindings` does not throw (Glyphora's prefix-collision check) and no screen binding is in the reserved global set (6.8); the user keymap example file passes the same check |
| Widgets | every `widgets/*` at fixed sizes and fixed `elapsed` values | `Snapshot.render(Size(w, h))(view)` + `BufferAssertions.text` goldens under `tui/test/resources/golden/widgets/`; animated widgets tested at `elapsed = 0`, mid-period and wrap-around — never through the global clock |
| Effects | `ConfettiEffect`, `HazardStripes` | deterministic seed; apply to a buffer at fixed `elapsed`, assert bounds (only empty cells touched, nothing outside `area`) |
| Update | `Update` against a session over `SimConnector` | feed `Msg`s, assert signal values and the commands the simulator received. **Verdict matrix:** every `Action` x {IDLE, RUNNING, PAUSE, monitor-only, unhomed} ends in send / the modal core asked for / refusal exactly as core's `golden/guard-matrix.tsv` says; the TUI has no expected-tier table of its own |
| Bridge | `RenderBridge` + `CameraSlot` | flood 100 000 events from 4 threads against a slow consumer: no exception on producers, order preserved for discrete events, memory bounded, final state delivered, `Lagged` surfaced; a refused callback is offered again |
| Screens (golden frames) | each screen x {120x36, 80x24} x scenario fixture | `Pilot.using(Size(120, 36))(b => app.runWith(b, clock.reading))` with the simulator as connector, motion `off`, theme `molten`, glyphs `unicode`; `SimClock.advance`, `pilot.waitUntil(...)`, `pilot.assertGolden("dashboard-running-120")`; styled goldens (`assertGoldenStyled`) for one frame per theme |
| Flows | pause: one `p` sends `Pause` once, no modal, with no second key; stop confirm (typing `sto` + enter does nothing, `stop` sends once); preflight (Start disabled until the box is ticked); jog: unfocused `h` sends nothing, locked jog in `PAUSE` flashes and sends nothing, unhomed axis refuses, 20 rapid `l` presses with a silent simulator send exactly one `Jog`; connection lost -> modal -> recover; monitor-only banner; access code never present in `screenText` | `Pilot.press/typeText/waitForIdle`, `ManualTicker.advance` for time-outs |
| Frame budget (`slow`) | `FrameBudgetSpec`: beside an idle printer a tick paints nothing, but for a sample every 10 s on Dashboard and Temps; printing with motion off or unfocused: at most 2 frames per second; heating up with motion full: more than that, and at most cap x seconds + 10 % in 20 s; `MotionSpec`: nothing at all is painted while no tick comes | real time, `HeadlessBackend`, the Flight Recorder event `FrameDrawn`; tagged `slow` (`./mill tui.test.slow`), not in the default run but in `nightly.yml`; ceiling 10 ms for the median frame to catch regressions, not to benchmark |
| Responsive | resize sweep 200x60 -> 30x8 in steps: never throws, never overflows (every frame line width == terminal width), `TooSmall` text appears below 40x10 | `pilot.resize` |
| Accessibility | no state by colour alone | render key frames at `GLYPHORA_COLOR_DEPTH=mono` goldens and assert state words/glyphs are present; `pilot.a11yReport(app)` where available |
| Docs | README screenshots | `SnapshotMain` in test sources draws every screen, the compact dashboard, a pause, the question before a stop and the preflight with the simulator to `docs/assets/*.svg` + `.txt` via `BufferExport.svg` [G `core/BufferExport.scala:50`], with block characters as rectangles because letters leave gaps in a browser, and a whole job as one animated SVG (`whole-job.svg`: CSS only, still for those who do not want motion); `scripts/check-snapshots.sh` fails CI on drift (airgradient pattern [R02 2.6]) |
| PTY smoke | packaged jar / native binary `bambu tui --demo=benchy` in a real pseudo-terminal: starts, renders the top bar, quits on `q` with exit 0 under `timeout` | Python `pyte` script as in airgradient |

Golden rules: fixtures contain no real serial/IP/code/job names; all three kinds of time are injected as above; every
timer-driven behaviour also has a key (`ctrl+r`) so tests do not sleep [R01 section 9]; update goldens with
`GLYPHORA_GOLDEN_UPDATE`.

### 6.10 Demo mode

`bambu tui --demo[=SCENARIO]` (and the always-present `demo` profile, and `d` in the picker) runs the whole UI on the
simulator (module `sim`, 10-arch §13): no sockets, no config reads or writes, no history writes [R02 2.3]. The TUI is
handed a `PrinterConnector` like any other (`SimConnector`); nothing in `screens/` knows it is a demo except a `DEMO`
badge in the top bar.

The simulator and its scenario list are specified in **10-arch §13**; the scenario names are those of its §13.2 and
nowhere else: `benchy` (default), `idle` (starts unhomed), `monitor-only`, `runout`, `first-layer-fail`, `flaky-wifi`,
`no-ams`, `filament-change`, `hms-storm`, `legacy-firmware`, `soak`. What the TUI relies on, for reference:

| Capability | Detail |
|---|---|
| Report generation | full push on connect, then A1-style deltas at 1 Hz built from the same JSON shapes as the real printer (template: ha-bambulab `MOCK-A1.json` [R03 9]), passed through the real merge + projection code so the UI exercises the true path |
| Scenarios | the list above; each state of section 4 is reachable from at least one of them (`benchy`: preparing, running, finished; `runout`: paused; `first-layer-fail`: failed; `flaky-wifi`: connection lost; `monitor-only`: banner; `idle`: unhomed jog pad) |
| Command handling | responds to pause/resume/stop/speed/light/temps/fan/gcode/ams commands with acks after 50-150 ms and plausible state changes (thermal model: first-order lag toward target; nozzle about 3 C/s, bed about 0.5 C/s) |
| Time warp | x1 / x10 / x60 so a three-hour print demos in three minutes (`f6`) |
| Files | an in-memory SD tree with two sliced 3MFs (tiny generated archives with `slice_info.config` and a `plate_1.png`), one unsliced, a timelapse; transfers progress at a simulated 150 kB/s |
| Camera | procedurally drawn frames (bed, growing part proportional to the layer, moving toolhead), 1 fps, delivered as `CameraFrame` with `rgba = Some(RawImage(...))` (so the native build shows them too) and a small real JPEG in `jpeg` (so `camera snapshot` and the decoder path are exercised in the JVM build) |
| Discovery | one announcement, that of the simulated printer |
| Determinism | seeded; with an injected clock the same script yields the same frames — this is what golden tests and README screenshots use |
| Replay | `--replay capture.jsonl` feeds a redacted capture (from `w` on the MQTT screen or `bambu mqtt dump --record`) through the same session interface at recorded or warped speed, read-only (commands are rejected with "replay") |

Demo polish: `f5` cycles scenarios, `f7` injects an HMS, `f8` drops the link, so every state in section 4 can be
shown on demand; `--demo=benchy --record demo.cast` produces an asciicast for the README.

---

## 7. Glyphora gaps and upstream wishlist (TUI view)

Ordered by how much they would simplify this app. Until upstreamed, each has the local implementation named in 6.5.

1. Publish a 0.21.x / 0.22 release to Maven Central (we design against 0.20.0; `ImageIoLoader`, `framework.`-prefixed
   keymap ids and `KeyBinding.unhinted` are not in it) [R01 0.1]. It would also end the stretched letters in the pictures
   of `BufferExport.svg`, which `SnapshotMain.unstretched` corrects until then.
2. Stream bridge: `RenderThread.mailbox[A]` / `Signal.fedBy` (our `RenderBridge` and `CameraSlot`).
3. Global reduced-motion switch and frame cap honoured by all built-in animated widgets and effects (our `Motion`).
4. Camera path: kitty in-place image replacement, sixel protocol, pure-Scala baseline JPEG decoder.
5. `lineGauge(...)` DSL factory, gauge target marker, metric card.
6. Time-series chart helper (time axis, rolling window, target lines).
7. Command palette providers (free-form commands, not only bindings).
8. `progressBar(...).shimmer`, dashed `BorderType`, particle/confetti `Effect`, `bigText` fonts.
9. `dataTable` mouse-wheel support.
10. Stable key on toast overlays for scoped effects (UNVERIFIED whether one exists).
11. A test hook to advance the ambient ticker by hand (today only `AnimationClock.freezeAt` exists, so toast expiry,
    effect completion and frame counts need real time; section 6.9).
12. Per-screen key scopes with shadowing (today a screen cannot reuse a global key and a prefix collision throws;
    section 6.8), and prompts that honour "stdout is not a terminal" by using `/dev/tty` (20-cli §3.3).
13. `InputDecoder`: when the 50 ms after an `ESC` are over, look once whether the rest is there already. JLine hands
    each character from one thread to another, and on a computer without a free core that takes longer: an arrow key then
    is `esc` and two characters, so it closes the print sheet, and what is left of `←` is `D`, the key that asks whether to
    delete a file (3 of 8 runs with 60 arrows on one core for four dashboards, none with `GLYPHORA_ESCAPE_DELAY=1000`).
    `JLine3Backend.create` takes no delay, and a longer one would hold up every `esc`. Until then: that variable, which
    `scripts/pty_run.py` sets and the README names.

This list is the TUI lane's view; `docs/OPEN-QUESTIONS.md` D1 holds the related owner decision (publish a newer
Glyphora or stay on 0.20.0) and `docs/ROADMAP.md` lists the upstream items as optional tasks.

## 8. Build order and v0.1 scope

`docs/ROADMAP.md` is the plan (task ids, files, acceptance commands, hardware gates). This section says what of this
document belongs to v0.1 and in which roadmap milestone each part lands.

**v0.1 TUI (frozen):**

| Part | v0.1 | Backlog |
|---|---|---|
| Screens | Dashboard, Job, Temps, Files, Log (the tool log + events in one list) | Filament, Camera, Control, Events (full), MQTT inspector, Settings, Picker |
| Chrome | top bar, alert strip, key bar, help `?`, confirm modals for the three core styles, connection-lost overlay, toasts | command line `:`, palette entries beyond bindings |
| Actions | pause/resume `p`, stop `X`, speed `v`, light `L`, refresh `ctrl+r`, set nozzle/bed, cool down, files list/upload/download/delete, start print (preflight) | jog, home, extrude, filament load/unload/edit, calibrate, skip objects, print options |
| Look | theme `molten`; ASCII glyph tier and 16-colour fallback; layouts `Wide` and `Compact` | `frost`, `phosphor`, user theme files, Nerd Font tier, `Standard`/`Tiny` layouts |
| Motion | A04 progress tween, A07 heat glow, A08 number tween, A14 spinner (stock), A17 link heartbeat, A19 skeleton, A01 splash; levels `full`, `off` and a plain `reduced` | the other 23 animations, `reduced` over SSH, frame HUD |
| Tests | derivations, `KeymapSpec`, widget goldens, Update + verdict matrix, bridge flood, screen goldens at both sizes, the flows of 6.9, PTY smoke, SVG snapshots, `slow` frame-budget soak in nightly CI | a11y mono goldens |

| Roadmap milestone | TUI content |
|---|---|
| M0 | spike: hello `TuiApp` launched from picocli; one spinner with no `tickRate`; confirmed the three facts of section 5.1 |
| M4 | first vertical slice on `--demo`: `Launcher`, `UiState`, `Msg`, `Update`, `RenderBridge`, shell, text-only Dashboard, `p`/`X`/`L`/`v` through the guard, `KeymapSpec`, golden frames at 120x36 and 80x24 |
| M6 (gate G1) | the same dashboard against the real printer, read-only: connecting / lost / auth-rejected states, stale handling, monitor-only banner |
| M7 (gate G2) | control commands on hardware, CLI first (light, then pause/resume/stop); the same actions are re-checked from the TUI in M9-09 |
| M9 | Job, Temps, Files (with preflight and print start, gate G3), Log; the six animations; `Compact` layout |
| M10 | README screenshots from `SnapshotMain`, PTY smoke on jar and native binary |
| M11+ | everything in the Backlog column, grouped in the roadmap by the hardware gate it needs (camera G4, motion G5, filament G6) |

Motion is deliberately late: every animation sits on data paths and layouts that must be right first, and the `Motion`
gate makes it additive.

## 9. Open questions and UNVERIFIED items (TUI lane)

1. Settled by M0-07: ambient ticks run without a `tickRate`, toasts expire on them, and an idle screen draws nothing
   (5.1).
2. `pixelImage` at about 1 fps (flicker, CPU, tmux) and the owner's terminal emulator: decides the default camera mode.
3. Whether a native-image build is a release goal: if yes, the camera preview is JVM-only until a pure JPEG decoder exists.
4. Whole-`view` re-evaluation cost at 20 fps with `memo` in place: targets in 5.4 are unmeasured.
5. Scoped effects on built-in toasts (A16) and the exact parameter list of `Effect.hslShift` / `Effect.paint` (names
   verified, argument shapes to be read when coding).
6. Settled by the review pass: core contract names (section 6.2 now lists 10-arch's), `CommandRunner` (10-arch §3.1),
   the config directory and where UI preferences live (`state.json`, 10-arch §14.1).
7. Protocol unknowns that gate UI features: external-spool load/unload targets (disabled), `M84` (experimental flag),
   temperature command path on current firmware, camera/xcam commands without Developer Mode, `/data/Metadata` on the
   A1 mini SD (thumbnail for jobs not started from this tool), `gcode_start_time` presence.
8. Nerd Font code points (section 1.4) need a visual check; `⏸` width.
9. Settled by the review pass: pause is a single key and digits are never shadowed (section 6.8). Still a UX bet to
   validate with the owner: the `;` action leader and `P` for presets.
10. OPEN-QUESTIONS D6: should bare `bambu` on a tty open the TUI, and should `q` ask before quitting while a transfer is running (current
    answer: yes, y/N only when an upload is in flight)?

`docs/OPEN-QUESTIONS.md` is the working list for all of the above (owner decisions D1..D17, hardware facts H1..H14).

---

## Review resolutions

Applied after the adversarial review of 2026-12-25 (28 findings). Numbers are the position of the finding in the
review JSON.

| # | Finding | Resolution in this document |
|---|---|---|
| 1 | Motion during a job specified three ways | Jog pad locked in `PAUSE` as well as while running, no override (3.7); interlock table follows 10-arch §8.3; extrude buttons locked while paused |
| 2 | Three different core APIs | 6.2 is now a list of the 10-arch types the TUI uses; `CorePort`, `PrinterSnapshot`, `CtlError`, `assess`, `send(cmd, confirmed)`, `ProfileStore`, `ConnState`, the `DoublePress` style and the second bridge class are gone; 6.3 shows `evaluate → Verdict → confirm() → send(approved)` on `deps.io` |
| 3 | Command tree differs | every echoed CLI line uses 20-cli's names (`bambu pause`, `bambu resume`, `bambu stop -y`, `bambu fan set 70`, `:pause`); `CliEcho` is contract-tested against the picocli tree |
| 5 | Pause needs a double press | pause is one key, `p`, tier safe from core (principle 6, 3.2, 6.8) |
| 6, 16 | Keymap prefix collisions; `r`, `0` and digit clashes between global and screen keys | 6.8 rewritten: reserved global set, no key both bound and a prefix, no `space` leader, no shadowed digits, refresh on `ctrl+r`, HUD on `f9`, full framework-key list, `KeymapSpec` over every screen x overlay |
| 8 | No homed precondition | jog pad shows and enforces homed flags through core's `NotHomed`; `idle` demo starts unhomed (3.7, 6.10) |
| 9 | Held jog keys queue motion | focus-gated element keys, one jog in flight, default step 1 mm, test with 20 rapid presses (3.7, 6.9) |
| 11 | Config specified three ways | preferences in `state.json` `ui` through `UiStateStore`; theme directory under `bambu-a1-mini-ctl`; presets from top-level `presets` (TPU 230/35); key names of 10-arch §14.3 |
| 25 | Timing claims do not match Glyphora defaults | no double press, so the app-wide `sequenceTimeout` stays at its 1 s default; 5.1 states the 80 ms tick rule; every effect/tween duration in 5.2 is a multiple of 80 ms and at least 160 ms, with frame counts |
| 17 | Tiers differ; settings could weaken safety | the TUI has no tier table; styles and words come from `ConfirmRequest` (6.2 rule 1); verdict-matrix test compares with core's golden table; the Settings "Safety" section is read-only and nothing in the TUI relaxes a limit, a tier or the paused-state lock (3.10) |
| 19 | Scope | section 8: frozen v0.1 subset (5 screens, 1 theme + ASCII, 6 animations) mapped to roadmap milestones |
| 20 | Blocking work on Glyphora's `Async` pool | all blocking calls on `deps.io` through one `offload` helper; `Async.scope()` only scopes delivery (6.2 rule 2, 6.3) |
| 21 | Demo definitions disagree | scenario names and simulator requirements defer to 10-arch §13; simulator lives in `sim`; camera frames carry `rgba` (6.10) |
| 22 | Native binary has no camera preview | stated plainly in 3.6 with the pane text and the owner decision D4 |
| 15 | Test recipe relied on a manual clock that does not drive animation | 6.9 "three clocks, three tools": `SimClock`, `ManualTicker` + `Clock`, `AnimationClock.freezeAt`; frame budget is a real-time `slow` soak; timers come from `deps.ticker`, not `Async.every` |
| 24 | `f12` clashes with the Glyphora inspector; framework keys missing from the list | HUD moved to `f9`; all `FrameworkKeys` defaults listed; `inspector` only with `ui.experimental` (6.1, 6.8) |

Not applied here: none rejected in this document. Findings 4, 7, 10, 12, 13, 14, 18, 23, 26, 27, 28 concern the other
two documents.

