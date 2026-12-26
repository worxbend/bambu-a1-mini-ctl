# Commands

`bambu help` lists the commands, `bambu <command> --help` explains one with examples. The same texts are on the page
[All options](https://worxbend.github.io/bambu-a1-mini-ctl/docs/reference/). Add `--demo` to a command that needs the
printer to try it with a simulated one.

## Set up

| Command | What it does |
|---|---|
| `bambu setup` | asks for address, serial number and access code, tries them and saves them |
| `bambu doctor` | checks the connection step by step and says what the printer allows |
| `bambu profile` | lists your printers; `add`, `use`, `show`, `set-code`, `trust` and `remove` manage them |

## Watch

| Command | What it does |
|---|---|
| `bambu tui` | the live [dashboard](dashboard.md) |
| `bambu status` | job, temperatures, filament and messages, once |
| `bambu status --watch` | stays connected and shows changes |

## Print

| Command | What it does |
|---|---|
| `bambu inspect part.gcode.3mf` | plates, time and filament of a sliced file, without a printer |
| `bambu print part.gcode.3mf` | checks the file against the printer, asks, uploads it and starts it |
| `bambu pause`, `bambu resume`, `bambu stop` | control the running job |
| `bambu speed sport` | `silent`, `standard`, `sport` or `ludicrous`; without a word it shows the speed |

The file must be sliced already. This tool does not slice; Bambu Studio and OrcaSlicer do, and export a `.gcode.3mf`.
With an AMS Lite, `print` picks the spools by material and colour where that is clear, and shows its choice before it
asks. `--ams-map 1=2` says that filament 1 comes from slot 2, `--no-ams` takes everything from the external spool.

## Heat and light

| Command | What it does |
|---|---|
| `bambu temp` | shows both temperatures |
| `bambu temp set --nozzle 220 --bed 60` | sets one or both; the heaters stay on until told otherwise |
| `bambu temp off` | switches both heaters off |
| `bambu light on` | `on`, `off`, `toggle` or `flash` |

## Files on the SD card

| Command | What it does |
|---|---|
| `bambu files ls -l` | lists a directory, with size and date |
| `bambu files upload part.gcode.3mf` | copies files to the card |
| `bambu files download /part.gcode.3mf` | copies files from the card |
| `bambu files rm /part.gcode.3mf` | deletes files |

## In scripts

- **Data goes to standard output**, questions, progress and errors do not.
- `--json` prints one JSON document. `--field job.percent` prints one value of it, without quotes, and can be repeated.
  `bambu status --watch -o ndjson` prints one document per line. What is not known is `null`, never 0.
- **Nothing hangs on a question.** Without a terminal, a command that has to ask sends nothing and ends with exit code 7.
  `--yes` agrees in advance.
- `--timeout 30s` limits the whole call. It ends with exit code 124 then.
- **The exit code says what went wrong**, for example 4 for no connection, 6 for refused, 9 for Developer Mode off.
  `bambu help exit-codes` lists all. With `--json` an error is a JSON document on standard error.

```
#!/bin/sh
# for cron: say when the print is done
state=$(bambu status --field state --timeout 30s) || exit
if [ "$state" = FINISH ]; then
  notify-send "The print is done"
fi
```

Write commands and options in full in scripts. In the terminal, a unique beginning of a command is enough, such as
`insp` for `inspect`, and `bambu completion` makes the completions for bash and zsh.

## Options that go with every command

| Option | What it does |
|---|---|
| `-p NAME` | which of your printers |
| `-n`, `--dry-run` | checks everything and shows what would be sent, but sends nothing |
| `-y`, `--yes` | agrees to the question in advance; it does not lift a check |
| `--redact` | hides serial number, address and job names, for a screenshot or a bug report |
| `--ascii`, `--no-color` | plain characters, no colours |
| `-v`, `-vv`, `-vvv` | says more about what happens, on standard error |

`bambu help options` lists all of them.

## What is not there

Camera, moving the axes, fans, loading filament, calibration and finding printers in the network are not built.
