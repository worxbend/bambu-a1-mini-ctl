# bambu-a1-mini-ctl

[![Checks](https://github.com/worxbend/bambu-a1-mini-ctl/actions/workflows/checks.yml/badge.svg?branch=main)](https://github.com/worxbend/bambu-a1-mini-ctl/actions/workflows/checks.yml)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-blue)](LICENSE)

`bambu` watches and controls a Bambu Lab A1 mini from the terminal, over your own network and without the cloud: a
command line tool for people and scripts, and a live dashboard.

[Website](https://worxbend.github.io/bambu-a1-mini-ctl/) ·
[Quick start](docs/guide/quick-start.md) · [Commands](docs/guide/commands.md) · [In scripts](docs/guide/scripting.md) ·
[All screens](docs/guide/dashboard.md) · [Troubleshooting](docs/guide/troubleshooting.md)

![A whole print on the dashboard, from heating to the end, within half a minute](docs/assets/whole-job.svg)

> [!WARNING]
> **It has never been connected to a real printer.** It is tested only with the simulated printer that is part of it,
> which all pictures here show. There is no release yet. [More about the state](#state)

**Try it without a printer.** You need Linux, `git`, `curl` and Java 25:

```
git clone https://github.com/worxbend/bambu-a1-mini-ctl
cd bambu-a1-mini-ctl
./mill desktop.writeAssembly            # fetches the build tool and builds dist/bambu.jar
java -jar dist/bambu.jar tui --demo     # ? shows the keys, q quits
```

`--demo` stands for a simulated printer: nothing is sent over the network, and nothing is saved.

## What it does

- **Shows** the job, layers, temperatures, fans, filaments and messages: live with `bambu tui`, once with `bambu status`.
- **Controls** pause, resume, stop, speed, temperatures and the light.
- **Prints**: looks into a sliced 3MF file, checks it against the printer, uploads it and starts it.
- **Keeps files**: lists, uploads, downloads and deletes on the SD card.
- **Works in scripts**: JSON output, single values, exit codes that say what went wrong, no questions without a terminal.
- **Is careful**: it asks before anything that cannot be undone, and refuses what does not fit the state of the printer.

Not yet: camera, moving the axes, loading filament, finding printers in the network. Other models are not supported.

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
$ bambu status --demo --field job.percent
22
$ bambu stop --demo --yes --dry-run
dry run · nothing sent
  guard  dev-mode ✔  fresh ✔  job-active ✔ (RUNNING)
  would ask  Stop "benchy" at 22 % (layer 50/225)?
  would publish  device/03SIM0000000000/request  qos 1
  {"print":{"sequence_id":"40002","command":"stop","param":""}}
```

More: [all screens](docs/guide/dashboard.md) and their [keys](docs/guide/keys.md), [watching](docs/guide/watching.md),
[controlling](docs/guide/controlling.md), [files and printing](docs/guide/printing.md),
[scripts](docs/guide/scripting.md), [settings](docs/guide/configuration.md). A check runs the examples that show output,
so they are what the tool prints.

## State

| | Simulated printer | Real A1 mini |
|---|---|---|
| Watching: status, messages, dashboard | tested on every push | not tried |
| Control: pause, resume, stop, speed, temperatures, light | tested on every push | not tried |
| Files: list, upload, download, delete | tested on every push | not tried |
| Starting a print | tested on every push | not tried |
| Encrypted connections (MQTT and FTPS over TLS) | tested on every push, against test servers on the same computer | not tried |

What the simulator gets wrong, the tool gets wrong too. The protocol is not documented by its maker; what is known about
it was [collected from public sources](docs/research/03-protocol-mqtt.md). The next step is a first session with a real
printer that only reads, then control, then a supervised print.

It is built and tested on Linux with x86-64. ARM64, macOS and Windows are untested.

## Install

```
scripts/package.sh --jvm
scripts/install.sh --from dist/bambu-a1-mini-ctl_*_jvm.tar.gz
```

This needs `python3`, too, but no sudo. [Installing](docs/guide/install.md) has the details, the native binary that needs
no Java, the settings, and how to remove everything.

## With your printer

You would be among the first to try. Please read [Using it with your printer](docs/guide/printer.md) before.

```
bambu setup      # asks for address, serial number and access code
bambu doctor     # only reads: checks the connection and says what the printer allows
bambu tui
```

For anything beyond watching and the light the printer must be in **Developer Mode**. That has a price: it needs LAN Only
Mode, so the phone app no longer works, and whoever is in your network and knows the access code controls the printer.
[What it costs and how to turn it on](docs/guide/printer.md#developer-mode-and-what-it-costs)

## Safety

- `stop` wants a typed word, `print` asks whether the plate is empty. `pause` never asks.
- More than 300 °C at the nozzle or 80 °C at the bed is refused, whatever the options.
- Without a terminal and without `--yes`, a command that has to ask sends nothing.
- `--dry-run` shows the checks and the message, and sends nothing.
- The access code is kept in the keyring of the desktop or in a private file, and never shown or logged.

None of this replaces a look at the printer. Never let it print or heat unattended because of this tool.
[All rules](docs/guide/safety.md)

## How it works

```mermaid
flowchart TB
    cli["Command line: bambu status, print, ..."] --> guard
    tui["Dashboard: bambu tui"] --> guard
    subgraph core["core"]
        guard{"Safety checks"} -->|approved| session["Session"]
    end
    session <-->|"MQTT and FTPS over TLS"| printer["A1 mini"]
    session <-->|"--demo"| sim["Simulated printer, in the same program"]
```

The command line and the dashboard are two faces of one core. Neither can send a command itself: the core checks it
against the state of the printer, says what has to be asked, and only then lets it through. Everything runs on your
computer, and it connects to nothing but the printer.

[How it works](docs/guide/architecture.md) says more, and the [architecture document](docs/design/10-architecture.md)
describes every detail. It is written in Scala 3, with [picocli](https://picocli.info) for the command line and
[Glyphora](https://github.com/worxbend/glyphora) for the dashboard.

## Help and taking part

- **A question or a problem:** [open an issue](https://github.com/worxbend/bambu-a1-mini-ctl/issues/new/choose). Never
  post your access code, serial number or the printer's address; `bambu doctor --redact` leaves them out.
- **Tried it with a real printer?** [Tell what worked](https://github.com/worxbend/bambu-a1-mini-ctl/issues/new?template=printer.yml),
  also if everything did.
- **Want to change something?** [CONTRIBUTING.md](CONTRIBUTING.md). No printer is needed for it.
- **Security:** [SECURITY.md](SECURITY.md) · **Conduct:** [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) ·
  **All documents:** [docs/README.md](docs/README.md)

This is an independent project, not made or approved by Bambu Lab. Its licence is [MIT](LICENSE); what the packages
contain of others is listed in [THIRD-PARTY-LICENSES](THIRD-PARTY-LICENSES/README.md).
