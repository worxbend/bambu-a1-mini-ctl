# Commands

`bambu help` lists the commands, `bambu <command> --help` explains one with examples. The same texts are on the page
[All options](https://worxbend.github.io/bambu-a1-mini-ctl/docs/reference/), and in the manual page `man bambu` once the
tool is installed. Add `--demo` to try a command with a simulated printer.

| Command | What it does | More |
|---|---|---|
| `bambu setup` | asks for address, serial number and access code, tries them and saves them | [Your printer](printer.md) |
| `bambu doctor` | checks the connection step by step and says what the printer allows | [Troubleshooting](troubleshooting.md) |
| `bambu profile` | lists your printers; `add`, `use`, `show`, `set-code`, `trust` and `remove` manage them | [Settings](configuration.md#several-printers) |
| `bambu tui` | opens the live dashboard | [The dashboard](dashboard.md) |
| `bambu status` | job, temperatures, filament and messages; `--watch` stays connected | [Watching](watching.md) |
| `bambu inspect` | plates, time and filament of a sliced file, without a printer | [Files and printing](printing.md) |
| `bambu print` | checks a sliced file, uploads it and starts it | [Files and printing](printing.md) |
| `bambu pause`, `bambu resume`, `bambu stop` | control the running print | [Controlling](controlling.md) |
| `bambu speed` | shows or changes the speed | [Controlling](controlling.md#speed) |
| `bambu temp` | shows temperatures; `set` and `off` change them | [Controlling](controlling.md#temperatures) |
| `bambu light` | `on`, `off`, `toggle` or `flash` | [Controlling](controlling.md#light) |
| `bambu files` | `ls`, `upload`, `download` and `rm` on the SD card | [Files and printing](printing.md#the-sd-card) |
| `bambu config` | shows and checks the settings | [Settings](configuration.md) |
| `bambu completion` | makes the completions for bash and zsh | |
| `bambu version` | what to name in a bug report | [Report a bug](troubleshooting.md#report-a-bug) |
| `bambu mqtt` | the printer's own messages, for a bug report | [Report a bug](troubleshooting.md#report-a-bug) |
| `bambu sim serve` | runs the simulated printer as a server on this computer, for tests | [The simulator](../develop/simulator.md) |

## Options that go with every command

| Option | What it does |
|---|---|
| `-p NAME` | which of your printers |
| `-n`, `--dry-run` | checks everything and shows what would be sent, but sends nothing |
| `-y`, `--yes` | agrees to the question in advance; it does not lift a check |
| `--json`, `--field PATH` | for [scripts](scripting.md) |
| `--timeout 30s` | gives up after this time |
| `--redact` | hides serial number, address and job names, for a screenshot or a bug report |
| `--ascii`, `--no-color` | plain characters, no colours |
| `-v`, `-vv`, `-vvv` | says more about what happens, on standard error |

`bambu help options` lists all of them. They may stand before or after the command.

## What is not there

Camera, moving the axes, fans, loading filament, calibration and finding printers in the network are not built.
