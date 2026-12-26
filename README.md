# bambu-a1-mini-ctl

`bambu` controls a Bambu Lab A1 mini over the local network, without the cloud: a command line tool for people and
scripts, and a live dashboard in the terminal. It is written in Scala 3 with picocli and
[Glyphora](https://github.com/worxbend/glyphora).

![The dashboard during a print](docs/assets/dashboard.svg)

All pictures here show the simulated printer that is part of the tool.

## Status

**This tool has never been connected to a real printer.** It is built from research into the protocol and tested only
against its own simulator. There is **no release yet**: you build it from source.

| | Simulated printer | Real A1 mini |
|---|---|---|
| Watching: status, messages, dashboard | tested on every push | not tried |
| Control: pause, resume, stop, speed, temperatures, light | tested on every push | not tried |
| Files: list, upload, download, delete | tested on every push | not tried |
| Starting a print | tested on every push | not tried |
| Encrypted connections (MQTT and FTPS over TLS) | tested on every push, against test servers on the same computer | not tried |

What the simulator gets wrong, the tool gets wrong too. The first sessions with a printer follow the checklists in
[docs/ROADMAP.md](docs/ROADMAP.md) ("Hardware gates"), first only reading, then control, then a supervised print. Which
firmware versions work will be written here after that; today no version is known to work. If you connect it to your
printer before then, you are the first to try: begin with `bambu doctor`, which only reads, and stay beside the printer
for everything else.

| System | State |
|---|---|
| Linux on x86-64, jar and native binary | built and tested on every push |
| Linux on ARM64 | nothing has been built or run there yet |
| macOS, Windows | not tested; no binaries are planned for the first release |

This is an independent project. It is not made or approved by Bambu Lab.

## Install from source

You need Linux, `git`, `curl`, `python3` and Java 25 as `java`; if `JAVA_HOME` is set, it must name Java 25, too. The
build tool comes with the first call of `./mill`.

```
git clone https://github.com/worxbend/bambu-a1-mini-ctl
cd bambu-a1-mini-ctl
scripts/package.sh --jvm
scripts/install.sh --from dist/bambu-a1-mini-ctl_*_jvm.tar.gz
```

`package.sh` tries the tool out with the simulated printer, over connections within your computer, before it packs it.
`install.sh` works without sudo: the files go to `~/.local/lib/bambu-a1-mini-ctl`, with links in `~/.local/bin` and
where bash and zsh look for completions. It does not replace files that it has not made. `scripts/install.sh --uninstall`
takes everything back, but leaves your settings alone.

A native binary starts at once and needs no Java. To build one you also need a C compiler, `objdump` and the headers of
zlib, and some minutes; it is packed with `scripts/package.sh --target linux-amd64` and installed in the same way.

To try it without installing anything: `./mill desktop.writeAssembly`, then `java -jar dist/bambu.jar tui --demo`.

## Quick start without a printer

`--demo` stands for a simulated printer. Nothing is sent over the network, your saved printers are not used, and nothing
is saved.

```
bambu tui --demo                      # the dashboard beside a print; ? shows the keys, q quits
bambu tui --demo=runout               # the filament has run out
bambu tui --demo=monitor-only         # a printer with Developer Mode off
bambu status --demo                   # once, as text
bambu status --demo --json            # for scripts; --field job.percent prints one value
bambu stop --demo                     # asks for the word "stop"
bambu stop --demo --yes --dry-run     # shows what would be sent
```

`bambu sim serve` runs the simulated printer as a server on this computer, for tests with real connections.

## With a printer

Read "Status" above first. Then:

```
bambu setup           # asks for address, serial number and access code, and saves them; changes nothing on the printer
bambu doctor          # checks the connection and says what the printer allows
bambu status
bambu tui
```

The access code goes to the keyring of your desktop, or to a file that only you can read if you choose that. It is never
taken from the command line, and never shown or logged.

### Developer Mode, and what it costs

Since firmware 01.05.00.00 the A1 mini takes most commands only from programs that Bambu Lab has approved, unless
**Developer Mode** is on, and that exists only while **LAN Only Mode** is on. Without it the tool can watch the printer
and should be able to switch its light. It needs Developer Mode for pause, resume, stop, speed, temperatures and for
starting a print. Whether files can be read and written without it is not known.

What LAN Only Mode costs while it is on:

- Bambu Handy, the phone app, does not work, not even at home.
- You cannot watch or print from outside your network.
- Prints no longer appear in your history in the cloud.
- The printer finds no firmware updates; they go on the SD card by hand.

Bambu Studio and OrcaSlicer still work in your network, with the access code.

What Developer Mode costs on top of that:

- **Whoever is in your network and knows the access code controls the printer**: they can heat it, move it, start and
  stop prints. Do not turn it on in a network that you share with people you do not trust.
- Bambu Lab gives no help with problems that come from programs such as this one.

To turn it on, at the printer (the names may differ a little with the firmware, and some printers are said not to offer
it):

1. Settings > WLAN: turn LAN Only Mode on.
2. Turn the printer off and on again, not while it prints.
3. Settings > WLAN: turn Developer Mode on.
4. Read the access code there again, because LAN Only Mode has changed it. If the printer is already set up, store the
   new code with `bambu profile set-code`.

`bambu doctor` says whether it worked. Both can be turned off again at the printer. `bambu help setup` says all this in
the terminal.

## What it asks, and what it refuses

- `pause` never asks, because it is what you need when something goes wrong. `stop` wants the word `stop`. `print` shows
  what it has found out about the file and asks whether the plate is empty, which no sensor can tell.
- Scripts agree in advance with `--yes`. Without a terminal and without `--yes`, such a command sends nothing and ends
  with exit code 7.
- Above 300 °C at the nozzle or 80 °C at the bed it refuses, as it refuses commands that do not fit what the printer is
  doing. No option changes that.
- `--dry-run` shows the checks and the message, and sends nothing.

`bambu help safety` lists the rules for every command, `bambu help exit-codes` what the exit codes mean.

These rules cannot replace a look at the printer. Never let it print or heat unattended because of this tool.

## The dashboard

| | |
|---|---|
| ![Job](docs/assets/job.svg) Job: stages, layers, speed | ![Temperatures](docs/assets/temps.svg) Temperatures: history, targets, presets |
| ![Files](docs/assets/files.svg) Files on the SD card | ![Print](docs/assets/preflight.svg) Before a print starts |
| ![Log](docs/assets/log.svg) Log: what the printer and the tool said | ![Paused](docs/assets/dashboard-paused.svg) A print that waits for filament |
| ![Stop](docs/assets/confirm-stop.svg) The question before a stop | ![Small](docs/assets/dashboard-compact.svg) In a terminal of 80x24 |

It fits into 40x10 and looks best from 120x36 on, in a terminal with 24-bit colours. With `--ascii` it does without
Unicode symbols, with `--motion=off` without animations. The same pictures as text are in [docs/assets](docs/assets).

If arrow keys sometimes act like `esc` while the computer is busy, for example slicing, set `GLYPHORA_ESCAPE_DELAY=200`
(milliseconds; 50 by default).

Not in the first version: camera, moving the axes, loading filament, finding printers in the network.

## Settings

None are needed. [config.example.conf](config.example.conf) explains all of them, `bambu config path` says where the file
belongs, and `bambu config validate` checks it.

## Development

`./mill __.compile` and `./mill __.test` need no Java of your own. No test talks to a printer or leaves the computer.
[docs/README.md](docs/README.md) indexes the documents, [docs/ROADMAP.md](docs/ROADMAP.md) has the plan and
[docs/OPEN-QUESTIONS.md](docs/OPEN-QUESTIONS.md) what only a real printer can answer. Security problems:
[SECURITY.md](SECURITY.md). Licence: [MIT](LICENSE); what the releases contain of others is listed in
[THIRD-PARTY-LICENSES](THIRD-PARTY-LICENSES/README.md).
