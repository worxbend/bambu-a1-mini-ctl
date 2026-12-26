# Watching a print

Watching changes nothing on the printer, and works with Developer Mode on or off. All examples here use a simulated
printer; without `--demo` they ask yours.

## Once

```
$ bambu status --demo
● RUNNING  benchy                 demo · A1 mini · fw 01.08.01.00 · ▂▄▆█ -52 dBm

  ━━━━━━━━━━━━━━━╸───────────────────────────────────────────────────────   22 %
  layer 50/225 · 1h 28m left · done ≈ 19:19 · printing · speed standard (100 %)

  Nozzle   220.0 / 220 °C                 Bed      60.3 / 60 °C
  Fans     part 100 % · heatbreak 100 %   Light    off

  Filament ▸ slot 1  PLA   #FF6A13  PLA Basic  82 %
             slot 2  PLA   #0A2989  64 %     slot 3  PLA   #FFFFFF  100 %
             slot 4  PETG  #2F2F2F  100 %
```

Temperatures are now / target. `▸` marks the spool in use, and `—` means that the printer does not say. The word at the
top is the printer's own:

| Word | Meaning |
|---|---|
| `IDLE` | nothing to do |
| `PREPARE` | heats, levels the bed, loads filament |
| `RUNNING` | prints |
| `PAUSE` | waits for you; the line below says why |
| `FINISH`, `FAILED` | how the last print ended; a stopped one is `FAILED`, too |

What the printer complains about stands at the end, with its code:

```
$ bambu status --demo=runout
◐ PAUSE  benchy                   demo · A1 mini · fw 01.08.01.00 · ▂▄▆█ -51 dBm
...
  layer 97/225 · 1h 4m left · done ≈ 22:29 · paused: filament runout
...
  ✘ 1200_8011 AMS lite filament has run out. Please insert a new filament into
    the same AMS slot.
```

## All the time

`bambu status --watch` stays connected and draws the same picture again whenever something changes. `Ctrl+C` ends it; the
print goes on. `--watch=1m` shows a change at most once a minute.

`bambu tui` shows more: the [dashboard](dashboard.md) has the history of the temperatures and the messages, and you can
act from there. If the connection is lost, both try to get it back.

## One value

```
$ bambu status --demo --field job.percent
22
$ bambu temp --demo
Nozzle   220.0 °C  → 220 °C     Bed      60.3 °C  → 60 °C
$ bambu speed --demo
Speed    standard (100 %)
```

[In scripts](scripting.md) lists the most useful fields.
