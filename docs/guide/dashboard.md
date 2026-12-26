# The dashboard

`bambu tui` opens it, `bambu tui --demo` beside a simulated printer. `?` shows the keys, `q` quits; a print goes on when
the dashboard is closed. [Keys](keys.md) lists all of them.

| Key | What it does |
|---|---|
| `1` `2` `3` `5` `8` | open a screen |
| `p`, `X` | pause or resume, stop |
| `v`, `L` | next faster speed, light |
| `n`, `b`, `c` on Temps | nozzle, bed, both heaters off |
| `enter`, `u`, `d`, `D` on Files | print, upload, download, delete |

Below its keys, `?` also shows what you have done from here, written as commands. So the dashboard teaches the command
line.

All pictures show the simulated printer. The same pictures as text are in [docs/assets](../assets).

## A whole print

From heating to the end, within half a minute.

![A whole print on the dashboard, from heating to the end](../assets/whole-job.svg)

## Dashboard

Everything at a glance: progress, layers and time left, both heaters with their last ten minutes, the spools and what has
happened. Key `1`.

![The dashboard at 31 percent, layer 70 of 225, nozzle at 220 and bed at 60 degrees, with five spools](../assets/dashboard.svg)

## Job

The stages of the print, the layers and the speed. Key `2`.

![The job screen with stages, layers and speed](../assets/job.svg)

## Temperatures

History, targets and your presets. Key `3`.

![The temperature screen: a chart of nozzle and bed over ten minutes, both reaching their target](../assets/temps.svg)

## Files

What is on the SD card, with a preview. Files can be uploaded, downloaded, deleted and printed from here. Key `5`.

![The files screen: a list of files on the SD card and a preview of the chosen one](../assets/files.svg)

## Before a print starts

Which spool feeds which filament, what gets calibrated, whether the file fits the printer, and the one thing that only
you can see: that the plate is empty.

![The form before a print: spools, options, checks of the file and an open point for the empty plate](../assets/preflight.svg)

## Log

What the printer and the tool have said. Key `8`.

![The log screen: a list of messages with time and origin](../assets/log.svg)

## Stop

A stopped print cannot go on, so it wants the word.

![A question over the dashboard: type stop to confirm](../assets/confirm-stop.svg)

## Paused

The filament has run out, and the printer waits.

![The dashboard with a paused print and the message that the filament has run out](../assets/dashboard-paused.svg)

## Which terminal

It fits into 40x10 and looks best from 120x36 on, in a terminal with 24-bit colours. This is 80x24:

![The dashboard in a terminal of 80 by 24 characters](../assets/dashboard-compact.svg)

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
