# Files and printing

The tool prints files that are sliced already. Slice in Bambu Studio or OrcaSlicer, for the A1 mini and your nozzle, and
use **File > Export > Export plate sliced file**. That gives a `.gcode.3mf`.

The examples use a file from the card of the simulated printer:

```
$ bambu files download /benchy.gcode.3mf --demo
✔ /benchy.gcode.3mf → benchy.gcode.3mf  3.3 kB in 0.1 s, size verified
```

## Look into a file

`bambu inspect benchy.gcode.3mf` shows plates, time, weight and filaments. It needs no printer. Add `--objects` for the
parts on the plate, or `--printer-check` to compare the file with your printer.

## Print it

```
bambu print benchy.gcode.3mf
```

This happens, in this order:

1. The file is checked: is it sliced, and for this model and nozzle?
2. Each filament of the file gets a spool of the AMS lite. It must be of the same material; then the filament profile
   counts, then the colour. If that leaves a doubt, you are asked. In a script and in a dry run the command ends instead
   and names the slots.
3. A summary shows all of that. Then you are asked whether to start, and whether **the build plate is empty**. No sensor
   can tell.
4. The file is copied to the SD card, and its size compared.
5. The print starts. The command ends as soon as the printer has begun; `--wait` stays until the print is done.

A dry run shows everything up to the question:

```
$ bambu print benchy.gcode.3mf --demo=idle --dry-run
error: benchy.gcode.3mf does not say which spool to take for filament 1 (PLA): slot 1, slot 2, slot 3
› pass --ams-map
$ bambu print benchy.gcode.3mf --demo=idle --dry-run --ams-map 1=1,2=2,3=3
╭ Preflight · benchy.gcode.3mf ────────────────────────────────────────────────╮
│ Plate       1 (the only one)                                                 │
│ Sliced for  A1 mini (N1) ✔                                                   │
│ Nozzle      0.4 mm ✔                                                         │
│ Estimate    1h 52m 30s · 225 layers · 12.60 g                                │
│ Filament    #1 PLA #FF6A13 4.20 g → slot 1 PLA #FF6A13 82 % left  ✔          │
│             #2 PLA #0A2989 4.20 g → slot 2 PLA #0A2989 64 % left  ✔          │
│             #3 PLA #FFFFFF 4.20 g → slot 3 PLA #FFFFFF 100 % left  ✔         │
│ Options     bed leveling on · flow cali off · vibration cali off ·           │
│             timelapse off · bed type auto                                    │
│ File        → /benchy.gcode.3mf · 3.3 kB · replaces the existing file        │
╰──────────────────────────────────────────────────────────────────────────────╯
dry run · nothing sent
...
```

| Option | What it does |
|---|---|
| `--ams-map 1=2,2=4` | filament 1 from slot 2, filament 2 from slot 4; `1=ext` is the external spool |
| `--no-ams` | everything from the external spool |
| `--plate 2` | which plate, if the file has several |
| `--no-bed-leveling` | does not probe the bed first |
| `--timelapse` | records a timelapse |
| `--wait` | stays until the print is done; exit code 8 if it failed |

A file that is on the card already is printed with `sd:` before its path, such as `bambu print sd:/benchy.gcode.3mf`. The
tool fetches it first, to look into it.

## The SD card

```
bambu files ls -l                          # what is there
bambu files ls /cache                      # in a directory
bambu files upload part.gcode.3mf          # copy to the card
bambu files upload a.3mf --to /cache/      # into a directory
bambu files download /part.gcode.3mf       # copy from the card
bambu files rm /part.gcode.3mf             # delete, after a question
bambu files rm --glob '/timelapse/*.mp4'   # delete what fits; you have to type how many
```

- An upload replaces a file of the same name, unless you say `--keep-existing`. A download never does, unless you say
  `--overwrite`.
- The size is compared after every transfer.
- The file that is being printed can be neither replaced nor deleted. Other uploads during a print want
  `--while-printing`, because they slow the printer down.
- A name that begins with a dash looks like an option. Write `--` before the names: `bambu files upload -- *.3mf`.
- `@list` is an ordinary name. Some tools read a list of arguments from such a file; this one does not.

It is not known whether the card can be used without Developer Mode. `bambu doctor --ftp` tries it with your printer and
only reads.
