# The dashboard

`bambu tui` opens it, `bambu tui --demo` beside a simulated printer. `?` shows the keys, `q` quits; a print goes on when
the dashboard is closed.

All pictures show the simulated printer.

| | |
|---|---|
| ![The dashboard during a print](../assets/dashboard.svg) 1 Dashboard: everything at a glance | ![Job](../assets/job.svg) 2 Job: stages, layers, speed |
| ![Temperatures](../assets/temps.svg) 3 Temperatures: history, targets, presets | ![Files](../assets/files.svg) 5 Files on the SD card |
| ![Log](../assets/log.svg) 8 Log: what the printer and the tool said | ![Print](../assets/preflight.svg) Before a print starts |
| ![Stop](../assets/confirm-stop.svg) The question before a stop | ![Paused](../assets/dashboard-paused.svg) A print that waits for filament |

The same pictures as text are in [docs/assets](../assets).

## Which terminal

It fits into 40x10 and looks best from 120x36 on, in a terminal with 24-bit colours. This is 80x24:

![In a terminal of 80x24](../assets/dashboard-compact.svg)

| If | then |
|---|---|
| symbols are missing or look odd | `--ascii` does without Unicode symbols |
| you want no animations | `--motion=off`, or `--motion=reduced` for few |
| arrow keys sometimes act like `esc` while the computer is busy | set `GLYPHORA_ESCAPE_DELAY=200` (milliseconds; 50 by default) |

## Other simulated situations

```
bambu tui --demo=runout               # the filament has run out
bambu tui --demo=first-layer-fail     # a print fails at the second layer
bambu tui --demo=flaky-wifi           # the connection drops every 40 seconds
bambu tui --demo=monitor-only         # a printer with Developer Mode off
bambu tui --demo=idle                 # nothing to do
```
