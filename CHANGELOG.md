# Changelog

What changes for people who use `bambu`. Versions follow [Semantic Versioning](https://semver.org).

## Unreleased

Nothing is released yet. This is what the first release, `0.1.0`, will contain. It waits for the first sessions with a
real printer: so far everything has been tested only with the simulated printer that is part of the tool.

### Watching

- `bambu status` shows job, layers, temperatures, fans, filaments and messages: once, or with `--watch` whenever something
  changes.
- `bambu tui` opens a live dashboard with the screens Dash, Job, Temps, Files and Log. It adapts to terminals from 40x10
  on, and does without animations, colours or Unicode if you want.

### Controlling

- `bambu pause`, `resume`, `stop` and `speed` for the running print, `bambu temp` for nozzle and bed, `bambu light`.
- One set of safety checks for the command line and the dashboard. It compares every command with the state of the
  printer, asks before what cannot be undone, and refuses more than 300 °C at the nozzle or 80 °C at the bed.
- `--dry-run` shows the checks and what would be sent. `--yes` agrees in advance and lifts no check.
- A command reports success only when the printer has confirmed it, unless it was told not to wait.

### Files and printing

- `bambu inspect` shows plates, time, weight and filaments of a sliced 3MF file, without a printer.
- `bambu print` checks a sliced file against the printer, chooses the spools, asks whether the plate is empty, uploads the
  file and starts it.
- `bambu files` lists, uploads, downloads and deletes on the SD card.

### Scripts

- `--json` for every command that has a result, with schemas, and `--field` for a single value.
- Exit codes that say what went wrong. Without a terminal, a command that has to ask sends nothing.

### Setting up

- `bambu setup` asks for what it needs and tries it. `bambu doctor` checks the connection step by step and says what the
  printer allows.
- Several printers with `bambu profile`, a settings file that `bambu config` explains and checks.
- The access code is kept in the keyring of the desktop or in a private file, and is never shown or logged.
- The certificate of the printer is checked, or its key remembered after you have accepted it.

### Trying it out

- `--demo` stands for a simulated printer, with every command and in seven situations. `bambu sim serve` runs it as a server
  on this computer.
- `bambu mqtt dump` records what a printer reports, without serial number, access code and address, and
  `--replay` plays it.

### Installing

- Built from source for Linux on x86-64: as a jar for Java 25 or as a native binary, with an installer that needs no
  sudo, completions for bash and zsh, and a manual page.

### Known limits

- Only the A1 mini. Never tried with a real one; which firmware versions work is not known.
- No camera, no moving of the axes, no fans, no loading of filament, no calibration, no search for printers in the
  network.
- Not tested on ARM64, macOS or Windows.
- Until the first release, commands, settings and JSON may still change without notice.
